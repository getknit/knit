package app.getknit.knit.call

import app.getknit.knit.data.message.CallRecord
import app.getknit.knit.mesh.protocol.FrameId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [GroupCallLog]: each group call's card written as its call is seen, the call on now offered, and its end on time. */
@OptIn(ExperimentalCoroutinesApi::class) // runCurrent, advanceTimeBy
class GroupCallLogTest {
    private val saved = mutableListOf<Triple<String, Long, CallRecord>>()

    @Test
    fun anOfferedCallGetsItsCardWhichEndsAfterTheGraceWithNothingElseMoving() =
        runTest {
            val calls = GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { testScheduler.currentTime })
            val log =
                GroupCallLog(
                    calls,
                    save = { row ->
                        saved += Triple(row.groupId, row.startedAt, row.record)
                        true
                    },
                    held = { it != "left" },
                    selfId = { "me" },
                    scope = backgroundScope,
                    clock = { testScheduler.currentTime },
                    newId = { "card" },
                )
            log.start()
            runCurrent()
            assertTrue(saved.isEmpty())
            val beacon = GroupBeacon(FrameId.new(), GroupBeacon.HERE, 5, ByteArray(GroupCallManager.KEY_BYTES) { 1 })
            calls.onBeacon("bob", "g1", beacon, stamp = testScheduler.currentTime)
            runCurrent()
            val (group, _, record) = saved.single()
            assertEquals("g1", group)
            assertEquals(listOf("bob"), record.participants)
            assertNull(record.endedAt)
            assertEquals(
                CallRecord.rowId("card"),
                log.live.value
                    .getValue("g1")
                    .rowId,
            )

            // No beacon past the offer window, then the grace: the offer goes, and the card ends with no other change.
            advanceTimeBy(GroupCallManager.OFFER_MS + 1)
            calls.tick()
            advanceTimeBy(GroupCallEpisodes.GRACE_MS + GroupCallLog.TICK_MS + 1)
            runCurrent()
            assertTrue(log.live.value.isEmpty())
            val ended = saved.last().third
            assertEquals("card", ended.id)
            assertTrue("ended: $ended", ended.endedAt != null)
        }

    @Test
    fun aFailedWriteCostsThatWriteAlone() =
        runTest {
            val calls = GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { testScheduler.currentTime })
            var fail = true
            GroupCallLog(
                calls,
                save = { row ->
                    if (fail) error("disk full")
                    saved += Triple(row.groupId, row.startedAt, row.record)
                    true
                },
                held = { true },
                selfId = { "me" },
                scope = backgroundScope,
                clock = { testScheduler.currentTime },
            ).start()
            runCurrent()
            calls.join("s1", "g1", listOf("bob"))
            runCurrent()
            assertTrue(saved.isEmpty())
            fail = false
            calls.leave()
            runCurrent()
            assertEquals(1, saved.size)
            assertEquals(0L, saved.single().third.joinedMs)
        }

    /**
     * The security review of 2026-12-01: a card whose row is gone (the person deleted it, or left or deleted the group)
     * is never written again, though its call goes on and ends; and a group this phone left gets no card at all.
     */
    @Test
    fun aCardWhoseRowIsGoneIsNeverWrittenAgainAndAGroupLeftGetsNone() =
        runTest {
            val calls = GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { testScheduler.currentTime })
            var gone = false
            // Every row asked of the store, taken or not: a card the store answered gone for is asked no more.
            val asked = mutableListOf<GroupCallEpisodes.Row>()
            val log =
                GroupCallLog(
                    calls,
                    save = { row ->
                        asked += row
                        if (!gone) saved += Triple(row.groupId, row.startedAt, row.record)
                        !gone
                    },
                    held = { it != "left" },
                    selfId = { "me" },
                    scope = backgroundScope,
                    clock = { testScheduler.currentTime },
                )
            log.start()
            runCurrent()
            calls.join("s1", "g1", listOf("bob"))
            runCurrent()
            assertEquals(1, saved.size)
            // Deleted while on: the leave's row is asked once and answered gone; the end is never asked.
            gone = true
            calls.leave()
            runCurrent()
            advanceTimeBy(GroupCallEpisodes.GRACE_MS + GroupCallLog.TICK_MS + 1)
            runCurrent()
            assertEquals(1, saved.size)
            assertEquals(2, asked.size)

            // A group this phone left: what its members beaconed still offers the call for a minute, but no card row is
            // ever asked of the store for it.
            val beacon = GroupBeacon(FrameId.new(), GroupBeacon.HERE, 5, ByteArray(GroupCallManager.KEY_BYTES) { 1 })
            calls.onBeacon("bob", "left", beacon, stamp = testScheduler.currentTime)
            runCurrent()
            assertTrue(asked.none { it.groupId == "left" })
            assertTrue(log.live.value.isEmpty())
        }
}
