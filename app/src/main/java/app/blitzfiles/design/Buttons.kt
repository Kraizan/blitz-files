package app.blitzfiles.design

import android.content.Context
import android.widget.Button
import app.blitzfiles.R

/** How a text button looks: words alone, a quiet pill, or the pill of the main action. */
enum class Look { PLAIN, TONAL, FILLED, DANGER }

/** A text button, at least 48dp each way. */
fun Context.textButton(
    text: CharSequence, look: Look = Look.PLAIN, onClick: () -> Unit,
) = Button(this).apply {
    this.text = text
    isAllCaps = false
    style(TextStyle.BUTTON, when (look) {
        Look.FILLED -> R.color.on_accent
        Look.DANGER -> R.color.on_danger
        else -> R.color.accent
    })
    background = when (look) {
        Look.PLAIN -> null
        Look.TONAL -> rounded(R.color.surface_high, Radius.PILL)
        Look.FILLED -> rounded(R.color.accent, Radius.PILL)
        Look.DANGER -> rounded(R.color.danger, Radius.PILL)
    }
    foreground = pressRounded(Radius.PILL)
    minHeight = dp(Space.TOUCH)
    minimumHeight = dp(Space.TOUCH)
    minWidth = dp(Space.TOUCH)
    minimumWidth = dp(Space.TOUCH)
    setPadding(dp(Space.EDGE), dp(Space.TIGHT), dp(Space.EDGE), dp(Space.TIGHT))
    stateListAnimator = null
    setOnClickListener { onClick() }
}
