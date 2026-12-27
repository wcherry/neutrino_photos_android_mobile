package com.neutrino.photos.core.media

import kotlin.random.Random

/**
 * Which of [size] slides comes next, without end. Shuffled, every slide shows once before any shows
 * again, and a new round never opens on the slide that closed the last. [back] retraces what was shown.
 */
class SlideOrder(private val size: Int, private val shuffle: Boolean, private val random: Random = Random.Default) {
    init { require(size > 0) }

    private val shown = ArrayDeque<Int>()
    private var at = -1
    private var round = emptyList<Int>()
    private var used = 0

    /** Moves on, and answers the slide to show. */
    fun next(): Int {
        if (at < shown.lastIndex) return shown[++at]
        if (used == round.size) {
            val last = shown.lastOrNull()
            round = if (shuffle) (0 until size).shuffled(random) else (0 until size).toList()
            if (size > 1 && round.first() == last) round = round.drop(1) + round.first()
            used = 0
        }
        shown += round[used++]
        if (shown.size > HISTORY) shown.removeFirst() else at++
        return shown[at]
    }

    /** The slide before, or the same one at the start of what is remembered. */
    fun back(): Int {
        if (at < 0) return next()
        if (at > 0) at--
        return shown[at]
    }

    /** The next [count] after the current one, without moving; fewer where a new round would begin. */
    fun peek(count: Int): List<Int> {
        val ahead = shown.drop(at + 1).take(count)
        return ahead + round.drop(used).take(count - ahead.size)
    }

    private companion object {
        const val HISTORY = 200
    }
}
