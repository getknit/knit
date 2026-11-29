package app.getknit.knit.mesh

import app.getknit.knit.mesh.IntroIds.BOB
import app.getknit.knit.mesh.IntroIds.CAROL
import app.getknit.knit.mesh.IntroIds.INIT_1
import app.getknit.knit.mesh.IntroIds.INIT_2
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One-sided adds (ADR 2026-11.sc3w) in the intro driver: which copies carry the contact-request mark, the answer gate
 * that holds an init until the user accepts its sender, [IntroSync.onAccepted]'s three cases and their races with the
 * open path, and the block list. Plain JVM over [IntroSyncRig].
 */
class IntroSyncAnswerGateTest {
    @Test
    fun `a user add marks its first copy and every re-send`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sealable += BOB
            rig.sync.want(BOB, IntroPurpose.REQUEST)
            rig.now += IntroSync.RESEND_FLOOR_MS
            rig.sync.retry()
            assertEquals(listOf(BOB to IntroPurpose.REQUEST, BOB to IntroPurpose.REQUEST), rig.purposes)
            assertEquals(setOf(BOB), rig.store.requests)
        }

    @Test
    fun `a request survives a restart and its re-send still asks`() =
        runTest {
            val first = IntroSyncRig()
            first.sync.want(BOB, IntroPurpose.REQUEST)
            val second =
                IntroSyncRig().also {
                    it.store.pending = first.store.pending
                    it.store.requests = first.store.requests
                }
            second.sync.prime()
            second.sealable += BOB
            second.sync.retry()
            assertEquals(listOf(BOB to IntroPurpose.REQUEST), second.purposes)
        }

    @Test
    fun `the commons sweep and a bootstrap want never mark`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sealable += setOf(BOB, CAROL)
            rig.sync.wantIfRoom(BOB)
            rig.sync.want(CAROL)
            assertEquals(listOf(BOB to IntroPurpose.BOOTSTRAP, CAROL to IntroPurpose.BOOTSTRAP), rig.purposes)
            assertEquals(emptySet<String>(), rig.store.requests)
        }

    @Test
    fun `an answer to an init is never marked`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sealable += CAROL
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            assertEquals(listOf(CAROL to IntroPurpose.ANSWER), rig.purposes)
        }

    @Test
    fun `a pending bootstrap the user then adds is upgraded and its marked copy goes at once`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sealable += BOB
            rig.sync.wantIfRoom(BOB)
            rig.now += 1
            rig.sync.want(BOB, IntroPurpose.REQUEST)
            assertEquals(listOf(BOB to IntroPurpose.BOOTSTRAP, BOB to IntroPurpose.REQUEST), rig.purposes)
            assertEquals(setOf(BOB), rig.store.requests)
            assertEquals("the registration keeps its age", 1_000_000L, rig.store.pending[BOB])

            // And never downgraded: the sweep finds it pending and leaves it, the next re-send still asks.
            rig.sync.wantIfRoom(BOB)
            rig.sync.want(BOB)
            rig.sync.want(BOB, IntroPurpose.REQUEST)
            assertEquals("a repeat request is idempotent", 2, rig.sent.size)
            rig.now += IntroSync.RESEND_FLOOR_MS
            rig.sync.retry()
            assertEquals(BOB to IntroPurpose.REQUEST, rig.purposes.last())
        }

    @Test
    fun `cancel, settle and eviction drop the request with the pending intro`() =
        runTest {
            val rig = IntroSyncRig(maxPending = 2)
            rig.sync.want(BOB, IntroPurpose.REQUEST)
            rig.sync.cancel(BOB)
            assertEquals(emptySet<String>(), rig.store.requests)

            rig.sync.want(BOB, IntroPurpose.REQUEST)
            rig.confirmed += BOB
            rig.sync.retry()
            assertEquals("settled into grace", emptySet<String>(), rig.store.requests)

            rig.now += 1
            rig.sync.want("a-peer", IntroPurpose.REQUEST)
            rig.now += 1
            rig.sync.want("b-peer")
            rig.now += 1
            rig.sync.want("c-peer")
            assertEquals(setOf("b-peer", "c-peer"), rig.store.pending.keys)
            assertEquals("the evicted request went with it", emptySet<String>(), rig.store.requests)
        }

    @Test
    fun `an init from a peer the user has not accepted is owed, not answered`() =
        runTest {
            val rig = IntroSyncRig()
            rig.accepted -= CAROL
            rig.sealable += CAROL
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1, resetFlagged = true)
            rig.sync.onProfilePinned(CAROL)
            assertEquals(emptyList<String>(), rig.sent)
            assertEquals(3L, rig.metrics.keys().introAnswersHeld)
            assertEquals(0L, rig.metrics.keys().introsAnswered)

            // Accepted: the answer goes, once, and the init's re-serves stay floored.
            rig.accepted += CAROL
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1, resetFlagged = true)
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1, resetFlagged = true)
            assertEquals(listOf(CAROL to IntroPurpose.ANSWER), rig.purposes)
        }

    @Test
    fun `accepting answers an owed init at once, and only once`() =
        runTest {
            val rig = IntroSyncRig()
            rig.accepted -= CAROL
            rig.sealable += CAROL
            rig.confirmed += CAROL // opening her init made us the responder of a confirmed session
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            assertEquals(emptyList<String>(), rig.sent)

            rig.accepted += CAROL
            rig.sync.onAccepted(CAROL, mayRegister = true)
            assertEquals(listOf(CAROL to IntroPurpose.ANSWER), rig.purposes)
            assertEquals(1L, rig.metrics.keys().introsAnswered)
            assertEquals("an answer needs no intro of our own", emptyMap<String, Long>(), rig.store.pending)

            // The claim is the stamp: a re-serve of the same init is floored, a second accept owes nothing.
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            rig.sync.onAccepted(CAROL, mayRegister = true)
            assertEquals(1, rig.sent.size)
        }

    @Test
    fun `an owed init that still cannot be sealed waits for the pin after the accept`() =
        runTest {
            val rig = IntroSyncRig()
            rig.accepted -= CAROL
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            rig.accepted += CAROL
            rig.sync.onAccepted(CAROL, mayRegister = true)
            assertEquals(emptyList<String>(), rig.sent)
            assertEquals("no intro registered over a debt", emptyMap<String, Long>(), rig.store.pending)

            rig.sealable += CAROL
            rig.sync.onProfilePinned(CAROL)
            assertEquals(listOf(CAROL to IntroPurpose.ANSWER), rig.purposes)
        }

    @Test
    fun `after a restart, accepting answers an unanswered responder session`() =
        runTest {
            // The debt was in memory and died with the process; the session row says the init is still unanswered.
            val rig = IntroSyncRig()
            rig.sealable += CAROL
            rig.confirmed += CAROL
            rig.unansweredResponder[CAROL] = INIT_1
            rig.sync.onAccepted(CAROL, mayRegister = true)
            assertEquals(listOf(CAROL to IntroPurpose.ANSWER), rig.purposes)
            assertEquals(1L, rig.metrics.keys().introsAnswered)

            // Answered: the next accept finds the root sealed under and the session confirmed, and sends nothing.
            rig.sync.onAccepted(CAROL, mayRegister = true)
            assertEquals(1, rig.sent.size)
        }

    @Test
    fun `accepting a peer with no session registers an unmarked intro, only when the accept may register`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sealable += setOf(BOB, CAROL)
            rig.sync.onAccepted(CAROL, mayRegister = false)
            assertEquals("a commons accept registers nothing", emptyList<String>(), rig.sent)
            assertEquals(emptyMap<String, Long>(), rig.store.pending)

            rig.sync.onAccepted(BOB, mayRegister = true)
            assertEquals(listOf(BOB to IntroPurpose.BOOTSTRAP), rig.purposes)
            assertEquals(setOf(BOB), rig.store.pending.keys)
            assertEquals(emptySet<String>(), rig.store.requests)
        }

    @Test
    fun `an accept racing an open that is already answering sends nothing more`() =
        runTest {
            // The open read the accept and is sealing its answer when the accept hook runs: one answer.
            val rig = IntroSyncRig()
            rig.sealable += CAROL
            rig.confirmed += CAROL
            rig.unansweredResponder[CAROL] = INIT_1
            var fired = false
            rig.duringSend = { peer ->
                if (!fired) {
                    fired = true
                    rig.unansweredResponder[peer] = INIT_1 // the seal has not committed yet
                    rig.sync.onAccepted(peer, mayRegister = true)
                }
            }
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            assertEquals(listOf(CAROL), rig.sent)
            assertEquals(1L, rig.metrics.keys().introsAnswered)
        }

    @Test
    fun `an open racing an accept that is already answering leaves its own init owed, not answered twice`() =
        runTest {
            // The accept is sealing its answer to Carol's first init when her reset (a new init) opens: the open may not
            // send beside it, and keeps its debt, so the next pin answers the reset rather than nobody.
            val rig = IntroSyncRig()
            rig.accepted -= CAROL
            rig.sealable += CAROL
            rig.confirmed += CAROL
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            rig.accepted += CAROL
            var fired = false
            rig.duringSend = { peer ->
                if (!fired) {
                    fired = true
                    rig.sync.onPeerFrameOpened(peer, initEph = INIT_2)
                }
            }
            rig.sync.onAccepted(CAROL, mayRegister = true)
            assertEquals(listOf(CAROL), rig.sent)
            assertEquals(1L, rig.metrics.keys().introsAnswered)

            rig.sync.onProfilePinned(CAROL)
            assertEquals("the reset's debt is paid by the next cue", listOf(CAROL, CAROL), rig.sent)
        }

    @Test
    fun `an accept that lands between the open's two reads is answered once`() =
        runTest {
            // The open has published its debt and read "sealable"; the accept lands and its hook runs before the open
            // reads the gate. The hook claims the debt and answers; the open then finds the debt gone.
            val rig = IntroSyncRig()
            rig.accepted -= CAROL
            rig.sealable += CAROL
            var fired = false
            rig.afterSealCheck = { peer ->
                if (!fired) {
                    fired = true
                    rig.accepted += peer
                    rig.sync.onAccepted(peer, mayRegister = true)
                }
            }
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            assertEquals(listOf(CAROL to IntroPurpose.ANSWER), rig.purposes)
            assertEquals(1L, rig.metrics.keys().introsAnswered)
        }

    @Test
    fun `a blocked peer is never registered, and a pending one is withdrawn`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sealable += setOf(BOB, CAROL)
            rig.blocked += BOB
            rig.sync.want(BOB, IntroPurpose.REQUEST)
            rig.sync.wantIfRoom(BOB)
            assertEquals(emptyMap<String, Long>(), rig.store.pending)
            assertEquals(emptyList<String>(), rig.sent)

            rig.sync.want(CAROL, IntroPurpose.REQUEST)
            rig.blocked += CAROL
            rig.sync.want(CAROL, IntroPurpose.REQUEST)
            assertEquals("a want after the block withdraws it", emptyMap<String, Long>(), rig.store.pending)
            assertEquals(emptySet<String>(), rig.store.requests)
        }

    @Test
    fun `the heal withdraws an intro to a peer blocked since it was added`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sealable += BOB
            rig.sync.want(BOB, IntroPurpose.REQUEST)
            rig.blocked += BOB
            rig.now += IntroSync.RESEND_FLOOR_MS
            rig.sync.retry()
            assertEquals(emptyMap<String, Long>(), rig.store.pending)
            assertEquals("no re-send with our sealed profile", 1, rig.sent.size)
        }

    @Test
    fun `a blocked sender's init is owed, not answered, and an accept hook does not answer it`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sealable += CAROL
            rig.blocked += CAROL
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            rig.sync.onAccepted(CAROL, mayRegister = true)
            assertEquals(emptyList<String>(), rig.sent)
            assertEquals(emptyMap<String, Long>(), rig.store.pending)
        }

    @Test
    fun `a race loser's init is answered at once, whatever the acceptance`() =
        runTest {
            // Both sides initiated; we lost, adopted the winner's root as responder and export it (we sealed our own
            // init). Held, the winner would sit unconfirmed with only the pair scope, which lapses after the grace.
            val rig = IntroSyncRig()
            rig.accepted -= CAROL
            rig.sealedBefore += CAROL
            rig.sealable += CAROL
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            assertEquals(listOf(CAROL to IntroPurpose.ANSWER), rig.purposes)
            assertEquals(0L, rig.metrics.keys().introAnswersHeld)
        }

    @Test
    fun `a co-member of an accepted group is answered, a blocked one is not`() =
        runTest {
            // A root-only distribution was this co-member's first contact: no seed adopted, so no ack would seal.
            val rig = IntroSyncRig()
            rig.accepted -= CAROL
            rig.acceptedGroupMembers += CAROL
            rig.sealable += CAROL
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            assertEquals(listOf(CAROL to IntroPurpose.ANSWER), rig.purposes)

            rig.blocked += CAROL
            rig.sealedBefore += CAROL
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_2)
            assertEquals("the block outranks every clause", 1, rig.sent.size)
        }

    @Test
    fun `the gate reads no further than it must`() =
        runTest {
            var reads = 0
            val counted: suspend () -> Boolean = {
                reads++
                false
            }
            assertFalse(IntroSync.answerGate(blocked = true, sealedBefore = counted, dmAccepted = counted, acceptedGroupMember = counted))
            assertEquals("a blocked peer reads nothing", 0, reads)
            assertTrue(IntroSync.answerGate(blocked = false, sealedBefore = { true }, dmAccepted = counted, acceptedGroupMember = counted))
            assertEquals("a sealed row decides alone", 0, reads)
            assertFalse(IntroSync.answerGate(blocked = false, sealedBefore = counted, dmAccepted = counted, acceptedGroupMember = counted))
            assertEquals(3, reads)
        }

    @Test
    fun `an unanswered responder with no prekey yet is owed under its init, and the pin answers it`() =
        runTest {
            val rig = IntroSyncRig()
            rig.confirmed += CAROL
            rig.unansweredResponder[CAROL] = INIT_1
            rig.sync.onAccepted(CAROL, mayRegister = true)
            assertEquals(emptyList<String>(), rig.sent)
            assertEquals("no intro of our own over a held session", emptyMap<String, Long>(), rig.store.pending)

            rig.sealable += CAROL
            rig.sync.onProfilePinned(CAROL)
            assertEquals(listOf(CAROL to IntroPurpose.ANSWER), rig.purposes)
            // Stamped with the session's init: its re-serve is floored.
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            assertEquals(1, rig.sent.size)
        }

    @Test
    fun `owed answers are capped, the oldest evicted, and an evicted one is recovered on accept`() =
        runTest {
            val rig = IntroSyncRig(maxOwed = 2)
            val strangers = listOf("s1-peer", "s2-peer", "s3-peer")
            for (peer in strangers) {
                rig.sealable += peer
                rig.confirmed += peer
                rig.sync.onPeerFrameOpened(peer, initEph = INIT_1)
                rig.now += 1
            }
            // s1's debt went with the cap: accepting s1 with no session row behind it answers nothing.
            rig.accepted += "s1-peer"
            rig.sync.onAccepted("s1-peer", mayRegister = true)
            assertEquals(emptyList<String>(), rig.sent)
            // Its session row still names the init, and case 2 answers it; the other two still hold their debts.
            rig.unansweredResponder["s1-peer"] = INIT_1
            rig.accepted += strangers
            rig.sync.onAccepted("s1-peer", mayRegister = true)
            rig.sync.onAccepted("s2-peer", mayRegister = true)
            rig.sync.onAccepted("s3-peer", mayRegister = true)
            assertEquals(strangers.map { it to IntroPurpose.ANSWER }, rig.purposes)
            assertEquals("each answered once", 3L, rig.metrics.keys().introsAnswered)
        }
}
