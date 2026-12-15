package com.github.kimqjaj.phonemcp.accessibility

import android.view.accessibility.AccessibilityNodeInfo
import com.github.kimqjaj.phonemcp.core.tree.Rect
import com.github.kimqjaj.phonemcp.core.tree.UiNode
import android.graphics.Rect as AndroidRect

/** [UiNode] adapter over a live [AccessibilityNodeInfo]. Children are fetched lazily, once. */
class AccessibilityUiNode(val info: AccessibilityNodeInfo) : UiNode {
    override val className: String? get() = info.className?.toString()
    override val text: String? get() = info.text?.toString()
    override val contentDescription: String? get() = info.contentDescription?.toString()
    override val hintText: String? get() = info.hintText?.toString()
    override val isShowingHint: Boolean get() = info.isShowingHintText
    override val viewId: String? get() = info.viewIdResourceName
    override val bounds: Rect by lazy { info.screenBounds() }
    override val isVisible: Boolean get() = info.isVisibleToUser
    override val isClickable: Boolean get() = info.isClickable
    override val isLongClickable: Boolean get() = info.isLongClickable
    override val isEditable: Boolean get() = info.isEditable
    override val isScrollable: Boolean get() = info.isScrollable
    override val isCheckable: Boolean get() = info.isCheckable

    @Suppress("DEPRECATION")
    override val isChecked: Boolean get() = info.isChecked
    override val isSelected: Boolean get() = info.isSelected
    override val isEnabled: Boolean get() = info.isEnabled
    override val isFocused: Boolean get() = info.isFocused
    override val isPassword: Boolean get() = info.isPassword

    override val children: List<UiNode> by lazy {
        (0 until info.childCount).mapNotNull { i -> runCatching { info.getChild(i) }.getOrNull()?.let(::AccessibilityUiNode) }
    }
}

fun AccessibilityNodeInfo.screenBounds(): Rect {
    val r = AndroidRect()
    getBoundsInScreen(r)
    return Rect(r.left, r.top, r.right, r.bottom)
}
