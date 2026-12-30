package app.blitzfiles.view.pdf

/**
 * Pages one under another, each as wide as the view, in pixels at zoom 1. A page whose size isn't
 * known yet is given the estimated shape, which is the first page's once that is known. Plain
 * maths: nothing here needs Android.
 */
class PageLayout(private val gap: Int) {
    var count = 0
        private set
    var width = 0
        private set
    /** Height for each pixel of width. */
    private var estimate = A4
    /** 0 while not known. */
    private var shapes = FloatArray(0)
    private var tops = DoubleArray(1)

    val height get() = if (count == 0) 0.0 else tops[count] - gap

    fun reset(count: Int, guess: Float = A4) {
        this.count = count
        estimate = clamp(guess)
        shapes = FloatArray(count)
        tops = DoubleArray(count + 1)
        rebuild()
    }

    fun setWidth(width: Int) {
        this.width = width
        rebuild()
    }

    /** Takes effect at the next [rebuild]. */
    fun set(page: Int, shape: Float) {
        shapes[page] = clamp(shape)
        if (page == 0) estimate = shapes[0]
    }

    fun rebuild() {
        var y = 0.0
        for (i in 0 until count) {
            tops[i] = y
            y += pageHeight(i) + gap
        }
        tops[count] = y
    }

    fun known(page: Int) = shapes[page] > 0

    fun shape(page: Int) = if (known(page)) shapes[page] else estimate

    fun top(page: Int) = tops[page]

    fun pageHeight(page: Int) = (width * shape(page)).toDouble()

    /** The page at [y]; a gap counts to the page above it. */
    fun pageAt(y: Double): Int {
        var low = 0
        var high = count - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (tops[mid] <= y) low = mid else high = mid - 1
        }
        return maxOf(0, low)
    }

    /**
     * Where [y] is after [change], so that what was at it stays put: the same share of the way
     * down the same page.
     */
    inline fun keeping(y: Double, change: () -> Unit): Double {
        if (count == 0) {
            change()
            return y
        }
        val page = pageAt(y)
        val tall = pageHeight(page)
        val into = y - top(page)
        change()
        val now = pageHeight(page)
        val kept = if (tall <= 0 || into < 0) into
            else if (into <= tall) into / tall * now
            else now + (into - tall)
        return top(page) + kept
    }

    private fun clamp(shape: Float) =
        if (shape > 0) shape.coerceIn(FLATTEST, TALLEST) else estimate

    companion object {
        const val A4 = 1.414f
        private const val FLATTEST = 0.05f
        private const val TALLEST = 40f
    }
}
