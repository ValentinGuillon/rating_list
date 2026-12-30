package com.valenting.ratinglist.ui.screens.card

/** Matches two deliberate, nearby taps using event time, not composition or
 * wall-clock time. A drag, pinch or long hold invalidates the tap sequence. */
internal class GalleryDoubleTap(private val minimumGap: Long, private val maximumGap: Long,
    private val maximumPress: Long, private val maximumDistance: Float) {
    private data class Tap(val up: Long, val x: Float, val y: Float)
    private var previous: Tap? = null

    fun cancel() { previous = null }

    fun tap(down: Long, up: Long, x: Float, y: Float): Boolean {
        if (up - down !in 0L until maximumPress) { cancel(); return false }
        val first = previous
        val matched = first != null && down - first.up in minimumGap..maximumGap &&
            (x - first.x) * (x - first.x) + (y - first.y) * (y - first.y) <= maximumDistance * maximumDistance
        previous = if (matched) null else Tap(up, x, y)
        return matched
    }
}
