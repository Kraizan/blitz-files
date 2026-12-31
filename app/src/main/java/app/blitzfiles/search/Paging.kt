package app.blitzfiles.search

/** Why a search is run, which says how its results take the place of those on screen. */
enum class Run {
    /** Another query: from the top. */
    NEW,
    /** The same one again, as after storage has changed: only what differs, in place. */
    QUIET,
    /** The same one, further down: more rows under those there are. */
    PAGE,
}

/** Each page asks for this many times what is on screen. */
private const val GROW = 5
/** Rows left below the screen when the next page is asked for. */
private const val LOAD_AHEAD = 60
/** Select all loads up to this many; past it, it says what it selected. */
const val SELECT_MOST = 20_000

/** Whether the row [lastVisible] of [count] loaded ones is near enough the end to load more. */
fun nearEnd(lastVisible: Int, count: Int) = lastVisible >= count - LOAD_AHEAD

/** The limit of the page after one that filled [loaded]. */
fun nextLimit(loaded: Int) = (loaded.toLong() * GROW).coerceIn(SEARCH_LIMIT.toLong(), Int.MAX_VALUE.toLong()).toInt()

/**
 * The number the title says for [shown] rows: [total] is all there are, or -1, and [more] that
 * the rows stopped at their limit. The second is whether it is only the first of them.
 */
fun matchCount(shown: Int, total: Int, more: Boolean): Pair<Int, Boolean> = when {
    !more -> shown to false
    total >= shown -> total to false
    else -> shown to true
}

/**
 * The order of one section of results by [keys], which are each entry's time or size: highest
 * first, equal ones as they were.
 */
fun highestFirst(keys: LongArray, from: Int, to: Int): List<Int> =
    (from until to).sortedByDescending { keys[it] }

/** How many results of the query on screen have been asked for, and what waits for them. */
internal class Pages {
    var limit = SEARCH_LIMIT
    /** The search that is loading more. */
    private var loading = 0
    /** To run once everything has been loaded. */
    private var onAll: (() -> Unit)? = null

    /** A new query starts from its first results. */
    fun reset() {
        limit = SEARCH_LIMIT
        forget()
    }

    /** Nothing waits for the rest any more. */
    fun forget() {
        onAll = null
    }

    fun loading(ticket: Int) = loading == ticket

    /** Search [ticket] loads a page. */
    fun load(ticket: Int) {
        loading = ticket
    }

    /** Asks the next search for the page after [loaded] results. */
    fun next(loaded: Int) {
        limit = nextLimit(loaded)
    }

    /** Asks the next search for everything, and keeps [then] to run when it is there. */
    fun all(then: () -> Unit) {
        onAll = then
        // More than there are, so that they are known to be all.
        limit = SELECT_MOST + 1
    }

    /** The page asked for is on screen. */
    fun arrived() {
        loading = 0
        onAll?.let {
            onAll = null
            it()
        }
    }
}
