package app.blitzfiles.browse

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.text.format.Formatter
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.core.Dates
import app.blitzfiles.core.ICON_FILE
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.SORT_DATE
import app.blitzfiles.core.SORT_SIZE
import app.blitzfiles.core.SORT_TYPE
import app.blitzfiles.core.extensionOf
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp

/** The bubble's cut, and the thumb's bar and what keeps it from the edge, dp. */
private const val BUBBLE_CUT = 12
private const val THUMB_WIDE = 8
private const val THUMB_INSET = 4

/** Screens a list must be longer than before it gets a thumb. */
private const val SCREENS = 4
private const val LINGER_MS = 1500L
private const val SLASH = '/'.code.toByte()

/**
 * The thumb beside a long list, and the bubble that says where it is. The thumb is a view of its
 * own, 48dp square, shown while the list is in use, so rows elsewhere get every touch. A tap on it
 * that doesn't drag goes to the row underneath. Search results, which are ranked, have none.
 */
class FastScroll(
    private val activity: Activity,
    private val views: BrowserViews,
    private val adapter: FileListAdapter,
    /** A drag has ended and the rows are still. */
    private val onRest: () -> Unit,
) {
    private val size = activity.dp(Space.TOUCH)
    private val accessibility = activity.getSystemService(AccessibilityManager::class.java)
    private val dates by lazy { Dates() }
    private val thumb = Thumb(activity)
    private val hideLater = Runnable { if (!accessibility.isEnabled) thumb.visibility = View.GONE }

    private val bubble = TextView(activity).apply {
        textSize = Style.BODY
        setTextColor(activity.getColor(R.color.on_strong))
        background = Slant(activity.getColor(R.color.strong), 0f, activity.dp(BUBBLE_CUT).toFloat())
        gravity = Gravity.CENTER
        minWidth = size
        minHeight = size
        setPadding(activity.dp(Space.EDGE), activity.dp(Space.SMALL),
            activity.dp(Space.EDGE), activity.dp(Space.SMALL))
        // The thumb says the same.
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
    }

    init {
        views.addAboveList(bubble, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            marginEnd = size
        })
        views.addAboveList(thumb, FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.END))
    }

    /** The list shows something else. */
    fun reset() {
        hide()
        views.list.post { update() }
    }

    fun hide() {
        thumb.visibility = View.GONE
        bubble.visibility = View.GONE
    }

    fun scrolled(dy: Int) {
        if (!update() || dy == 0 || adapter.dragging) return
        thumb.visibility = View.VISIBLE
        linger()
    }

    /** Entries on a screen. */
    private fun page(): Int {
        val first = views.layout.findFirstVisibleItemPosition()
        return if (first < 0) 0 else views.layout.findLastVisibleItemPosition() - first + 1
    }

    /** Puts the thumb where the list is. False if the list is too short for one. */
    fun update(): Boolean {
        if (adapter.dragging) return true
        val page = page()
        val count = adapter.itemCount
        val long = page > 0 && count > page * SCREENS && !adapter.listing.isResults &&
            views.list.visibility == View.VISIBLE && !views.homeShown
        if (!long) {
            hide()
            return false
        }
        val at = views.layout.findFirstVisibleItemPosition().toFloat() / (count - page)
        thumb.translationY = track() * at.coerceIn(0f, 1f)
        // TalkBack can't summon it by scrolling, so there it stays.
        if (accessibility.isEnabled) thumb.visibility = View.VISIBLE
        return true
    }

    private fun track() = maxOf(1, views.list.height - size).toFloat()

    private fun linger() {
        thumb.removeCallbacks(hideLater)
        thumb.postDelayed(hideLater, LINGER_MS)
    }

    private fun jump(at: Float) {
        val count = adapter.itemCount
        val position = if (at >= 1f) count - 1
            else (at * maxOf(0, count - page())).toInt().coerceIn(0, count - 1)
        if (position < 0) return
        views.layout.scrollToPositionWithOffset(position, 0)
        bubble.text = label(position)
        bubble.translationY = thumb.translationY
    }

    /** The first letter, date, size or type of entry [i], as the list is sorted. */
    private fun label(i: Int): String {
        val listing = adapter.listing
        if (i < 0 || i >= listing.list.count) return ""
        // A category says when each was added, unless it is sorted by something else.
        if (listing.category?.sortable != true || listing.order.by == SORT_DATE) {
            listing.dates?.let { return date(it[i]) }
        }
        val folder = listing.list.type(i) == PackedList.DIRECTORY
        fun folderName() = activity.resources.getStringArray(R.array.type_names)[ICON_FOLDER]
        return when (listing.order.by) {
            SORT_DATE -> listing.modified(i).let { if (it < 0) "" else date(it) }
            SORT_SIZE -> if (folder && !listing.folderTotals) folderName()
            else (listing.sizes?.get(i) ?: listing.size(i)).let {
                if (it < 0) "" else Formatter.formatShortFileSize(activity, it)
            }
            SORT_TYPE -> if (folder) folderName() else extensionOf(name(listing, i)).ifEmpty {
                activity.resources.getStringArray(R.array.type_names)[ICON_FILE]
            }
            else -> name(listing, i).let {
                if (it.isEmpty()) "" else String(Character.toChars(it.codePointAt(0))).uppercase()
            }
        }
    }

    private fun date(seconds: Long) = dates.day(seconds)

    private fun name(listing: Listing, i: Int): String {
        val list = listing.list
        val end = list.end(i)
        var start = end
        while (start > list.start(i) && list.bytes[start - 1] != SLASH) start--
        return String(list.bytes, start, end - start, Charsets.UTF_8)
    }

    @SuppressLint("ViewConstructor")
    private inner class Thumb(context: Context) : View(context) {
        private val idle = context.getColor(R.color.ink_soft)
        private val held = context.getColor(R.color.strong)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val touchArea = Rect()
        private val exclusion = listOf(touchArea)
        private var downY = 0f
        private var startY = 0f

        init {
            visibility = GONE
            isFocusable = true
            contentDescription = context.getString(R.string.fast_scroll)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        override fun onDraw(canvas: Canvas) {
            val bar = context.dp(THUMB_WIDE).toFloat()
            val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) context.dp(THUMB_INSET).toFloat()
                else width - bar - context.dp(THUMB_INSET)
            paint.color = if (adapter.dragging) held else idle
            canvas.drawRect(left, 0f, left + bar, height.toFloat(), paint)
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            // Keeps the system's back gesture off the thumb.
            touchArea.set(0, 0, width, height)
            systemGestureExclusionRects = exclusion
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent.requestDisallowInterceptTouchEvent(true)
                    removeCallbacks(hideLater)
                    downY = event.rawY
                    startY = translationY
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!adapter.dragging && kotlin.math.abs(event.rawY - downY) > slop) {
                        // Before stopScroll, which would otherwise ask for thumbnails.
                        adapter.dragging = true
                        views.list.stopScroll()
                        bubble.visibility = VISIBLE
                        invalidate()
                    }
                    if (adapter.dragging) {
                        translationY = (startY + event.rawY - downY).coerceIn(0f, track())
                        jump(translationY / track())
                    }
                }
                MotionEvent.ACTION_UP -> if (adapter.dragging) rest() else {
                    views.list.findChildViewUnder(event.x + left - views.list.left,
                        event.y + translationY)?.performClick()
                    linger()
                }
                MotionEvent.ACTION_CANCEL -> rest()
            }
            return true
        }

        private fun rest() {
            adapter.dragging = false
            bubble.visibility = GONE
            invalidate()
            linger()
            // After the rows of the last jump are laid out.
            views.list.post { onRest() }
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(hideLater)
            adapter.dragging = false
            super.onDetachedFromWindow()
        }

        override fun getAccessibilityClassName(): CharSequence = "android.widget.SeekBar"

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.stateDescription = label(views.layout.findFirstVisibleItemPosition())
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }

        /** A tenth of the list at a time. */
        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            val step = when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1
                else -> return super.performAccessibilityAction(action, arguments)
            }
            val count = adapter.itemCount
            val to = (views.layout.findFirstVisibleItemPosition() + step * maxOf(1, count / 10))
                .coerceIn(0, maxOf(0, count - 1))
            views.layout.scrollToPositionWithOffset(to, 0)
            stateDescription = label(to)
            views.list.post {
                update()
                onRest()
            }
            return true
        }
    }
}
