@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.github.kimqjaj.phonemcp.core.tools

import com.github.kimqjaj.phonemcp.core.apps.AppInfo
import com.github.kimqjaj.phonemcp.core.apps.AppMatcher
import com.github.kimqjaj.phonemcp.core.apps.MatchResult
import com.github.kimqjaj.phonemcp.core.mcp.ToolContent
import com.github.kimqjaj.phonemcp.core.mcp.ToolException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private fun args(json: String) = Json.parseToJsonElement(json).jsonObject

private suspend fun fails(block: suspend () -> Unit): ToolException {
    val e = runCatching { block() }.exceptionOrNull()
    return e as? ToolException ?: throw AssertionError("Expected ToolException, got $e")
}

class FakeDevice : DeviceController {
    val calls = mutableListOf<String>()
    var apps = listOf(
        AppInfo("카카오톡", "com.kakao.talk"),
        AppInfo("카카오맵", "net.daum.android.map"),
        AppInfo("YouTube", "com.google.android.youtube"),
        AppInfo("YouTube Music", "com.google.android.apps.youtube.music"),
        AppInfo("설정", "com.android.settings"),
    )

    override suspend fun getScreen(includeBounds: Boolean) = "[package: fake]\n[1] Button \"OK\"".also { calls += "getScreen($includeBounds)" }
    override suspend fun screenshot(maxWidth: Int, quality: Int) =
        Screenshot("QUJD", maxWidth, maxWidth * 2, 1080, 2160).also { calls += "screenshot($maxWidth,$quality)" }
    override suspend fun tap(target: Target) = "Tapped $target".also { calls += "tap($target)" }
    override suspend fun longPress(target: Target, durationMs: Long) = "Long-pressed".also { calls += "longPress($target,$durationMs)" }
    override suspend fun typeText(text: String, id: Int?, clear: Boolean, submit: Boolean) =
        "Typed".also { calls += "type(${text.length},$id,$clear,$submit)" }
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = "Swiped".also { calls += "swipe($x1,$y1,$x2,$y2,$durationMs)" }
    override suspend fun scroll(direction: ScrollDirection, id: Int?) = "Scrolled".also { calls += "scroll($direction,$id)" }
    override suspend fun pressKey(key: Key) = "Pressed $key".also { calls += "key($key)" }
    override suspend fun listApps() = apps
    override suspend fun launchApp(packageName: String) = "Launched $packageName".also { calls += "launch($packageName)" }
    override suspend fun deviceInfo() = "model: fake"
    override suspend fun lockScreen() = "Screen turned off and locked.".also { calls += "lock"; screenOff = true }
    override suspend fun keepScreenOn(on: Boolean) = "keep $on".also { calls += "keep($on)" }
    var screenOff = false
    override suspend fun ensureScreenOn(): String? =
        if (screenOff) { screenOff = false; calls += "wake"; "screen was off — turned it on" } else null
    override suspend fun waitForIdle(maxMs: Long) { calls += "idle($maxMs)" }
}

class PhoneToolsTest {
    private val device = FakeDevice()
    private val tools = PhoneTools(device)

    @Test fun twelveToolsWithObjectSchemas() {
        val defs = tools.listTools()
        assertEquals(
            listOf("get_screen", "screenshot", "tap", "long_press", "type_text", "swipe", "scroll", "press_key", "open_app", "list_apps", "wait", "device_info", "lock_screen", "keep_screen_on"),
            defs.map { it.name },
        )
        defs.forEach {
            assertEquals("object", it.inputSchema["type"]!!.jsonPrimitive.content, it.name)
            assertTrue(it.description.isNotBlank())
        }
        val required = defs.first { it.name == "type_text" }.inputSchema["required"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("text"), required)
    }

    @Test fun tapByIdReturnsUpdatedScreen() = runTest {
        val r = tools.callTool("tap", args("""{"id":7}"""))
        assertFalse(r.isError)
        assertEquals(listOf("tap(Node(id=7))", "idle(500)", "getScreen(false)"), device.calls)
        assertTrue(r.firstText.startsWith("Tapped Node(id=7)\n\n[package: fake]"))
    }

    @Test fun tapByPointWithoutScreen() = runTest {
        val r = tools.callTool("tap", args("""{"x":"100","y":200.0,"return_screen":false}"""))
        assertEquals("Tapped Point(x=100, y=200)", r.firstText)
        assertEquals(listOf("tap(Point(x=100, y=200))"), device.calls)
    }

    @Test fun tapArgumentErrors() = runTest {
        assertTrue(fails { tools.callTool("tap", args("{}")) }.message!!.contains("'id'"))
        assertTrue(fails { tools.callTool("tap", args("""{"x":1}""")) }.message!!.contains("Both"))
        assertTrue(fails { tools.callTool("tap", args("""{"id":1,"x":1,"y":2}""")) }.message!!.contains("not both"))
        assertTrue(fails { tools.callTool("tap", args("""{"id":"abc"}""")) }.message!!.contains("integer"))
        assertTrue(fails { tools.callTool("tap", args("""{"id":1.5}""")) }.message!!.contains("integer"))
    }

    @Test fun typeTextDefaults() = runTest {
        tools.callTool("type_text", args("""{"text":"안녕하세요","return_screen":false}"""))
        assertEquals(listOf("type(5,null,true,false)"), device.calls)
    }

    @Test fun scrollAndKeysValidateEnums() = runTest {
        tools.callTool("scroll", args("""{"direction":"DOWN","return_screen":false}"""))
        tools.callTool("press_key", args("""{"key":"quick_settings","return_screen":false}"""))
        assertEquals(listOf("scroll(DOWN,null)", "key(QUICK_SETTINGS)"), device.calls)
        val e = fails { tools.callTool("press_key", args("""{"key":"power"}""")) }
        assertTrue(e.message!!.contains("back"))
    }

    @Test fun longPressAndSwipeRanges() = runTest {
        tools.callTool("long_press", args("""{"id":2,"return_screen":false}"""))
        assertEquals("longPress(Node(id=2),800)", device.calls.last())
        fails { tools.callTool("swipe", args("""{"x1":0,"y1":0,"x2":10}""")) }
        fails { tools.callTool("swipe", args("""{"x1":0,"y1":0,"x2":10,"y2":10,"duration_ms":99999}""")) }
    }

    @Test fun openAppExactAndAmbiguous() = runTest {
        val ok = tools.callTool("open_app", args("""{"name_or_package":"카카오톡","return_screen":false}"""))
        assertEquals("Launched com.kakao.talk", ok.firstText)
        val amb = tools.callTool("open_app", args("""{"name_or_package":"카카오"}"""))
        assertTrue(amb.isError)
        assertTrue(amb.firstText.contains("com.kakao.talk") && amb.firstText.contains("net.daum.android.map"))
        val none = tools.callTool("open_app", args("""{"name_or_package":"없는앱"}"""))
        assertTrue(none.isError)
    }

    @Test fun listAppsFilters() = runTest {
        val r = tools.callTool("list_apps", args("""{"query":"youtube"}"""))
        assertTrue(r.firstText.startsWith("2 apps:"))
    }

    @Test fun screenshotReturnsImageAndScaleAndIsRateLimited() = runTest {
        val t = PhoneTools(device, clock = { currentTime })
        val r = t.callTool("screenshot", args("{}"))
        val img = r.content[0]
        assertIs<ToolContent.Image>(img)
        assertEquals("image/jpeg", img.mimeType)
        assertTrue((r.content[1] as ToolContent.Text).text.contains("scale=1.5000"))
        assertEquals("screenshot(720,70)", device.calls.last())

        val before = currentTime
        t.callTool("screenshot", args("""{"max_width":360}"""))
        assertEquals(1000, currentTime - before)
    }

    @Test fun waitIsBounded() = runTest {
        val before = currentTime
        tools.callTool("wait", args("""{"ms":1500}"""))
        assertEquals(1500, currentTime - before)
        fails { tools.callTool("wait", args("""{"ms":20000}""")) }
    }

    @Test fun wakesTheScreenBeforeScreenToolsAndSaysSo() = runTest {
        device.screenOff = true
        val r = tools.callTool("tap", args("""{"id":7}"""))
        assertEquals("wake", device.calls.first())
        assertTrue(r.firstText.startsWith("[screen was off — turned it on]\nTapped Node(id=7)"))
        device.calls.clear()
        tools.callTool("get_screen", args("{}"))
        assertEquals(listOf("getScreen(false)"), device.calls)
    }

    @Test fun toolsThatDoNotNeedTheScreenDoNotWakeIt() = runTest {
        device.screenOff = true
        tools.callTool("device_info", args("{}"))
        tools.callTool("list_apps", args("{}"))
        tools.callTool("wait", args("""{"ms":10}"""))
        assertFalse("wake" in device.calls)
    }

    @Test fun lockScreenLocksWithoutWakingFirstAndTheNextScreenToolWakesIt() = runTest {
        val r = tools.callTool("lock_screen", args("{}"))
        assertEquals(listOf("lock"), device.calls)
        assertTrue(r.firstText.contains("locked"))
        tools.callTool("get_screen", args("{}"))
        assertEquals("wake", device.calls[1])
    }

    @Test fun keepScreenOnWakesTheScreenOnlyWhenTurningOn() = runTest {
        device.screenOff = true
        tools.callTool("keep_screen_on", args("""{"on":false}"""))
        assertEquals(listOf("keep(false)"), device.calls)
        val r = tools.callTool("keep_screen_on", args("{}"))
        assertEquals(listOf("keep(false)", "wake", "keep(true)"), device.calls)
        assertTrue(r.firstText.startsWith("[screen was off"))
    }

    @Test fun slowCallTimesOut() = runTest {
        val t = PhoneTools(device, callTimeoutMs = 500)
        assertTrue(fails { t.callTool("wait", args("""{"ms":1500}""")) }.message!!.contains("timed out"))
    }

    @Test fun waitingForTheLockDoesNotCountTowardsTheTimeout() = runTest {
        val t = PhoneTools(device, callTimeoutMs = 12_000)
        val first = async { t.callTool("wait", args("""{"ms":10000}""")) }
        val second = async { t.callTool("wait", args("""{"ms":10000}""")) }
        assertFalse(first.await().isError)
        assertFalse(second.await().isError)
        assertEquals(20_000, currentTime)
    }
}

class AppMatcherTest {
    private val apps = FakeDevice().apps

    private fun found(q: String) = (AppMatcher.match(q, apps) as MatchResult.Found).app.packageName

    @Test fun matchesByPackageLabelCaseAndPartial() {
        assertEquals("com.android.settings", found("com.android.settings"))
        assertEquals("com.google.android.youtube", found("youtube"))
        assertEquals("com.android.settings", found("설정"))
        assertEquals("com.google.android.apps.youtube.music", found("youtube music"))
        assertEquals("com.google.android.apps.youtube.music", found("Music"))
        assertEquals("com.kakao.talk", found("톡"))
    }

    @Test fun ambiguousAndNotFound() {
        val amb = AppMatcher.match("카카오", apps)
        assertIs<MatchResult.Ambiguous>(amb)
        assertEquals(2, amb.candidates.size)
        assertEquals(MatchResult.NotFound, AppMatcher.match("netflix", apps))
        assertEquals(MatchResult.NotFound, AppMatcher.match("  ", apps))
    }

    @Test fun aliasesFindAppsWithDifferentLabels() {
        val withBrowser = apps + listOf(
            AppInfo("브라우저", "com.sec.android.app.sbrowser"),
            AppInfo("일로아", "com.sec.android.app.sbrowser.webapk.w764c"),
        )
        fun pkg(q: String) = (AppMatcher.match(q, withBrowser) as MatchResult.Found).app.packageName
        assertEquals("com.sec.android.app.sbrowser", pkg("삼성 인터넷"))
        assertEquals("com.sec.android.app.sbrowser", pkg("Samsung Internet"))
        assertEquals("com.sec.android.app.sbrowser", pkg("인터넷"))
        assertEquals("com.kakao.talk", pkg("카톡"))
        assertEquals("com.google.android.youtube", pkg("유튜브"))
        // Alias whose package is not installed falls through to normal matching.
        assertEquals(MatchResult.NotFound, AppMatcher.match("크롬", withBrowser))
    }

    @Test fun filterSortsAndMatchesPackage() {
        assertEquals(listOf("YouTube", "YouTube Music"), AppMatcher.filter("google", apps).map { it.label })
        assertEquals(5, AppMatcher.filter(null, apps).size)
    }
}
