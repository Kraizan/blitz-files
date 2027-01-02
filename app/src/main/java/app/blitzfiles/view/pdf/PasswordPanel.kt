package app.blitzfiles.view.pdf

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.design.Radius
import app.blitzfiles.design.Space
import app.blitzfiles.design.TextStyle
import app.blitzfiles.design.dp
import app.blitzfiles.design.rounded
import app.blitzfiles.design.style


/** Asks for a PDF's password. What is typed is passed on once and kept nowhere. */
@SuppressLint("ViewConstructor")
internal class PasswordPanel(context: Context, private val submit: (String) -> Unit) :
    ScrollView(context) {
    private val wrong = text(R.string.pdf_wrong_password, TextStyle.ENTRY, R.color.viewer_ink_soft)
    private val field = EditText(context).apply {
        hint = context.getString(R.string.pdf_password)
        style(TextStyle.ENTRY, R.color.viewer_ink)
        setHintTextColor(context.getColor(R.color.viewer_ink_soft))
        background = ColorDrawable(context.getColor(R.color.viewer_surface))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
        minHeight = context.dp(Space.TOUCH)
        setPadding(context.dp(Space.MID), context.dp(Space.SMALL),
            context.dp(Space.MID), context.dp(Space.SMALL))
        setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) send()
            true
        }
    }

    init {
        isFillViewport = true
        val button = text(R.string.pdf_unlock, TextStyle.BUTTON, R.color.viewer_on_accent).apply {
            gravity = Gravity.CENTER
            minHeight = context.dp(Space.TOUCH)
            background = context.rounded(R.color.viewer_accent, Radius.PILL)
            isFocusable = true
            accessibilityDelegate = ButtonRole
            setOnClickListener { send() }
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            val edge = context.dp(Space.EDGE)
            setPadding(edge, edge, edge, edge)
            addView(text(R.string.pdf_locked, TextStyle.ENTRY, R.color.viewer_ink))
            addView(wrong, below(Space.SMALL))
            addView(field, below(Space.MID))
            addView(button, below(Space.MID))
        }
        addView(column, FrameLayout.LayoutParams(-1, -2))
    }

    private fun below(gap: Int) = LinearLayout.LayoutParams(-1, -2).apply {
        topMargin = context.dp(gap)
    }

    private fun text(words: Int, style: TextStyle, colour: Int) = TextView(context).apply {
        setText(words)
        style(style, colour)
    }

    /** [again] after a password that was not right. */
    fun ask(again: Boolean) {
        wrong.visibility = if (again) View.VISIBLE else View.GONE
        if (again) wrong.announceForAccessibility(wrong.text)
        visibility = View.VISIBLE
        // Once it has been laid out: before that the keyboard has nothing to type into.
        field.post {
            field.requestFocus()
            context.getSystemService(InputMethodManager::class.java).showSoftInput(field, 0)
        }
    }

    fun dismiss() {
        field.text.clear()
        context.getSystemService(InputMethodManager::class.java)
            .hideSoftInputFromWindow(windowToken, 0)
        visibility = View.GONE
    }

    private fun send() {
        val typed = field.text.toString()
        if (typed.isEmpty()) return
        dismiss()
        submit(typed)
    }

    private object ButtonRole : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(
            host: View, info: android.view.accessibility.AccessibilityNodeInfo,
        ) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.Button"
        }
    }
}
