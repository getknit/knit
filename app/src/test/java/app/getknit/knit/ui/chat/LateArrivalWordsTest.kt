package app.getknit.knit.ui.chat

import android.content.Context
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.ui.theme.KnitTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.util.TimeZone

/**
 * The late-arrival time line in the app's English resources and the device's formats ([DeviceStampWords]), and what the
 * bubble shows and TalkBack reads for it. British English, so the clock reads 24 hours and the day comes before the month;
 * the zone is always passed, never the JVM's.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB")
class LateArrivalWordsTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val utc = ZoneId.of("UTC")

    private fun stamp(
        arrived: Long,
        now: Long,
        sent: Long = SENT,
        zone: ZoneId = utc,
    ) = LateArrivalStamp.of(sent, arrived, now, zone, DeviceStampWords(context, zone))

    @Test
    fun theSameDaySaysTheTwoTimes() {
        val stamp = stamp(arrived = TUESDAY + 14 * HOUR + 40 * MINUTE, now = TUESDAY + 3 * DAY)
        assertEquals("10:02 · arrived 14:40", stamp.written)
        assertEquals("Sent at 10:02, arrived at 14:40", stamp.spoken)
    }

    @Test
    fun anotherDayThisWeekSaysTheWeekday() {
        val stamp = stamp(sent = SENT - DAY, arrived = TUESDAY + 14 * HOUR + 40 * MINUTE, now = TUESDAY + 2 * DAY)
        assertEquals("10:02 · arrived Tue 14:40", stamp.written)
        assertEquals("Sent at 10:02, arrived Tuesday at 14:40", stamp.spoken)
    }

    @Test
    fun anOlderDaySaysTheDate() {
        val stamp = stamp(arrived = TUESDAY + DAY + 14 * HOUR + 40 * MINUTE, now = TUESDAY + 8 * DAY)
        assertEquals("10:02 · arrived 9 Dec, 14:40", stamp.written)
        assertEquals("Sent at 10:02, arrived 9 December at 14:40", stamp.spoken)
    }

    /** Both times are read in the zone passed in, not the JVM's default. */
    @Test
    fun theTimesAreTheZonesClock() {
        val stamp = stamp(arrived = TUESDAY + 14 * HOUR + 40 * MINUTE, now = TUESDAY + 3 * DAY, zone = ZoneId.of("Asia/Kolkata"))
        assertEquals("15:32 · arrived 20:10", stamp.written)
    }

    /**
     * The bubble shows the stamp in place of its time, in the phone's zone, and TalkBack reads both times in words. The
     * phone's zone is pinned to Kolkata, half an hour off any whole-hour zone, so a bubble that dated in UTC or in any
     * other zone reads different times; it is put back whatever the test does.
     */
    @Test
    fun theBubbleShowsTheStampAndTalkBackReadsBothTimes() {
        val before = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        try {
            // Sent 10:02 UTC, arrived 15:02 UTC: 15:32 and 20:32 in Kolkata.
            render(row(arrivedAt = SENT + 5 * HOUR), now = SENT + 6 * HOUR)

            compose
                .onNodeWithContentDescription("Sent at 15:32, arrived at 20:32", useUnmergedTree = true)
                .assertTextEquals("15:32 · arrived 20:32")
        } finally {
            TimeZone.setDefault(before)
        }
    }

    /** A row with no arrival keeps the time line every other bubble has, and nothing reads in its place. */
    @Test
    fun aRowWithNoArrivalKeepsItsTime() {
        render(row(arrivedAt = null), now = SENT + 30_000L)

        compose.onNodeWithText("Just now", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("arrived", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    private fun row(arrivedAt: Long?) =
        ChatRow(
            id = "m",
            body = "Running late",
            mine = false,
            senderName = "Ada Lovelace",
            senderNodeId = "node-ada",
            avatarHash = null,
            sentAt = SENT,
            arrivedAt = arrivedAt,
            received = false,
        )

    private fun render(
        row: ChatRow,
        now: Long,
    ) {
        compose.setContent {
            KnitTheme {
                MessageBubble(
                    row = row,
                    now = now,
                    showSenderName = false,
                    onImageClick = {},
                    onOpenProfile = {},
                    onReact = { _, _ -> },
                    onDelete = {},
                    onBlock = {},
                    onCopy = {},
                )
            }
        }
    }

    private companion object {
        const val MINUTE = LateArrivalStamp.MINUTE_MS
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR

        /** Tuesday 8 December 2026, at midnight UTC. */
        const val TUESDAY = 1_796_688_000_000L

        /** 10:02 that Tuesday, UTC. */
        const val SENT = TUESDAY + 10 * HOUR + 2 * MINUTE
    }
}
