package com.github.kimqjaj.phonemcp.core.tree

/** A numbered element of a snapshot. [node] is the platform node (adapter) it came from. */
class SnapshotEntry(
    val id: Int,
    val node: UiNode,
    val bounds: Rect,
    val type: String,
    val label: String,
)

class Snapshot(
    val sequence: Long,
    val text: String,
    val entries: Map<Int, SnapshotEntry>,
    val packageName: String?,
    /** Largest visible scrollable node over the whole tree (not limited by the element cap). */
    val largestScrollable: UiNode?,
    val truncated: Boolean,
)

/**
 * Compresses accessibility trees into numbered lines, e.g.
 * ```
 * [package: com.google.android.youtube]
 * [3] EditText hint="Search" (focused)
 * [7] Button "Send"
 * [12] Text "Settings" (clickable)
 * ```
 */
class TreeSerializer(
    private val maxTextLength: Int = 100,
    private val maxElements: Int = 300,
    private val maxMergedChildTexts: Int = 3,
) {
    fun serialize(
        windows: List<WindowRoot>,
        sequence: Long,
        imeVisible: Boolean = false,
        includeBounds: Boolean = false,
    ): Snapshot {
        val out = StringBuilder()
        val entries = LinkedHashMap<Int, SnapshotEntry>()
        var nextId = 1
        var omitted = 0
        var largestScrollable: UiNode? = null

        fun considerScrollable(n: UiNode) {
            if (n.isScrollable && n.isVisible && n.bounds.area > (largestScrollable?.bounds?.area ?: -1)) {
                largestScrollable = n
            }
        }

        /** [coveringLabel]: label of the nearest emitted clickable ancestor, if any. */
        fun visit(node: UiNode, mergedIntoAncestor: Boolean, coveringLabel: String?) {
            if (!node.isVisible) return
            considerScrollable(node)

            val interactive = node.isClickable || node.isLongClickable || node.isEditable ||
                node.isScrollable || node.isCheckable
            val ownText = ownLabel(node)
            val hint = node.hintText?.takeIf { it.isNotBlank() }
            var childrenMerged = mergedIntoAncestor

            var childCover = coveringLabel

            val include = interactive || ownText != null || hint != null
            // Plain text already shown as (part of) a clickable ancestor's label is not repeated:
            // either merged into it by us, or already contained in it (web pages often do this).
            val skipAsMerged = include && !interactive && hint == null &&
                (mergedIntoAncestor || (ownText != null && coveringLabel != null && coveringLabel.contains(ownText.trim())))

            if (include && !skipAsMerged) {
                var label = ownText
                if (label == null && (node.isClickable || node.isLongClickable) && !node.isEditable) {
                    label = mergedChildText(node)
                    if (label != null) childrenMerged = true
                } else if (interactive) {
                    childrenMerged = false
                }
                if ((node.isClickable || node.isLongClickable) && label != null) childCover = label
                else if (interactive) childCover = null
                if (entries.size < maxElements) {
                    val id = nextId++
                    val type = typeName(node)
                    entries[id] = SnapshotEntry(id, node, node.bounds, type, label.orEmpty())
                    out.append(formatLine(id, type, node, label, hint, includeBounds)).append('\n')
                } else {
                    omitted++
                }
            }
            for (c in node.children) visit(c, childrenMerged, childCover)
        }

        val mainPackage = windows.firstOrNull()?.packageName
        out.append("[package: ").append(mainPackage ?: "unknown").append("]\n")
        if (imeVisible) out.append("[keyboard: shown]\n")
        windows.forEachIndexed { i, w ->
            if (i > 0) {
                out.append("--- window: ").append(w.packageName ?: "unknown")
                if (!w.title.isNullOrBlank()) out.append(" \"").append(clean(w.title)).append('"')
                out.append(" ---\n")
            }
            visit(w.root, mergedIntoAncestor = false, coveringLabel = null)
        }
        if (entries.isEmpty()) {
            out.append("(no accessible elements; the screen may be a game, video, canvas or secure view — use screenshot)\n")
        }
        if (omitted > 0) {
            out.append("[truncated: $omitted more elements not shown (limit $maxElements). Scroll or use screenshot.]\n")
        }
        return Snapshot(sequence, out.toString().trimEnd(), entries, mainPackage, largestScrollable, omitted > 0)
    }

    private fun ownLabel(n: UiNode): String? {
        val t = n.text?.takeIf { it.isNotBlank() && !n.isShowingHint }
        val d = n.contentDescription?.takeIf { it.isNotBlank() }
        return t ?: d
    }

    private fun mergedChildText(node: UiNode): String? {
        val parts = ArrayList<String>()
        fun collect(n: UiNode) {
            if (parts.size >= maxMergedChildTexts || !n.isVisible) return
            for (c in n.children) {
                if (parts.size >= maxMergedChildTexts) return
                if (!c.isVisible) continue
                val l = if (c.isPassword) null else ownLabel(c)
                if (l != null && l !in parts) parts += l
                collect(c)
            }
        }
        collect(node)
        return if (parts.isEmpty()) null else parts.joinToString(" | ")
    }

    private fun formatLine(id: Int, type: String, n: UiNode, label: String?, hint: String?, includeBounds: Boolean): String {
        val sb = StringBuilder()
        sb.append('[').append(id).append("] ").append(type)
        when {
            n.isPassword -> if (!label.isNullOrEmpty() && !n.isShowingHint) sb.append(" \"••••\"")
            label != null -> sb.append(" \"").append(truncate(clean(label))).append('"')
        }
        if (hint != null && (label == null || n.isEditable) && hint != label) {
            sb.append(" hint=\"").append(truncate(clean(hint))).append('"')
        }
        val states = ArrayList<String>()
        if (n.isFocused) states += "focused"
        if (n.isCheckable) states += if (n.isChecked) "checked" else "unchecked"
        if (n.isSelected) states += "selected"
        if (!n.isEnabled) states += "disabled"
        if (n.isScrollable) states += "scrollable"
        if (n.isPassword) states += "password"
        if (n.isClickable && type !in INHERENTLY_CLICKABLE) states += "clickable"
        if (n.isLongClickable) states += "long-clickable"
        if (states.isNotEmpty()) sb.append(" (").append(states.joinToString(", ")).append(')')
        if (includeBounds) sb.append(' ').append(n.bounds)
        return sb.toString()
    }

    private fun truncate(s: String) = if (s.length <= maxTextLength) s else s.take(maxTextLength) + "…"

    private fun clean(s: String) = s.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ').replace('"', '\'').trim()

    companion object {
        private val INHERENTLY_CLICKABLE = setOf(
            "Button", "ImageButton", "CheckBox", "Switch", "RadioButton", "ToggleButton", "EditText", "Tab",
        )
        private val CONTAINERS = setOf(
            "View", "ViewGroup", "FrameLayout", "LinearLayout", "RelativeLayout", "ConstraintLayout",
            "CoordinatorLayout", "CardView", "MaterialCardView", "ComposeView", "AndroidComposeView",
        )

        fun typeName(n: UiNode): String {
            val simple = n.className?.substringAfterLast('.')?.substringAfterLast('$').orEmpty()
            return when {
                n.isEditable -> "EditText"
                simple == "TextView" || simple == "AppCompatTextView" || simple == "MaterialTextView" -> "Text"
                simple == "ImageView" || simple == "AppCompatImageView" -> "Image"
                simple.endsWith("Button") && simple.contains("Image") -> "ImageButton"
                simple.endsWith("Button") && simple.contains("Radio") -> "RadioButton"
                simple.endsWith("Button") && simple.contains("Toggle") -> "ToggleButton"
                simple.endsWith("Button") -> "Button"
                simple.contains("CheckBox") -> "CheckBox"
                simple.contains("Switch") -> "Switch"
                simple == "RecyclerView" || simple == "ListView" || simple == "ScrollView" ||
                    simple == "HorizontalScrollView" || simple == "NestedScrollView" || simple == "ViewPager" -> "List"
                simple.isEmpty() || simple in CONTAINERS -> if (n.isCheckable) "CheckBox" else "View"
                else -> simple
            }
        }
    }
}
