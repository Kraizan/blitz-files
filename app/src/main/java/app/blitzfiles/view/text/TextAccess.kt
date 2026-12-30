package app.blitzfiles.view.text

import android.graphics.Rect
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider

private const val NO_ROW = -1

/** What a screen reader needs from the view. Rows are named by their slot in [RowStore]. */
interface AccessHost {
    /** Calls [action] with the slot and bounds of every row on screen. */
    fun visibleRows(action: (slot: Int, bounds: Rect) -> Unit)
    fun rowIn(slot: Int): PreparedRow?
    fun rowSlotAt(x: Float, y: Float): Int
    fun page(forward: Boolean): Boolean
    fun tapped()
    fun copyRow(row: PreparedRow)
}

/** Each row on screen is a node of its own, so that it is read line by line. */
class TextAccess(private val view: View, private val host: AccessHost) : AccessibilityNodeProvider() {
    private val manager = view.context.getSystemService(AccessibilityManager::class.java)
    private var focused = NO_ROW
    private var hovered = NO_ROW

    /** What is on screen has changed. */
    fun changed() {
        if (manager.isEnabled) view.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
        if (id == HOST_VIEW_ID) {
            val info = AccessibilityNodeInfo(view)
            view.onInitializeAccessibilityNodeInfo(info)
            host.visibleRows { slot, _ -> info.addChild(view, slot) }
            info.isScrollable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            return info
        }
        var bounds: Rect? = null
        host.visibleRows { slot, rect -> if (slot == id) bounds = Rect(rect) }
        val rect = bounds ?: return null
        val row = host.rowIn(id) ?: return null
        val info = AccessibilityNodeInfo(view, id)
        info.packageName = view.context.packageName
        info.className = "android.widget.TextView"
        info.setParent(view)
        info.text = row.number?.let { "$it, ${row.text}" } ?: row.text
        @Suppress("DEPRECATION")
        info.setBoundsInParent(rect)
        val onScreen = IntArray(2).also(view::getLocationOnScreen)
        rect.offset(onScreen[0], onScreen[1])
        info.setBoundsInScreen(rect)
        info.isVisibleToUser = true
        info.isEnabled = true
        info.isAccessibilityFocused = focused == id
        info.addAction(if (focused == id) AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS
            else AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK)
        return info
    }

    override fun performAction(id: Int, action: Int, arguments: Bundle?): Boolean {
        if (id == HOST_VIEW_ID) return when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> host.page(true)
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> host.page(false)
            else -> view.performAccessibilityAction(action, arguments)
        }
        when (action) {
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                focused = id
                view.invalidate()
                send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
            }
            AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                if (focused == id) focused = NO_ROW
                view.invalidate()
                send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
            }
            AccessibilityNodeInfo.ACTION_CLICK -> host.tapped()
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> host.copyRow(host.rowIn(id) ?: return false)
            else -> return false
        }
        return true
    }

    /** Touch exploration. */
    fun hover(event: MotionEvent): Boolean {
        if (!manager.isTouchExplorationEnabled) return false
        val id = if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) NO_ROW
            else host.rowSlotAt(event.x, event.y)
        if (id != hovered) {
            if (id != NO_ROW) send(id, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
            if (hovered != NO_ROW) send(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
            hovered = id
        }
        return true
    }

    @Suppress("DEPRECATION")
    private fun send(id: Int, type: Int) {
        if (!manager.isEnabled) return
        val event = AccessibilityEvent.obtain(type)
        event.packageName = view.context.packageName
        event.className = "android.widget.TextView"
        event.setSource(view, id)
        host.rowIn(id)?.let { event.text.add(it.text) }
        view.parent?.requestSendAccessibilityEvent(view, event)
    }
}
