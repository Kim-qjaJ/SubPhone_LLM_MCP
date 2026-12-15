package com.github.kimqjaj.phonemcp.core.tree

import com.github.kimqjaj.phonemcp.core.mcp.ToolException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

data class FakeNode(
    override val className: String? = "android.view.ViewGroup",
    override val text: String? = null,
    override val contentDescription: String? = null,
    override val hintText: String? = null,
    override val isShowingHint: Boolean = false,
    override val viewId: String? = null,
    override val bounds: Rect = Rect(0, 0, 100, 100),
    override val isVisible: Boolean = true,
    override val isClickable: Boolean = false,
    override val isLongClickable: Boolean = false,
    override val isEditable: Boolean = false,
    override val isScrollable: Boolean = false,
    override val isCheckable: Boolean = false,
    override val isChecked: Boolean = false,
    override val isSelected: Boolean = false,
    override val isEnabled: Boolean = true,
    override val isFocused: Boolean = false,
    override val isPassword: Boolean = false,
    override val children: List<UiNode> = emptyList(),
) : UiNode

private fun text(t: String, vararg extra: FakeNode) = FakeNode(className = "android.widget.TextView", text = t, children = extra.toList())

class TreeSerializerTest {
    private val ser = TreeSerializer()

    private fun lines(snapshot: Snapshot) = snapshot.text.lines()

    @Test fun basicLinesMatchSpecFormat() {
        val root = FakeNode(children = listOf(
            FakeNode(className = "android.widget.EditText", isEditable = true, isClickable = true, isFocused = true,
                text = "검색", isShowingHint = true, hintText = "검색"),
            FakeNode(className = "android.widget.Button", text = "보내기", isClickable = true),
            FakeNode(className = "android.widget.TextView", text = "설정", isClickable = true),
        ))
        val s = ser.serialize(listOf(WindowRoot("com.google.android.youtube", root)), 1)
        assertEquals(
            listOf(
                "[package: com.google.android.youtube]",
                "[1] EditText hint=\"검색\" (focused)",
                "[2] Button \"보내기\"",
                "[3] Text \"설정\" (clickable)",
            ),
            lines(s),
        )
        assertEquals(3, s.entries.size)
        assertEquals("보내기", s.entries[2]!!.label)
    }

    @Test fun layoutContainersWithoutContentAreOmitted() {
        val root = FakeNode(children = listOf(FakeNode(children = listOf(FakeNode(children = listOf(text("hi")))))))
        val s = ser.serialize(listOf(WindowRoot("p", root)), 1)
        assertEquals(listOf("[package: p]", "[1] Text \"hi\""), lines(s))
    }

    @Test fun clickableContainerUsesChildTextsAndHidesThem() {
        val row = FakeNode(isClickable = true, children = listOf(
            FakeNode(className = "android.widget.ImageView"),
            text("Wi-Fi"),
            text("Connected"),
            FakeNode(className = "android.widget.Switch", isCheckable = true, isChecked = true, isClickable = true),
        ))
        val s = ser.serialize(listOf(WindowRoot("settings", FakeNode(children = listOf(row)))), 1)
        assertEquals(
            listOf(
                "[package: settings]",
                "[1] View \"Wi-Fi | Connected\" (clickable)",
                "[2] Switch (checked)",
            ),
            lines(s),
        )
    }

    @Test fun childTextAlreadyInClickableLabelIsNotRepeated() {
        val card = FakeNode(contentDescription = "협동작전 시작 D-2 크라켄", isClickable = true, children = listOf(
            text("협동작전"),
            text("크라켄"),
            text("접속 129명"),
            FakeNode(className = "android.widget.Button", text = "크라켄", isClickable = true),
        ))
        assertEquals(
            listOf(
                "[package: web]",
                "[1] View \"협동작전 시작 D-2 크라켄\" (clickable)",
                "[2] Text \"접속 129명\"",
                "[3] Button \"크라켄\"",
            ),
            lines(ser.serialize(listOf(WindowRoot("web", FakeNode(children = listOf(card)))), 1)),
        )
    }

    @Test fun statesAreShown() {
        val root = FakeNode(children = listOf(
            FakeNode(className = "android.widget.CheckBox", text = "Agree", isCheckable = true, isClickable = true),
            FakeNode(className = "android.widget.Button", text = "Next", isClickable = true, isEnabled = false),
            FakeNode(className = "android.widget.TextView", text = "Tab", isSelected = true, isLongClickable = true),
            FakeNode(className = "androidx.recyclerview.widget.RecyclerView", isScrollable = true),
        ))
        assertEquals(
            listOf(
                "[package: p]",
                "[1] CheckBox \"Agree\" (unchecked)",
                "[2] Button \"Next\" (disabled)",
                "[3] Text \"Tab\" (selected, long-clickable)",
                "[4] List (scrollable)",
            ),
            lines(ser.serialize(listOf(WindowRoot("p", root)), 1)),
        )
    }

    @Test fun passwordValueIsMasked() {
        val root = FakeNode(children = listOf(
            FakeNode(className = "android.widget.EditText", isEditable = true, isPassword = true, text = "hunter2", hintText = "Password"),
        ))
        val s = ser.serialize(listOf(WindowRoot("p", root)), 1)
        assertFalse(s.text.contains("hunter2"))
        assertEquals("[1] EditText \"••••\" hint=\"Password\" (password)", lines(s)[1])
    }

    @Test fun passwordTextIsNotMergedIntoParentLabel() {
        val root = FakeNode(isClickable = true, children = listOf(FakeNode(isPassword = true, text = "secret")))
        assertFalse(ser.serialize(listOf(WindowRoot("p", root)), 1).text.contains("secret"))
    }

    @Test fun invisibleSubtreesAreSkipped() {
        val root = FakeNode(children = listOf(FakeNode(isVisible = false, children = listOf(text("ghost"))), text("real")))
        val s = ser.serialize(listOf(WindowRoot("p", root)), 1)
        assertFalse(s.text.contains("ghost"))
    }

    @Test fun longTextIsTruncatedAndNewlinesFlattened() {
        val s = TreeSerializer(maxTextLength = 10).serialize(listOf(WindowRoot("p", text("line1\nline2 is long \"q\""))), 1)
        assertEquals("[1] Text \"line1 line…\"", lines(s)[1])
    }

    @Test fun elementCapReportsTruncation() {
        val root = FakeNode(children = (1..10).map { text("t$it") })
        val s = TreeSerializer(maxElements = 3).serialize(listOf(WindowRoot("p", root)), 1)
        assertEquals(3, s.entries.size)
        assertTrue(s.truncated)
        assertTrue(s.text.endsWith("[truncated: 7 more elements not shown (limit 3). Scroll or use screenshot.]"))
    }

    @Test fun keyboardAndExtraWindowsAndBounds() {
        val s = ser.serialize(
            listOf(
                WindowRoot("app", text("main")),
                WindowRoot("com.android.systemui", FakeNode(className = "android.widget.Button", text = "Allow", isClickable = true, bounds = Rect(10, 20, 30, 40)), "Permission"),
            ),
            1, imeVisible = true, includeBounds = true,
        )
        assertEquals(
            listOf(
                "[package: app]",
                "[keyboard: shown]",
                "[1] Text \"main\" [0,0][100,100]",
                "--- window: com.android.systemui \"Permission\" ---",
                "[2] Button \"Allow\" [10,20][30,40]",
            ),
            lines(s),
        )
    }

    @Test fun emptyScreenExplains() {
        val s = ser.serialize(listOf(WindowRoot("game", FakeNode())), 1)
        assertTrue(s.text.contains("use screenshot"))
    }

    @Test fun largestScrollableIsFoundEvenBeyondCap() {
        val small = FakeNode(isScrollable = true, bounds = Rect(0, 0, 10, 10))
        val big = FakeNode(isScrollable = true, bounds = Rect(0, 0, 1000, 2000))
        val root = FakeNode(children = listOf(small, big))
        val s = TreeSerializer(maxElements = 1).serialize(listOf(WindowRoot("p", root)), 1)
        assertSame(big, s.largestScrollable)
    }

    @Test fun registryResolvesAndExplainsStaleIds() {
        val reg = SnapshotRegistry()
        assertTrue(assertFailsWith<ToolException> { reg.resolve(1) }.message!!.contains("Call get_screen"))
        reg.publish(ser.serialize(listOf(WindowRoot("p", FakeNode(children = listOf(text("a"), text("b"))))), reg.nextSequence()))
        assertEquals("b", reg.resolve(2).label)
        val e = assertFailsWith<ToolException> { reg.resolve(9) }
        assertTrue(e.message!!.contains("1..2"))
        assertTrue(e.message!!.contains("get_screen"))
    }
}
