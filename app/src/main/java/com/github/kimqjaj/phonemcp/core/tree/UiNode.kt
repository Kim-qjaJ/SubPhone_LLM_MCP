package com.github.kimqjaj.phonemcp.core.tree

/** Screen rectangle in real screen pixels. */
data class Rect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val area: Long get() = if (isEmpty) 0 else width.toLong() * height
    val isEmpty get() = width <= 0 || height <= 0
    override fun toString() = "[$left,$top][$right,$bottom]"
}

/** Android-independent view of an accessibility node, so tree logic can be unit tested. */
interface UiNode {
    val className: String?
    val text: String?
    val contentDescription: String?
    val hintText: String?
    /** True when [text] is actually the hint being displayed (empty field). */
    val isShowingHint: Boolean
    val viewId: String?
    val bounds: Rect
    val isVisible: Boolean
    val isClickable: Boolean
    val isLongClickable: Boolean
    val isEditable: Boolean
    val isScrollable: Boolean
    val isCheckable: Boolean
    val isChecked: Boolean
    val isSelected: Boolean
    val isEnabled: Boolean
    val isFocused: Boolean
    val isPassword: Boolean
    val children: List<UiNode>
}

/** One window to serialize. */
class WindowRoot(val packageName: String?, val root: UiNode, val title: String? = null)
