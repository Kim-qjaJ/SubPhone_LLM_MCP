package com.github.kimqjaj.phonemcp.core.apps

import java.util.Locale

data class AppInfo(val label: String, val packageName: String)

sealed interface MatchResult {
    data class Found(val app: AppInfo) : MatchResult
    data class Ambiguous(val candidates: List<AppInfo>) : MatchResult
    data object NotFound : MatchResult
}

/** Finds a launcher app by package name or label (case-insensitive, partial, Korean OK). */
object AppMatcher {
    private const val MAX_CANDIDATES = 15

    /**
     * Common names → packages, for apps whose launcher label differs from what people call them
     * (e.g. Samsung Internet is labelled "브라우저"/"Internet" depending on One UI version).
     * Keys are normalized (lowercase, no spaces). Only installed packages are considered.
     */
    private val ALIASES: Map<String, Set<String>> = buildMap {
        fun alias(pkgs: Set<String>, vararg names: String) = names.forEach { put(normalize(it), pkgs) }
        alias(setOf("com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta"),
            "삼성 인터넷", "삼성인터넷", "samsung internet", "인터넷", "internet", "브라우저", "browser", "sbrowser")
        alias(setOf("com.android.chrome"), "크롬", "chrome", "구글 크롬", "google chrome")
        alias(setOf("com.kakao.talk"), "카톡", "카카오톡", "kakaotalk", "kakao talk")
        alias(setOf("com.google.android.youtube"), "유튜브", "유투브", "youtube")
        alias(setOf("com.google.android.apps.youtube.music"), "유튜브 뮤직", "유튜브뮤직", "youtube music")
        alias(setOf("com.android.vending"), "플레이스토어", "플레이 스토어", "play store", "google play", "구글 플레이")
        alias(setOf("com.sec.android.app.samsungapps"), "갤럭시 스토어", "galaxy store")
        alias(setOf("com.sec.android.gallery3d"), "갤러리", "gallery", "사진첩")
        alias(setOf("com.sec.android.app.camera"), "카메라", "camera")
        alias(setOf("com.samsung.android.messaging", "com.google.android.apps.messaging"), "메시지", "문자", "messages", "sms")
        alias(setOf("com.samsung.android.dialer", "com.google.android.dialer"), "전화", "phone", "dialer")
        alias(setOf("com.samsung.android.app.contacts", "com.google.android.contacts"), "연락처", "contacts")
        alias(setOf("com.sec.android.app.myfiles"), "내 파일", "내파일", "파일", "my files", "files")
        alias(setOf("com.android.settings"), "설정", "settings", "환경설정")
        alias(setOf("com.samsung.android.calendar", "com.google.android.calendar"), "캘린더", "달력", "calendar")
        alias(setOf("com.sec.android.app.clockpackage"), "시계", "알람", "clock", "alarm")
        alias(setOf("com.sec.android.app.popupcalculator"), "계산기", "calculator")
        alias(setOf("com.nhn.android.search"), "네이버", "naver")
        alias(setOf("net.daum.android.map", "com.kakao.map"), "카카오맵", "kakao map", "카카오 지도")
        alias(setOf("com.nhn.android.nmap"), "네이버 지도", "네이버지도", "naver map")
        alias(setOf("com.google.android.apps.maps"), "구글 지도", "구글지도", "google maps", "maps")
        alias(setOf("com.google.android.gm"), "지메일", "gmail")
        alias(setOf("com.discord"), "디스코드", "discord")
        alias(setOf("com.tailscale.ipn"), "테일스케일", "tailscale")
    }

    fun normalize(s: String): String = s.lowercase(Locale.ROOT).filterNot { it.isWhitespace() }

    fun match(query: String, apps: List<AppInfo>): MatchResult {
        val q = query.trim()
        if (q.isEmpty()) return MatchResult.NotFound
        val nq = normalize(q)

        apps.firstOrNull { it.packageName.equals(q, ignoreCase = true) }?.let { return MatchResult.Found(it) }

        pick(apps.filter { normalize(it.label) == nq })?.let { return it }
        ALIASES[nq]?.let { pkgs -> pick(apps.filter { it.packageName in pkgs }) }?.let { return it }
        pick(apps.filter { normalize(it.label).startsWith(nq) })?.let { return it }
        pick(apps.filter { normalize(it.label).contains(nq) || it.packageName.lowercase(Locale.ROOT).contains(nq) })
            ?.let { return it }
        return MatchResult.NotFound
    }

    private fun pick(list: List<AppInfo>): MatchResult? = when {
        list.isEmpty() -> null
        list.distinctBy { it.packageName }.size == 1 -> MatchResult.Found(list.first())
        else -> MatchResult.Ambiguous(list.distinctBy { it.packageName }.sortedBy { it.label.length }.take(MAX_CANDIDATES))
    }

    fun filter(query: String?, apps: List<AppInfo>): List<AppInfo> {
        val sorted = apps.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        if (query.isNullOrBlank()) return sorted
        val nq = normalize(query)
        return sorted.filter { normalize(it.label).contains(nq) || it.packageName.lowercase(Locale.ROOT).contains(nq) }
    }
}
