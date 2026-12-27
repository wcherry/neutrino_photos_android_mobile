package com.neutrino.photos.core.media

import com.neutrino.photos.core.model.MediaItem
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneId

/** What was taken around today's date in earlier years, in the order it was given. */
class Memories private constructor(val photos: List<MediaItem>, /** On this very day, rather than within a few of it. */ val exact: Boolean) {
    companion object {
        private const val DAYS_AROUND = 3L

        /**
         * Photos taken on this day in past years or, when there are none, in the days around it; null
         * when there are none of those either. Worked out here rather than asked of
         * `/photos/memories`, which goes by UTC days, stops at ten a year and needs a connection.
         * As there, a photo without a capture date is left out: the date it arrived is no memory.
         */
        fun of(photos: List<MediaItem>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Memories? {
            val day = MonthDay.from(today)
            val around = (-DAYS_AROUND..DAYS_AROUND).mapTo(HashSet()) { MonthDay.from(today.plusDays(it)) }
            // Three years in four have no day of its own for a photo from 29 February.
            if (MonthDay.of(2, 28) in around) around += MonthDay.of(2, 29)
            // In the first days of January, last week is in "last year" too.
            val before = today.minusMonths(6)
            val near = ArrayList<MediaItem>()
            val on = ArrayList<MediaItem>()
            for (photo in photos) {
                val date = LocalDate.ofInstant(photo.captureDate ?: continue, zone)
                if (!date.isBefore(before)) continue
                val at = MonthDay.from(date)
                if (at in around) near += photo
                if (at == day) on += photo
            }
            return if (on.isNotEmpty()) Memories(on, true) else if (near.isNotEmpty()) Memories(near, false) else null
        }
    }
}
