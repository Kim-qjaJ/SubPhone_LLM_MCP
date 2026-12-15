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

    fun normalize(s: String): String = s.lowercase(Locale.ROOT).filterNot { it.isWhitespace() }

    fun match(query: String, apps: List<AppInfo>): MatchResult {
        val q = query.trim()
        if (q.isEmpty()) return MatchResult.NotFound
        val nq = normalize(q)

        apps.firstOrNull { it.packageName.equals(q, ignoreCase = true) }?.let { return MatchResult.Found(it) }

        pick(apps.filter { normalize(it.label) == nq })?.let { return it }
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
