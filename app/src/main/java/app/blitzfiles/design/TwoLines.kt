package app.blitzfiles.design

import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import androidx.annotation.ColorInt

/** A row's words in one view: [name], and under it [detail], smaller and in [color]. */
fun twoLines(name: String, detail: String, @ColorInt color: Int) =
    SpannableString("$name\n$detail").apply {
        val at = name.length + 1
        setSpan(RelativeSizeSpan(Style.DETAIL / Style.BODY), at, length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(ForegroundColorSpan(color), at, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
