package app.blitzfiles.design

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import app.blitzfiles.R
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_VIDEO

/**
 * A small mark for a file or folder of [kind] in the box of [side] at [left], [top], in the colour
 * of [mark]. [path] is only room to draw a folder in.
 */
fun drawKind(
    context: Context, canvas: Canvas, kind: Int, color: Int, mark: Paint, path: Path,
    left: Int, top: Int, side: Int,
) {
    if (kind == ICON_FOLDER) {
        drawFolder(canvas, path, mark, left.toFloat(), top + side * 0.1f, side.toFloat(),
            side * 0.8f)
        return
    }
    val id = when (kind) {
        ICON_IMAGE -> R.drawable.ic_image
        ICON_VIDEO -> R.drawable.ic_video
        ICON_AUDIO -> R.drawable.ic_audio
        else -> R.drawable.ic_document
    }
    context.icon(id, color).apply { setBounds(left, top, left + side, top + side) }.draw(canvas)
}
