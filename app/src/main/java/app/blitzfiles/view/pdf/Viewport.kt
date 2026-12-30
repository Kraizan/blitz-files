package app.blitzfiles.view.pdf

/**
 * What part of the [PageLayout] is on screen: [x], [y] is the top left in layout pixels, and a
 * layout pixel is [zoom] screen pixels. The edges are firm. Plain maths.
 */
class Viewport(private val layout: PageLayout) {
    var width = 0
    var height = 0
    var x = 0.0
        private set
    var y = 0.0
        private set
    var zoom = 1f
        private set

    val bottom get() = y + height / zoom
    val maxY get() = maxOf(0.0, layout.height - height / zoom)
    private val maxX get() = maxOf(0.0, layout.width - width / zoom.toDouble())

    fun moveTo(left: Double, top: Double) {
        x = left.coerceIn(0.0, maxX)
        y = top.coerceIn(0.0, maxY)
    }

    /** By screen pixels. */
    fun pan(dx: Float, dy: Float) = moveTo(x + dx / zoom, y + dy / zoom)

    /** What is at [focusX], [focusY] on screen stays there. */
    fun zoomTo(next: Float, focusX: Float, focusY: Float) {
        val atX = x + focusX / zoom
        val atY = y + focusY / zoom
        zoom = next.coerceIn(1f, MOST_ZOOM)
        moveTo(atX - focusX / zoom, atY - focusY / zoom)
    }

    fun reset() {
        zoom = 1f
        x = 0.0
        y = 0.0
    }

    companion object {
        const val MOST_ZOOM = 8f
        const val DOUBLE_TAP_ZOOM = 2.5f
    }
}
