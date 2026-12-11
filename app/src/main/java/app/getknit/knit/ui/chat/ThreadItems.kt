package app.getknit.knit.ui.chat

import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.getknit.knit.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit

private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60 * MINUTE_MS

/**
 * One entry of the thread's `LazyColumn`: a loaded message, or the date header above the first message of a day.
 * [key] is the list key, so the two kinds must never collide: a message keeps its id, a header is `day_<epochDay>`.
 */
sealed interface ThreadItem {
    val key: String
}

data class MessageItem(
    val row: ChatRow,
) : ThreadItem {
    override val key: String get() = row.id
}

data class DaySeparator(
    val day: LocalDate,
) : ThreadItem {
    override val key: String get() = "day_${day.toEpochDay()}"
}

/**
 * The pictures one sender sent in one album (ADR 2026-12.tpnz), drawn as one grid: [rows] are the album's rows this window
 * holds, by their place in it. Keyed by the sender and the album's id, never a row's id, so the item keeps its key while
 * the album's other pictures land. [anchor] is the row the grid's bubble stands on — the caption, the reply, the
 * reactions, the menu and the time are its — the one furthest into the album, which is where its sender put the words.
 */
data class AlbumItem(
    val rows: List<ChatRow>,
) : ThreadItem {
    val anchor: ChatRow get() = rows.last()

    /** How many pictures the album holds, as its tag says: what the grid is shaped by, whether or not all have landed. */
    val count: Int get() = anchor.album?.count ?: rows.size

    override val key: String get() = albumKey(anchor)

    /** Whether [messageId] is one of this album's rows. */
    fun holds(messageId: String): Boolean = rows.any { it.id == messageId }
}

/** The list key of the album [row] was sent in: by its sender and the album's id. Only for a row with an album. */
private fun albumKey(row: ChatRow): String = "album_${row.senderNodeId}_${row.album?.id}"

/** Whether [row] goes into the same album as [other]: the same sender's, under the same album id. */
private fun sameAlbum(
    row: ChatRow,
    other: ChatRow,
): Boolean = row.album != null && other.album != null && row.senderNodeId == other.senderNodeId && row.album.id == other.album.id

/**
 * The thread's items, newest first — the order the reversed list draws bottom up — with a [DaySeparator] after each
 * day's oldest row, so it is drawn above that day's first message, and an album's pictures folded into one [AlbumItem].
 * [rows] are oldest first, as the ViewModel emits them, sorted by `sentAt`, which makes every local day one contiguous run.
 *
 * A day's header is keyed by the day alone, so a page of older history from the same day moves it up the thread
 * rather than replacing it. Each day is emitted at most once: rows out of `sentAt` order would split a day into two
 * runs, and two items with one key crash the list — a missing header is the better failure. The oldest loaded day
 * gets its header even while older history remains: it is true of every row shown beneath it.
 */
fun threadItems(
    rows: List<ChatRow>,
    zone: ZoneId,
): List<ThreadItem> {
    if (rows.isEmpty()) return emptyList()
    val runs = runsOf(rows)
    val out = ArrayList<ThreadItem>(rows.size + rows.size / 8 + 1)
    val emitted = HashSet<Long>()
    val albums = HashSet<String>()
    for (i in runs.indices.reversed()) {
        val run = runs[i]
        // An album's grid stands from its first picture to land, shaped by its count, so it does not reshape as the rest do.
        if (run.first().album != null && albums.add(albumKey(run.first()))) {
            val (tiles, apart) = splitAlbum(run)
            // A row the grid would not draw stays a bubble of its own, newer ones below the grid (the security review).
            for (row in apart.asReversed()) out += MessageItem(row)
            out += AlbumItem(tiles)
        } else {
            // A row sent alone, or a second run of an album already drawn (a row of someone else's between them): plain
            // bubbles, never a second item under one key.
            for (row in run.asReversed()) out += MessageItem(row)
        }
        val day = localDay(run.first().sentAt, zone)
        val olderDay = if (i > 0) localDay(runs[i - 1].last().sentAt, zone) else null
        if (day != olderDay && emitted.add(day.toEpochDay())) out += DaySeparator(day)
    }
    return out
}

/**
 * An album's run as the grid's tiles, by place, and the rows the grid would not show, oldest first: a second row at a place
 * already taken, and words on any row but the last place's (the grid draws its anchor's words alone). Only a forked sender
 * writes either; drawn apart, nothing a sender sent is hidden while it still notifies.
 */
private fun splitAlbum(run: List<ChatRow>): Pair<List<ChatRow>, List<ChatRow>> {
    val tiles =
        run
            .groupBy { it.album?.index }
            .values
            .map { it.first() }
            .sortedBy { it.album?.index }
    val anchor = tiles.last()
    val apart = run.filter { row -> row !in tiles || (row !== anchor && row.body.isNotBlank()) }
    return tiles.filter { it === anchor || it.body.isBlank() } to apart
}

/**
 * [rows], oldest first, cut into runs: each a single row, or the rows of one album next to each other in the thread
 * (ADR 2026-12.tpnz). An album's pictures go out one after another, so they sit together; a row between them splits it.
 */
private fun runsOf(rows: List<ChatRow>): List<List<ChatRow>> {
    val runs = ArrayList<MutableList<ChatRow>>(rows.size)
    for (row in rows) {
        val last = runs.lastOrNull()
        if (last != null && sameAlbum(row, last.last())) last += row else runs += mutableListOf(row)
    }
    return runs
}

private fun localDay(
    epochMillis: Long,
    zone: ZoneId,
): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()

/** How a day header names its day, relative to [today]. */
enum class DayLabelKind { Today, Yesterday, Weekday, ThisYear, Older }

/**
 * Today and yesterday by name, the weekday within the last week, then the date — without its year in the current
 * year. A day after [today] (a sender whose clock runs ahead) reads as a date, never as "Today".
 */
fun dayLabelKind(
    day: LocalDate,
    today: LocalDate,
): DayLabelKind =
    when (ChronoUnit.DAYS.between(day, today)) {
        0L -> DayLabelKind.Today
        1L -> DayLabelKind.Yesterday
        in 2L..6L -> DayLabelKind.Weekday
        else -> if (day.year == today.year) DayLabelKind.ThisYear else DayLabelKind.Older
    }

/** The words a [DaySeparator] shows for [day], in the reader's language and date format. */
@Composable
fun dayLabel(
    day: LocalDate,
    today: LocalDate,
    zone: ZoneId,
): String {
    val context = LocalContext.current
    // Noon rather than midnight: a zone whose clocks skip midnight on a DST change has no midnight that day.
    val millis =
        day
            .atTime(12, 0)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
    return when (dayLabelKind(day, today)) {
        DayLabelKind.Today -> {
            stringResource(R.string.chat_day_today)
        }

        DayLabelKind.Yesterday -> {
            stringResource(R.string.chat_day_yesterday)
        }

        DayLabelKind.Weekday -> {
            day.dayOfWeek.getDisplayName(TextStyle.FULL, LocalConfiguration.current.locales[0])
        }

        DayLabelKind.ThisYear -> {
            DateUtils.formatDateTime(
                context,
                millis,
                DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or
                    DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR,
            )
        }

        DayLabelKind.Older -> {
            DateUtils.formatDateTime(
                context,
                millis,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH,
            )
        }
    }
}

/** How a bubble states when it was sent. The day is the separator's to say, so past the hour it is the clock time. */
enum class BubbleTimeKind { JustNow, MinutesAgo, ClockTime }

/**
 * Under a minute — and any time in the future, a sender's clock running ahead — is "just now"; under an hour, how
 * many minutes ago; after that the clock time, beneath the separator that names its day.
 */
fun bubbleTimeKind(
    sentAt: Long,
    now: Long,
): BubbleTimeKind {
    val age = now - sentAt
    return when {
        age < MINUTE_MS -> BubbleTimeKind.JustNow
        age < HOUR_MS -> BubbleTimeKind.MinutesAgo
        else -> BubbleTimeKind.ClockTime
    }
}

/** The bubble's time line: see [bubbleTimeKind]. The clock time follows the device's 12/24-hour setting. */
@Composable
fun bubbleTime(
    sentAt: Long,
    now: Long,
): String =
    when (bubbleTimeKind(sentAt, now)) {
        BubbleTimeKind.JustNow -> {
            stringResource(R.string.chat_time_just_now)
        }

        BubbleTimeKind.MinutesAgo -> {
            DateUtils
                .getRelativeTimeSpanString(sentAt, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
                .toString()
        }

        BubbleTimeKind.ClockTime -> {
            DateUtils.formatDateTime(LocalContext.current, sentAt, DateUtils.FORMAT_SHOW_TIME)
        }
    }
