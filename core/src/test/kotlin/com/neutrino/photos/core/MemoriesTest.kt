package com.neutrino.photos.core

import com.neutrino.photos.core.media.Memories
import com.neutrino.photos.core.model.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class MemoriesTest {
    private val zone = ZoneId.of("America/Los_Angeles")
    private fun photo(taken: String?) = MediaItem(taken ?: "undated", "f", "a.jpg", "image/jpeg", 1, null, false, false, taken?.let(Instant::parse),
        Instant.parse("2018-12-26T20:00:00Z"), Instant.EPOCH, null, null)
    private fun on(today: String, vararg taken: String?) = Memories.of(taken.map(::photo), LocalDate.parse(today), zone)

    @Test
    fun thisDayGoesByTheTvsOwnClock() {
        // 02:00 UTC on the 27th is still the 26th here.
        val found = on("2026-12-26", "2026-12-26T20:00:00Z", "2019-12-27T02:00:00Z", "2018-12-26T20:00:00Z", "2017-12-28T20:00:00Z", null)!!
        assertEquals(listOf("2019-12-27T02:00:00Z", "2018-12-26T20:00:00Z"), found.photos.map { it.id })
        assertEquals(true, found.exact)
    }

    @Test
    fun theDaysAroundItFillInAcrossTheNewYear() {
        val found = on("2027-01-01", "2026-12-30T20:00:00Z", "2025-12-30T20:00:00Z", "2020-01-04T20:00:00Z", "2020-01-05T20:00:00Z")!!
        assertEquals(listOf("2025-12-30T20:00:00Z", "2020-01-04T20:00:00Z"), found.photos.map { it.id })
        assertEquals(false, found.exact)
    }

    @Test
    fun aLeapDayAndNothingAtAll() {
        assertEquals(true, on("2028-02-29", "2024-02-29T20:00:00Z")!!.exact)
        assertEquals(false, on("2027-03-01", "2024-02-29T20:00:00Z")?.exact)
        assertNull(on("2026-12-26", "2019-07-01T20:00:00Z", null))
    }
}
