package app.getknit.knit.ui.chat

import app.getknit.knit.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The time line under someone else's DM filed at its written time from a later copy ([LateArrivalStamp]): which rows
 * carry an arrival, how the arrival is dated, and which string each form fills with what. Every zone is explicit, and
 * the words are a fixed British English stand-in for the device's, so a day's edge and each word are the same wherever
 * the test runs. knit-ios's `LateArrivalStampTests` and `ChatLateArrivalTests` are the same cases.
 */
class LateArrivalStampTest {
    private val utc = ZoneId.of("UTC")

    /** The device's words stood in for: British formats in UTC, and each string as its name and arguments. */
    private val words =
        object : StampWords {
            private fun format(
                millis: Long,
                pattern: String,
            ) = DateTimeFormatter.ofPattern(pattern, Locale.UK).withZone(utc).format(Instant.ofEpochMilli(millis))

            override fun time(millis: Long) = format(millis, "HH:mm")

            override fun weekday(
                millis: Long,
                short: Boolean,
            ) = format(millis, if (short) "EEE" else "EEEE")

            override fun date(
                millis: Long,
                short: Boolean,
            ) = format(millis, if (short) "d MMM" else "d MMMM")

            override fun string(
                id: Int,
                vararg args: String,
            ) = "${NAMES.getValue(id)}(${args.joinToString()})"
        }

    private fun stamp(
        arrived: Long,
        now: Long,
        sent: Long = SENT,
        zone: ZoneId = utc,
    ) = LateArrivalStamp.of(sent, arrived, now, zone, words)

    @Test
    fun someoneElsesRefiledMessageCarriesItsArrivalFromAMinuteOn() {
        val resent = SENT + 5 * HOUR
        assertEquals(SENT + MINUTE, LateArrivalStamp.arrival(mine = false, SENT, resent, arrivedAt = SENT + MINUTE))
        assertEquals(SENT + 5 * HOUR, LateArrivalStamp.arrival(mine = false, SENT, resent, arrivedAt = SENT + 5 * HOUR))
        assertNull("within the minute", LateArrivalStamp.arrival(mine = false, SENT, resent, arrivedAt = SENT + MINUTE - 1))
        assertNull("before it was written", LateArrivalStamp.arrival(mine = false, SENT, resent, arrivedAt = SENT - HOUR))
    }

    /** A row filed off the copy it was written in keeps one stamp in both columns, however late that copy came. */
    @Test
    fun aRowWithNoLaterCopyCarriesNoArrival() {
        val late = SENT + 5 * HOUR
        assertNull("the frame's own stamp", LateArrivalStamp.arrival(mine = false, SENT, frameSentAt = SENT, arrivedAt = late))
        assertNull("a row from before the column", LateArrivalStamp.arrival(mine = false, SENT, frameSentAt = null, arrivedAt = late))
        assertNull("no arrival recorded", LateArrivalStamp.arrival(mine = false, SENT, frameSentAt = late, arrivedAt = null))
    }

    /** Our own re-send raises our row's frame stamp too; our time line never says when it arrived. */
    @Test
    fun ourOwnMessageNeverCarriesAnArrival() {
        assertNull(LateArrivalStamp.arrival(mine = true, SENT, frameSentAt = SENT + 5 * HOUR, arrivedAt = SENT + 5 * HOUR))
    }

    /** A re-send from a phone whose clock went back since the write carries a frame stamp before the written time. */
    @Test
    fun aLaterCopyStampedBeforeTheWrittenTimeStillCounts() {
        assertEquals(SENT + HOUR, LateArrivalStamp.arrival(mine = false, SENT, frameSentAt = SENT - HOUR, arrivedAt = SENT + HOUR))
    }

    /** A time at either end of the range never overflows: a send too late for a minute to follow it shows no arrival. */
    @Test
    fun sendsAtTheEndsOfTheRangeNeverOverflow() {
        assertNull(LateArrivalStamp.arrival(mine = false, Long.MAX_VALUE, frameSentAt = 0L, arrivedAt = Long.MAX_VALUE))
        assertNull(LateArrivalStamp.arrival(mine = false, Long.MAX_VALUE - MINUTE + 1, frameSentAt = 0L, arrivedAt = Long.MAX_VALUE))
        assertEquals(0L, LateArrivalStamp.arrival(mine = false, Long.MIN_VALUE, frameSentAt = 0L, arrivedAt = 0L))
    }

    @Test
    fun anArrivalTheDayItWasSentShowsItsTime() {
        val stamp = stamp(arrived = TUESDAY + 14 * HOUR + 40 * MINUTE, now = TUESDAY + 3 * DAY)
        assertEquals(LateArrivalForm.SameDay, stamp.form)
        assertEquals("late(10:02, 14:40)", stamp.written)
        assertEquals("late_a11y(10:02, 14:40)", stamp.spoken)
    }

    @Test
    fun anArrivalOnAnotherDayThisWeekShowsItsWeekday() {
        // Sent on Monday, arrived on Tuesday, seen on Thursday.
        val stamp = stamp(sent = SENT - DAY, arrived = TUESDAY + 14 * HOUR + 40 * MINUTE, now = TUESDAY + 2 * DAY)
        assertEquals(LateArrivalForm.ThisWeek, stamp.form)
        assertEquals("late_weekday(10:02, Tue, 14:40)", stamp.written)
        assertEquals("late_weekday_a11y(10:02, Tuesday, 14:40)", stamp.spoken)
    }

    @Test
    fun anOlderArrivalShowsItsDate() {
        // Sent on Tuesday 8 December, arrived on Wednesday 9 December, seen a week after that.
        val stamp = stamp(arrived = TUESDAY + DAY + 14 * HOUR + 40 * MINUTE, now = TUESDAY + 8 * DAY)
        assertEquals(LateArrivalForm.Older, stamp.form)
        assertEquals("late_date(10:02, 9 Dec, 14:40)", stamp.written)
        assertEquals("late_date_a11y(10:02, 9 December, 14:40)", stamp.spoken)
    }

    /** The send's day ends at midnight: a millisecond before it the arrival keeps that day, and at it takes its weekday. */
    @Test
    fun midnightEndsTheSendsDay() {
        val midnight = TUESDAY + DAY
        assertEquals(LateArrivalForm.SameDay, LateArrivalStamp.form(SENT, midnight - 1, midnight + HOUR, utc))
        assertEquals(LateArrivalForm.ThisWeek, LateArrivalStamp.form(SENT, midnight, midnight + HOUR, utc))
    }

    /** An arrival today, on another day than its send's, shows today's weekday. */
    @Test
    fun anArrivalTodayAfterTheSendsDayShowsItsWeekday() {
        val wednesday = TUESDAY + DAY
        val stamp = stamp(sent = wednesday - 10 * MINUTE, arrived = wednesday + 12 * HOUR + 10 * MINUTE, now = wednesday + 13 * HOUR)
        assertEquals(LateArrivalForm.ThisWeek, stamp.form)
        assertEquals("late_weekday(23:50, Wed, 12:10)", stamp.written)
    }

    /** The sixth day back still shows its weekday, to its last millisecond; the seventh, which names today's, its date. */
    @Test
    fun theSixthDayBackShowsItsWeekdayAndTheSeventhItsDate() {
        val wednesday = TUESDAY + DAY
        val arrived = wednesday + 14 * HOUR + 40 * MINUTE
        assertEquals(LateArrivalForm.ThisWeek, LateArrivalStamp.form(SENT, arrived, wednesday + 7 * DAY - 1, utc))
        assertEquals(LateArrivalForm.Older, LateArrivalStamp.form(SENT, arrived, wednesday + 7 * DAY, utc))
    }

    /** An arrival dated after today, which a clock set back leaves, shows its date, never a weekday read as past. */
    @Test
    fun anArrivalAfterTodayShowsItsDate() {
        val stamp = stamp(arrived = TUESDAY + DAY + 14 * HOUR + 40 * MINUTE, now = TUESDAY + 12 * HOUR)
        assertEquals(LateArrivalForm.Older, stamp.form)
        assertEquals("late_date(10:02, 9 Dec, 14:40)", stamp.written)
    }

    /**
     * The reader's zone decides the days: 23:30 UTC and 00:30 UTC are one day in New York and two in UTC, whether the
     * form is asked for alone or through the stamp.
     */
    @Test
    fun theReadersZoneDecidesTheDays() {
        val sent = TUESDAY + 23 * HOUR + 30 * MINUTE
        val arrived = TUESDAY + DAY + 30 * MINUTE
        val newYork = ZoneId.of("America/New_York")
        assertEquals(LateArrivalForm.ThisWeek, LateArrivalStamp.form(sent, arrived, arrived + HOUR, utc))
        assertEquals(LateArrivalForm.SameDay, LateArrivalStamp.form(sent, arrived, arrived + HOUR, newYork))
        assertEquals(LateArrivalForm.ThisWeek, stamp(sent = sent, arrived = arrived, now = arrived + HOUR, zone = utc).form)
        assertEquals(LateArrivalForm.SameDay, stamp(sent = sent, arrived = arrived, now = arrived + HOUR, zone = newYork).form)
    }

    private companion object {
        const val MINUTE = LateArrivalStamp.MINUTE_MS
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR

        /** Tuesday 8 December 2026, at midnight UTC. */
        const val TUESDAY = 1_796_688_000_000L

        /** 10:02 that Tuesday. */
        const val SENT = TUESDAY + 10 * HOUR + 2 * MINUTE

        val NAMES =
            mapOf(
                R.string.chat_time_arrived_late to "late",
                R.string.chat_time_arrived_late_weekday to "late_weekday",
                R.string.chat_time_arrived_late_date to "late_date",
                R.string.chat_time_arrived_late_a11y to "late_a11y",
                R.string.chat_time_arrived_late_weekday_a11y to "late_weekday_a11y",
                R.string.chat_time_arrived_late_date_a11y to "late_date_a11y",
            )
    }
}
