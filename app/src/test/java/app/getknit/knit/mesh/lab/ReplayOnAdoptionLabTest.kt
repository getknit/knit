package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Adopting a peer's init replays what it carried (the relay-reroot contract's rule 4, revisions 11, 13 and 18; case F). The
 * smaller id's reset goes out as a flagged init, and the DM it then seals carries the same init unflagged. When
 * the DM reaches the larger id first, while the larger is inside its 60-minute incidental floor (it lost the crossing that
 * opened the pair), the unflagged init cannot replace, and the DM fails under the root the larger holds. The flagged frame
 * is adopted next, but nothing serves the DM again: the larger custodied it before the open failed, so no digest offers
 * it, and nothing crossed, so no re-seal comes. On `main` it stayed in custody with no row for its day. Now the commit that
 * anchors the init replays the larger's own custody: that sender's rowless DMs to it carrying the init, oldest first.
 *
 * Radio throughout, no board (no compact copy may reach the larger ahead of the frames each case orders). The smaller's
 * frames to the larger are held from the reset on, and released in case F's order: everything but the flagged frame,
 * then the flagged frame. The open path's floors run on the wall clock: the reset floor is cut to [SHORT_FLOOR_MS]
 * ([LabLimits.resetFloorMs]) and a flagged frame that still meets it is held and re-opened ([LabNode.reopenFlooredResets]),
 * through the same replay; the incidental floor stays the hour, which outlasts every case.
 *
 * Only the classical case F3 is a pair outside the session set. Between post-quantum phones the v4 init adds its session with
 * the DM that carries it, and the DM opens on arrival ([aFirstDmAheadOfItsReRootOpensOnArrivalInTheSessionSet]): the
 * `CTL_PQ_ROOT` re-root the post-quantum cases (F1, F2, F4, F5, F6) waited on is deleted (the session-set contract §9,
 * revision 186), and with it those cases.
 */
@RunWith(RobolectricTestRunner::class)
class ReplayOnAdoptionLabTest {
    private lateinit var lab: MeshLab

    @get:Rule
    val chaos = LabChaos.rule()

    @Before
    fun setUp() {
        lab = MeshLab()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    /**
     * Case F's opening order where both sides run the session set (knit-pair contract `session-set` §1, §3, revisions 42
     * and 46): with post-quantum on, the smaller enters the set at its own seal (it pinned the larger's key) and starts a v4
     * session for the DM, with no re-root ahead of it (§9); the DM's v4 init enters the larger into the set with the frame
     * that carries it, and adds a live session there, whatever floor FSR §7 would have run. So the DM opens on its first
     * arrival: nothing fails under the root the larger held, and nothing is left for an adoption to replay.
     *
     * Oracle: the DM, carrying a v4 init, opens on arrival with no AEAD failure, the larger holds set rows for the smaller,
     * and once the rest goes the pair converges with one row and one ✓✓.
     */
    @Test
    fun aFirstDmAheadOfItsReRootOpensOnArrivalInTheSessionSet() =
        runBlocking {
            val (smaller, larger) = crossedPair(postQuantum = true)
            smaller.transport.hold(larger.transport)
            larger.transport.lossy(smaller.transport)
            smaller.reoffer()
            // lab-lint: allow clock-jump-over-48h — sixteen minutes and a second (the ask cooldown's cap, its grace, the slack)
            lab.clock.advance(PqAskPlanner.MAX_COOLDOWN_MS + PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
            assertTrue(
                "${smaller.name} never pinned ${larger.name}'s pqkeys",
                lab.tryAwait(1) {
                    smaller.transport.releaseWhere(larger.transport) { !it.isDmFrom(smaller) }
                    smaller.reoffer()
                    if (smaller.pqKeysOf(larger.nodeId) != null) 1 else 0
                },
            )
            assertTrue(smaller.sendDm(larger, FIRST_PQ))
            val dm = smaller.ownMessageId(smaller.dmWith(larger), FIRST_PQ)
            // The smaller entered the set at this seal (its peer's key is pinned, contract §1): it starts a v4 session and
            // the DM carries that init, with no re-root ahead of it (§9).
            val held = awaitHeld(smaller, larger) { it.idIs(dm) }
            assertEquals("the DM carries the smaller's v4 init", Init.PQ, held.initKind())

            val aeadFails = larger.drops(DropReason.RATCHET_AEAD_FAIL)
            assertNull("the larger runs FSR §7 until the DM's v4 init arrives", larger.sessionSetWith(smaller))
            smaller.transport.releaseWhere(larger.transport) { it.idIs(dm) }
            assertTrue(
                "the DM did not open on arrival: ${larger.rowLine(smaller)}\n${lab.report(listOf(smaller, larger))}",
                lab.tryAwait(1) { larger.count(smaller, FIRST_PQ) },
            )
            assertEquals("nothing failed under the root the larger held", aeadFails, larger.drops(DropReason.RATCHET_AEAD_FAIL))
            assertTrue("the larger runs the set toward the smaller", larger.sessionSetWith(smaller) != null)

            smaller.transport.release(larger.transport)
            lab.assertConverged(listOf(smaller, larger), atLeast = 3, conversation = dmThreadOf(smaller, larger))
            assertEquals("one row", 1, larger.count(smaller, FIRST_PQ))
            assertTrue("one ✓✓ on the smaller", smaller.missingAcks(smaller.dmWith(larger), listOf(smaller, larger)).isEmpty())
        }

    /**
     * F3, the classical variant: two classical builds, the same crossing, then the smaller's classical reset and a DM
     * sealed on it, the DM released first. The reset restarted its numbering, so the DM may meet a row the last era
     * consumed (a duplicate) rather than fail AEAD; either way it is refused by the floor alone, and the reset's adoption
     * replays it.
     *
     * Oracle: the DM opens as one row with one ✓✓, and the pair converges on the reset's root.
     */
    @Test
    fun aDmAheadOfItsClassicalResetInsideTheIncidentalFloorOpensWhenTheResetIsAdopted() =
        runBlocking {
            val (smaller, larger) = crossedPair(postQuantum = false)
            // Past qerd's minute after the race we won: our reset is no longer declined there.
            lab.clock.advance(MINUTE_MS + PQ_SLACK_MS)
            smaller.transport.hold(larger.transport)
            assertEquals("the smaller's reset went", null, smaller.resetSession(larger))
            assertTrue(smaller.sendDm(larger, AFTER_RESET))
            val dm = smaller.ownMessageId(smaller.dmWith(larger), AFTER_RESET)
            val reset = awaitHeld(smaller, larger) { it.isResetFrom(smaller, Init.CLASSICAL) }
            val held = awaitHeld(smaller, larger) { it.idIs(dm) }
            assertArrayEquals("the DM rides the reset's init", reset.header()?.init?.eph, held.header()?.init?.eph)

            val failed = larger.drops(DropReason.RATCHET_AEAD_FAIL) + larger.drops(DropReason.RATCHET_DUPLICATE)
            smaller.transport.releaseWhere(larger.transport) { !it.isFlaggedFrom(smaller) }
            lab.await(1) { (larger.drops(DropReason.RATCHET_AEAD_FAIL) + larger.drops(DropReason.RATCHET_DUPLICATE) - failed).toInt() }
            withContext(Dispatchers.Default) { larger.transport.awaitInboundDrained() }
            assertEquals("the DM failed inside the floor", 0, larger.count(smaller, AFTER_RESET))

            smaller.transport.release(larger.transport)
            awaitOpened(smaller, larger, AFTER_RESET)
            lab.assertConverged(listOf(smaller, larger), atLeast = 3, conversation = dmThreadOf(smaller, larger))
            assertEquals("one row", 1, larger.count(smaller, AFTER_RESET))
            assertEquals(
                "on the reset's root",
                reset
                    .header()
                    ?.init
                    ?.eph
                    ?.toList(),
                larger.ratchetRow(smaller)?.peerInitEphPub?.toList(),
            )
        }

    /**
     * Two nodes with no board, both writing first at once over held pipes, so their first inits cross: the larger id
     * loses the race and adopts the smaller's root, which starts its incidental floor (wall clock, an hour). With
     * [postQuantum] both builds have it on, but no `pqkeys` cross, so neither is ready and the root is classical.
     */
    private suspend fun crossedPair(postQuantum: Boolean): Pair<LabNode, LabNode> {
        val base = if (postQuantum) PQ_LIMITS else LabLimits()
        val limits = base.copy(resetFloorMs = SHORT_FLOOR_MS)
        val (smaller, larger) =
            bySize(
                lab.node("alice", limits, board = false),
                lab.node("bob", limits, board = false),
            )
        lab.link(smaller, larger) {
            smaller.transport.lossy(larger.transport) { it.isPqKeys() }
            larger.transport.lossy(smaller.transport) { it.isPqKeys() }
        }
        lab.awaitAcquainted(smaller, larger)
        lab.befriend(smaller, larger)
        smaller.transport.hold(larger.transport)
        larger.transport.hold(smaller.transport)
        assertTrue(smaller.sendDm(larger, OPENS_SMALLER))
        assertTrue(larger.sendDm(smaller, OPENS_LARGER))
        awaitHeld(smaller, larger) { it.isDmFrom(smaller) }
        awaitHeld(larger, smaller) { it.isDmFrom(larger) }
        smaller.transport.release(larger.transport)
        larger.transport.release(smaller.transport)
        lab.assertConverged(listOf(smaller, larger), atLeast = 2, conversation = dmThreadOf(smaller, larger))
        val row = checkNotNull(larger.ratchetRow(smaller))
        assertFalse("the larger lost the crossing: ${larger.rowLine(smaller)}", row.weAreInitiator)
        assertFalse("a classical first root", row.rootIsPq)
        return smaller to larger
    }

    /** Waits until [from] holds a frame for [to] that [pick] answers true for, and returns it. */
    private suspend fun awaitHeld(
        from: LabNode,
        to: LabNode,
        pick: (WireEnvelope) -> Boolean,
    ): WireEnvelope {
        lab.await(1) { if (from.transport.held(to.transport).any(pick)) 1 else 0 }
        return from.transport.held(to.transport).first(pick)
    }

    /**
     * Waits until [larger] holds [smaller]'s DM [text]; each pass re-opens a flagged frame the larger held at its reset floor,
     * which a slow step can still meet (the floor runs on the wall clock).
     */
    private suspend fun awaitOpened(
        smaller: LabNode,
        larger: LabNode,
        text: String,
        timeoutMs: Long = SHORT_FLOOR_MS + MeshLab.AWAIT_MS,
    ) {
        assertTrue(
            "${larger.name} never opened \"$text\": ${larger.rowLine(smaller)} / ${smaller.rowLine(larger)}\n" +
                lab.report(listOf(smaller, larger)),
            lab.tryAwait(1, timeoutMs = timeoutMs) {
                larger.reopenFlooredResets()
                larger.count(smaller, text)
            },
        )
    }

    private companion object {
        // The reset floor, cut short: it runs on the wall clock, and a flagged frame that meets it is held and re-opened.
        const val SHORT_FLOOR_MS = 1_000L
        const val MINUTE_MS = 60_000L
        const val OPENS_SMALLER = "the smaller writes first"
        const val OPENS_LARGER = "the larger writes first"
        const val FIRST_PQ = "the first DM on the post-quantum root"
        const val AFTER_RESET = "the first DM after the reset"
    }
}
