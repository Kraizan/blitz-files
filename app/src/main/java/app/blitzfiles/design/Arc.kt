package app.blitzfiles.design

import android.graphics.Path

/** The Arc's crackle: pairs of how far along and how far off its middle, dp. */
private val CRACKLE = floatArrayOf(0f, 0f, 6f, -5f, 9f, 2f, 14f, -3f, 17f, 5f, 23f, 0f)

/** How long the crackle is, and how far off its middle it reaches, dp. */
const val ARC_LONG = 23f
const val ARC_REACH = 5f

/**
 * The app's one piece of lightning, from ([x], [middle]) rightwards: home's storage bar ends in
 * it, and so does what a running operation has done. [density] is pixels to a dp.
 */
fun Path.crackle(x: Float, middle: Float, density: Float) {
    moveTo(x, middle)
    for (i in 2 until CRACKLE.size step 2) {
        lineTo(x + CRACKLE[i] * density, middle + CRACKLE[i + 1] * density)
    }
}
