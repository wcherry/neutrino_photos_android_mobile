package com.neutrino.photos.core

import com.neutrino.photos.core.media.SlideOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import kotlin.random.Random

class SlideOrderTest {
    @Test fun inOrderAndRound() {
        val order = SlideOrder(3, shuffle = false)
        assertEquals(listOf(0, 1, 2, 0, 1), List(5) { order.next() })
    }

    @Test fun shuffledShowsEachOnceARoundAndNeverTwiceRunning() {
        repeat(200) { seed ->
            val order = SlideOrder(4, shuffle = true, Random(seed))
            val rounds = List(5) { List(4) { order.next() } }
            rounds.forEach { assertEquals(setOf(0, 1, 2, 3), it.toSet()) }
            rounds.flatten().zipWithNext().forEach { (a, b) -> assertNotEquals(a, b) }
        }
    }

    @Test fun backRetracesThenGoesForwardTheSameWay() {
        val order = SlideOrder(50, shuffle = true, Random(1))
        val seen = List(4) { order.next() }
        assertEquals(listOf(seen[2], seen[1], seen[0], seen[0]), List(4) { order.back() })
        assertEquals(seen.drop(1), List(3) { order.next() })
    }

    @Test fun peekAgreesWithWhatComes() {
        val order = SlideOrder(10, shuffle = true, Random(2))
        order.next()
        val ahead = order.peek(2)
        assertEquals(ahead, List(2) { order.next() })
        order.back()
        assertEquals(ahead[1], order.peek(2).first())
    }

    @Test fun oneSlideAndALongNight() {
        val one = SlideOrder(1, shuffle = true)
        assertEquals(listOf(0, 0, 0), List(3) { one.next() })
        val order = SlideOrder(7, shuffle = true, Random(3))
        val counts = IntArray(7)
        repeat(7000) { counts[order.next()]++ }
        assertEquals(List(7) { 1000 }, counts.toList())
    }
}
