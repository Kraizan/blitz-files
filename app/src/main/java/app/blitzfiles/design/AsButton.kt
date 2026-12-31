package app.blitzfiles.design

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo

/** TalkBack calls this a button. */
fun View.asButton() {
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.Button"
        }
    }
}
