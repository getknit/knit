package app.getknit.knit.ui.chat

import app.getknit.knit.mesh.protocol.Album
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The thread's date headers (threadItems), the words they say (dayLabelKind) and the bubble's time line
 * (bubbleTimeKind). Every zone is explicit: unit tests run in the host's default zone, which only the screenshot
 * tasks pin.
 */
class ThreadItemsTest {
    private val utc = ZoneId.of("UTC")
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun at(
        text: String,
        zone: ZoneId,
    ): Long =
        LocalDateTime
            .parse(text)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

    private fun row(
        id: String,
        sentAt: Long,
        sender: String = "bob",
        album: Album? = null,
    ) = ChatRow(
        id = id,
        body = if (album == null) id else "",
        mine = false,
        senderName = "Bob",
        senderNodeId = sender,
        avatarHash = null,
        sentAt = sentAt,
        received = false,
        attachmentHash = album?.let { "h-$id" },
        attachmentMime = album?.let { "image/jpeg" },
        album = album,
    )

    /** The items as `m:<id>`, `a:<id>,<id>` and `d:<date>`, newest first, as the reversed list holds them. */
    private fun shape(items: List<ThreadItem>): List<String> =
        items.map {
            when (it) {
                is MessageItem -> "m:${it.row.id}"
                is AlbumItem -> "a:" + it.rows.joinToString(",") { r -> r.id }
                is DaySeparator -> "d:${it.day}"
            }
        }

    private fun place(
        index: Int,
        count: Int,
        id: Int = 7,
    ): Album = checkNotNull(Album.of(id, index, count))

    // --- Albums (ADR 2026-12.tpnz) ---

    /** One sender's pictures in one album fold into one grid, in album order whatever order they landed in. */
    @Test
    fun anAlbumsPicturesFoldIntoOneItemInAlbumOrder() {
        val t = at("2026-11-15T09:00", utc)
        val rows =
            listOf(
                row("before", t),
                row("p2", t + 1, album = place(2, 3)),
                row("p0", t + 2, album = place(0, 3)),
                row("p1", t + 3, album = place(1, 3)),
                row("after", t + 4),
            )
        val items = threadItems(rows, utc)
        assertEquals(listOf("m:after", "a:p0,p1,p2", "m:before", "d:2026-11-15"), shape(items))
        val album = items[1] as AlbumItem
        assertEquals("the caption row is the one furthest in", "p2", album.anchor.id)
        assertEquals(3, album.count)
        assertEquals("album_bob_7", album.key)
        assertEquals(true, album.holds("p1"))
    }

    /** The grid stands from the first picture to land, shaped by its count, so it does not reshape as the rest do. */
    @Test
    fun anAlbumWithOnePictureLandedIsAlreadyAGrid() {
        val items = threadItems(listOf(row("p1", 5L, album = place(1, 4))), utc)
        val album = items.first() as AlbumItem
        assertEquals(listOf("p1"), album.rows.map { it.id })
        assertEquals(4, album.count)
    }

    /** Another sender naming the same album id draws its own: the id is compared within one sender's rows only. */
    @Test
    fun anotherSendersRowUnderTheSameAlbumIdNeverJoinsTheGrid() {
        val rows =
            listOf(
                row("b0", 1L, album = place(0, 2)),
                row("e1", 2L, sender = "eve", album = place(1, 2)),
                row("b1", 3L, album = place(1, 2)),
            )
        // Eve's row splits Bob's run; Bob's newer run is his grid, his older one plain, and Eve's is her own grid.
        assertEquals(listOf("a:b1", "a:e1", "m:b0", "d:1970-01-01"), shape(threadItems(rows, utc)))
    }

    /**
     * Nothing a sender sent is swallowed by the grid while it still notifies (the security review): a second row at a place
     * already taken, and words on any row but the last place's, are drawn as bubbles of their own beside the grid.
     */
    @Test
    fun aRepeatedPlaceAndACaptionOffTheLastPlaceAreDrawnApart() {
        val rows =
            listOf(
                row("p0", 1L, album = place(0, 3)),
                row("p0-again", 2L, album = place(0, 3)),
                row("p1-said", 3L, album = place(1, 3)).copy(body = "hidden words?"),
                row("p2", 4L, album = place(2, 3)).copy(body = ""),
            )
        assertEquals(listOf("m:p1-said", "m:p0-again", "a:p0,p2", "d:1970-01-01"), shape(threadItems(rows, utc)))
    }

    /** Two albums side by side, and a key never emitted twice: a second run of one album is drawn as plain bubbles. */
    @Test
    fun twoAlbumsAreTwoGridsAndASplitAlbumNeverRepeatsItsKey() {
        val rows =
            listOf(
                row("x0", 1L, album = place(0, 2, id = 1)),
                row("x1", 2L, album = place(1, 2, id = 1)),
                row("y0", 3L, album = place(0, 2, id = 2)),
                row("y1", 4L, album = place(1, 2, id = 2)),
                row("note", 5L),
                row("y-late", 6L, album = place(1, 2, id = 2)),
            )
        val items = threadItems(rows, utc)
        assertEquals(listOf("a:y-late", "m:note", "m:y1", "m:y0", "a:x0,x1", "d:1970-01-01"), shape(items))
        assertEquals(items.size, items.map { it.key }.toSet().size)
    }

    @Test
    fun anEmptyThreadHasNoItems() {
        assertEquals(emptyList<ThreadItem>(), threadItems(emptyList(), utc))
    }

    @Test
    fun eachDaysHeaderFollowsItsOldestRowSoItIsDrawnAboveTheDaysFirstMessage() {
        val rows =
            listOf(
                row("a", at("2026-11-15T09:00", utc)),
                row("b", at("2026-11-15T18:30", utc)),
                row("c", at("2026-11-16T08:00", utc)),
                row("d", at("2026-11-17T07:15", utc)),
                row("e", at("2026-11-17T07:16", utc)),
            )

        assertEquals(
            listOf("m:e", "m:d", "d:2026-11-17", "m:c", "d:2026-11-16", "m:b", "m:a", "d:2026-11-15"),
            shape(threadItems(rows, utc)),
        )
    }

    /** 23:30 UTC is already the next day in Berlin: the reader's zone decides the day, not UTC's. */
    @Test
    fun daysAreTheReadersLocalDays() {
        val rows =
            listOf(
                row("late", at("2026-11-16T23:30", utc)),
                row("early", at("2026-11-17T00:30", utc)),
            )

        assertEquals(listOf("m:early", "d:2026-11-17", "m:late", "d:2026-11-16"), shape(threadItems(rows, utc)))
        assertEquals(listOf("m:early", "m:late", "d:2026-11-17"), shape(threadItems(rows, berlin)))
    }

    /** Berlin's clocks went back an hour at 03:00 on 2026-10-25, a 25-hour day: one header, not two. */
    @Test
    fun aDaylightSavingChangeIsStillOneDay() {
        val rows =
            listOf(
                row("before", at("2026-10-25T00:30", berlin)),
                row("after", at("2026-10-25T23:30", berlin)),
            )

        assertEquals(listOf("m:after", "m:before", "d:2026-10-25"), shape(threadItems(rows, berlin)))
    }

    /** Rows out of sentAt order split a day in two; a second header with the same key would crash the list. */
    @Test
    fun aDaySplitByOutOfOrderRowsGetsOneHeader() {
        val rows =
            listOf(
                row("a", at("2026-11-15T09:00", utc)),
                row("b", at("2026-11-16T09:00", utc)),
                row("c", at("2026-11-15T10:00", utc)),
            )

        val items = threadItems(rows, utc)

        assertEquals(items.size, items.map { it.key }.toSet().size)
        assertEquals(listOf("m:c", "d:2026-11-15", "m:b", "d:2026-11-16", "m:a"), shape(items))
    }

    /** A header's key is its day alone, so a page of older history from the same day keeps it in place. */
    @Test
    fun aHeadersKeyIsItsDayAndNeverAMessageId() {
        val early = row("early", at("2026-11-17T06:00", utc))
        val later = row("later", at("2026-11-17T09:00", utc))

        val before = threadItems(listOf(later), utc).filterIsInstance<DaySeparator>().single()
        val after = threadItems(listOf(early, later), utc).filterIsInstance<DaySeparator>().single()

        assertEquals(before.key, after.key)
        assertEquals("day_${LocalDate.parse("2026-11-17").toEpochDay()}", after.key)
    }

    @Test
    fun dayLabelsNameTheRecentDaysThenTheWeekdayThenTheDate() {
        val today = LocalDate.parse("2026-11-17")

        assertEquals(DayLabelKind.Today, dayLabelKind(today, today))
        assertEquals(DayLabelKind.Yesterday, dayLabelKind(today.minusDays(1), today))
        assertEquals(DayLabelKind.Weekday, dayLabelKind(today.minusDays(2), today))
        assertEquals(DayLabelKind.Weekday, dayLabelKind(today.minusDays(6), today))
        // A week ago is the same weekday as today: a bare "Tuesday" would read as this one.
        assertEquals(DayLabelKind.ThisYear, dayLabelKind(today.minusDays(7), today))
        assertEquals(DayLabelKind.ThisYear, dayLabelKind(LocalDate.parse("2026-01-01"), today))
        assertEquals(DayLabelKind.Older, dayLabelKind(LocalDate.parse("2025-12-31"), today))
    }

    /** Yesterday across New Year is still "Yesterday", and the week before it is last year's date. */
    @Test
    fun dayLabelsAcrossNewYear() {
        val today = LocalDate.parse("2027-01-01")

        assertEquals(DayLabelKind.Yesterday, dayLabelKind(LocalDate.parse("2026-12-31"), today))
        assertEquals(DayLabelKind.Weekday, dayLabelKind(LocalDate.parse("2026-12-27"), today))
        assertEquals(DayLabelKind.Older, dayLabelKind(LocalDate.parse("2026-12-20"), today))
    }

    /** A sender whose clock runs ahead dates a message tomorrow: that is a date, never "Today". */
    @Test
    fun aDayAfterTodayIsADate() {
        val today = LocalDate.parse("2026-11-17")

        assertEquals(DayLabelKind.ThisYear, dayLabelKind(today.plusDays(1), today))
    }

    @Test
    fun bubbleTimeIsJustNowThenMinutesThenTheClock() {
        val now = at("2026-11-17T12:00", utc)
        val minute = 60_000L

        assertEquals(BubbleTimeKind.JustNow, bubbleTimeKind(now, now))
        assertEquals(BubbleTimeKind.JustNow, bubbleTimeKind(now - minute + 1, now))
        assertEquals(BubbleTimeKind.MinutesAgo, bubbleTimeKind(now - minute, now))
        assertEquals(BubbleTimeKind.MinutesAgo, bubbleTimeKind(now - 60 * minute + 1, now))
        assertEquals(BubbleTimeKind.ClockTime, bubbleTimeKind(now - 60 * minute, now))
        assertEquals(BubbleTimeKind.ClockTime, bubbleTimeKind(now - 3 * 24 * 60 * minute, now))
    }

    /** A sender's clock running ahead must not read as a time in the future. */
    @Test
    fun aMessageFromTheFutureIsJustNow() {
        val now = at("2026-11-17T12:00", utc)

        assertEquals(BubbleTimeKind.JustNow, bubbleTimeKind(now + 10 * 60_000L, now))
    }
}
