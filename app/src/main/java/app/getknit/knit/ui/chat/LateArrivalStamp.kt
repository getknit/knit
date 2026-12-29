package app.getknit.knit.ui.chat

import android.content.Context
import android.text.format.DateUtils
import androidx.annotation.StringRes
import app.getknit.knit.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Formatter
import java.util.Locale

/** How a [LateArrivalStamp] dates the arrival. */
enum class LateArrivalForm {
    /** On the day the message was written: the time alone. */
    SameDay,

    /** On another day, today or one of the six before it: the weekday and the time. */
    ThisWeek,

    /** Any other day, a day after today included: the day, the month and the time. */
    Older,
}

/**
 * The formats and string resources a [LateArrivalStamp] is worded in: the device's ([DeviceStampWords]), or a test's.
 * [short] picks the form the time line shows ("Tue", "9 Dec") over the one TalkBack reads ("Tuesday", "9 December").
 */
interface StampWords {
    /** The clock time of [millis]. */
    fun time(millis: Long): String

    /** The weekday of [millis]. */
    fun weekday(
        millis: Long,
        short: Boolean,
    ): String

    /** The day and month of [millis], without the year. */
    fun date(
        millis: Long,
        short: Boolean,
    ): String

    /** String resource [id], filled with [args] in order. */
    fun string(
        @StringRes id: Int,
        vararg args: String,
    ): String
}

/**
 * The time line under someone else's DM that was filed at the time it was written from a later copy (`MessageContent.ot`,
 * the session-set contract §6): when it was sent, then when it reached this phone. "10:02 · arrived 14:40" when it arrived
 * the day it was sent, with the weekday on another day within the past six, today included, and the day and month on any
 * other. TalkBack reads [spoken], which says both times in words. Pure: the device's formats come in through [StampWords],
 * so every form is tested on the JVM. knit-ios's `LateArrivalStamp` is the same rule.
 */
data class LateArrivalStamp(
    val form: LateArrivalForm,
    /** What the time line shows: "10:02 · arrived 14:40". */
    val written: String,
    /** What TalkBack reads for it: "Sent at 10:02, arrived at 14:40". */
    val spoken: String,
) {
    companion object {
        /** The least gap between when a message was written and when it arrived that the time line shows. */
        const val MINUTE_MS = 60_000L

        /** The days before today on which an arrival still shows its weekday: a seventh back would name today's again. */
        private const val WEEKDAY_DAYS = 6L

        /**
         * When a row's message arrived, for its time line: someone else's message ([mine] false) filed at its written
         * time from a later copy, which leaves the row's [frameSentAt] (the latest copy's stamp) apart from its [sentAt]
         * (`InboundPipeline.filedAt`), and that reached this phone ([arrivedAt], our own clock) a minute or more after
         * [sentAt]. Null for any other row: ours, one never re-sent or written before the column ([frameSentAt] null or
         * equal), one with no arrival, one that arrived within the minute.
         */
        fun arrival(
            mine: Boolean,
            sentAt: Long,
            frameSentAt: Long?,
            arrivedAt: Long?,
        ): Long? {
            if (mine) return null
            val arrived = arrivedAt ?: return null
            // A row filed off the copy it was written in keeps one stamp in both columns; a null one reads as sentAt.
            if ((frameSentAt ?: sentAt) == sentAt) return null
            // A send too late for a minute to follow it shows no arrival, rather than overflow into one.
            if (sentAt > Long.MAX_VALUE - MINUTE_MS) return null
            return arrived.takeIf { it >= sentAt + MINUTE_MS }
        }

        /**
         * How an arrival at [arrivedAt] of a message sent at [sentAt] is dated at [now], by [zone]'s days. An arrival on a
         * day after today's, which a clock set back leaves, takes its date rather than a weekday that reads as one past.
         */
        fun form(
            sentAt: Long,
            arrivedAt: Long,
            now: Long,
            zone: ZoneId,
        ): LateArrivalForm {
            val arrived = day(arrivedAt, zone)
            if (arrived == day(sentAt, zone)) return LateArrivalForm.SameDay
            val daysAgo = ChronoUnit.DAYS.between(arrived, day(now, zone))
            return if (daysAgo in 0..WEEKDAY_DAYS) LateArrivalForm.ThisWeek else LateArrivalForm.Older
        }

        /** The stamp of a message sent at [sentAt] that arrived at [arrivedAt], seen at [now] in [zone], in [words]. */
        fun of(
            sentAt: Long,
            arrivedAt: Long,
            now: Long,
            zone: ZoneId,
            words: StampWords,
        ): LateArrivalStamp {
            val form = form(sentAt, arrivedAt, now, zone)
            val sent = words.time(sentAt)
            val time = words.time(arrivedAt)
            return when (form) {
                LateArrivalForm.SameDay -> {
                    LateArrivalStamp(
                        form,
                        written = words.string(R.string.chat_time_arrived_late, sent, time),
                        spoken = words.string(R.string.chat_time_arrived_late_a11y, sent, time),
                    )
                }

                LateArrivalForm.ThisWeek -> {
                    val short = words.weekday(arrivedAt, short = true)
                    val long = words.weekday(arrivedAt, short = false)
                    LateArrivalStamp(
                        form,
                        written = words.string(R.string.chat_time_arrived_late_weekday, sent, short, time),
                        spoken = words.string(R.string.chat_time_arrived_late_weekday_a11y, sent, long, time),
                    )
                }

                LateArrivalForm.Older -> {
                    val short = words.date(arrivedAt, short = true)
                    val long = words.date(arrivedAt, short = false)
                    LateArrivalStamp(
                        form,
                        written = words.string(R.string.chat_time_arrived_late_date, sent, short, time),
                        spoken = words.string(R.string.chat_time_arrived_late_date_a11y, sent, long, time),
                    )
                }
            }
        }

        private fun day(
            millis: Long,
            zone: ZoneId,
        ): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    }
}

/**
 * The device's [StampWords]: the clock as the system is set (12 or 24 hours, as `bubbleTime`'s), [zone]'s days, and the
 * app's language and resources.
 */
class DeviceStampWords(
    private val context: Context,
    private val zone: ZoneId,
) : StampWords {
    override fun time(millis: Long): String = format(millis, DateUtils.FORMAT_SHOW_TIME)

    override fun weekday(
        millis: Long,
        short: Boolean,
    ): String = format(millis, DateUtils.FORMAT_SHOW_WEEKDAY or (if (short) DateUtils.FORMAT_ABBREV_WEEKDAY else 0))

    override fun date(
        millis: Long,
        short: Boolean,
    ): String =
        format(
            millis,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR or (if (short) DateUtils.FORMAT_ABBREV_MONTH else 0),
        )

    override fun string(
        @StringRes id: Int,
        vararg args: String,
    ): String = context.getString(id, *args)

    // A range of one instant, for the zone it takes: `formatDateTime` reads only the JVM's default one.
    private fun format(
        millis: Long,
        flags: Int,
    ): String =
        DateUtils
            .formatDateRange(context, Formatter(StringBuilder(), Locale.getDefault()), millis, millis, flags, zone.id)
            .toString()
}
