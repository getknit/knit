package app.getknit.knit.mesh

import app.getknit.knit.mesh.IntroIds.BOB
import app.getknit.knit.mesh.IntroIds.CAROL
import app.getknit.knit.mesh.IntroIds.INIT_1
import app.getknit.knit.mesh.IntroIds.INIT_2
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The contact-card intro driver on plain JVM: every collaborator is a fake, so the tests pin the three
 * rules (send when sealable then re-send on the floor; answer an init-bearing peer once per floor; grace
 * after confirmation) and the bounds, without a transport, a ratchet or a database.
 */
class IntroSyncTest {
    @Test
    fun `an intro waits for the prekey, then goes out exactly once`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sync.want(BOB)
            assertEquals(emptyList<String>(), rig.sent)
            assertEquals(IntroState.AWAITING_PREKEY, rig.sync.state(BOB).first())

            rig.sealable += BOB
            rig.sync.onProfilePinned(BOB)
            assertEquals(listOf(BOB), rig.sent)
            assertEquals(IntroState.SENT, rig.sync.state(BOB).first())
            assertEquals(1L, rig.metrics.keys().introsSent)

            // A second pin (a re-flooded profile) inside the floor does not re-send.
            rig.sync.onProfilePinned(BOB)
            rig.sync.retry()
            assertEquals(listOf(BOB), rig.sent)
        }

    @Test
    fun `a pinned peer is introduced at import time`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sealable += BOB
            rig.sync.want(BOB)
            assertEquals(listOf(BOB), rig.sent)
        }

    @Test
    fun `an unconfirmed intro is re-sent only once the floor has elapsed`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sealable += BOB
            rig.sync.want(BOB)
            rig.now += IntroSync.RESEND_FLOOR_MS - 1
            rig.sync.retry()
            assertEquals(1, rig.sent.size)
            rig.now += 1
            rig.sync.retry()
            assertEquals(2, rig.sent.size)
        }

    @Test
    fun `a refused seal records no floor, so the next cue tries again`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sealable += BOB
            rig.refuseSend = true
            rig.sync.want(BOB)
            assertEquals(IntroState.AWAITING_PREKEY, rig.sync.state(BOB).first())
            rig.refuseSend = false
            rig.sync.onProfilePinned(BOB)
            assertEquals(listOf(BOB), rig.sent)
        }

    @Test
    fun `confirmation moves the peer into grace and the pair scope outlives it by the grace window`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sealable += BOB
            rig.sync.want(BOB)
            rig.confirmed += BOB
            rig.sync.onPeerFrameOpened(BOB, initEph = null)
            assertEquals(IntroState.CONNECTED, rig.sync.state(BOB).first())
            assertEquals(setOf(BOB), rig.sync.pairPeers())
            assertTrue(BOB !in rig.store.pending)

            rig.now += IntroSync.GRACE_MS - 1
            rig.sync.retry()
            assertEquals(setOf(BOB), rig.sync.pairPeers())
            rig.now += 1
            rig.sync.retry()
            assertEquals(emptySet<String>(), rig.sync.pairPeers())
            assertNull(rig.sync.state(BOB).first())
            // No re-send once confirmed, however long it has been.
            assertEquals(1, rig.sent.size)
        }

    @Test
    fun `an init-bearing frame is answered once per floor, and only when sealable`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            assertEquals(emptyList<String>(), rig.sent) // no prekey yet — nothing to answer with

            rig.sealable += CAROL
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1.copyOf())
            assertEquals(listOf(CAROL), rig.sent)
            assertEquals(1L, rig.metrics.keys().introsAnswered)

            rig.now += IntroSync.ANSWER_FLOOR_MS
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            assertEquals(listOf(CAROL, CAROL), rig.sent)

            // A frame without the init is a confirmed peer — never answered.
            rig.now += IntroSync.ANSWER_FLOOR_MS
            rig.sync.onPeerFrameOpened(CAROL, initEph = null)
            assertEquals(2, rig.sent.size)
        }

    @Test
    fun `an init that opens before its sender's profile pins is answered when the profile pins`() =
        runTest {
            // We imported Bob's card, so his intro opens and confirms our responder session — but the pull listed
            // it ahead of his cleartext profile, so his prekey is not pinned yet. The open settles our pending
            // intro, so nothing else would ever answer him: his side stayed unconfirmed until his 20 h re-send.
            val rig = IntroSyncRig()
            rig.sync.want(BOB)
            rig.confirmed += BOB
            rig.sync.onPeerFrameOpened(BOB, initEph = INIT_1)
            assertEquals(emptyList<String>(), rig.sent)
            assertTrue(BOB !in rig.store.pending)

            rig.sealable += BOB
            rig.sync.onProfilePinned(BOB)
            assertEquals(listOf(BOB), rig.sent)
            assertEquals(1L, rig.metrics.keys().introsAnswered)

            // Owed once: a re-flooded profile and a re-serve of the init stay floored.
            rig.sync.onProfilePinned(BOB)
            rig.sync.onPeerFrameOpened(BOB, initEph = INIT_1)
            assertEquals(1, rig.sent.size)
        }

    @Test
    fun `a profile that pins while the open checks sealability still answers the init, once`() =
        runTest {
            // The intro and the profile arrive on separate coroutines: the open reads "not sealable", and the pin
            // runs to completion before the open acts on that read. The pin must find the debt, and only one of the
            // two may answer.
            val rig = IntroSyncRig()
            rig.sync.want(BOB)
            rig.confirmed += BOB
            var pinned = false
            rig.afterSealCheck = { peer ->
                if (!pinned) {
                    pinned = true
                    rig.sealable += peer
                    rig.sync.onProfilePinned(peer)
                }
            }
            rig.sync.onPeerFrameOpened(BOB, initEph = INIT_1)
            assertEquals(listOf(BOB), rig.sent)
            assertEquals(1L, rig.metrics.keys().introsAnswered)
        }

    @Test
    fun `an open that loses the debt to a concurrent pin leaves the answer to the pin`() =
        runTest {
            // The same race with a fresh read: both sides could answer, and the claim lets only one.
            val rig = IntroSyncRig()
            rig.sync.want(BOB)
            rig.confirmed += BOB
            rig.sealable += BOB
            var pinned = false
            rig.afterSealCheck = { peer ->
                if (!pinned) {
                    pinned = true
                    rig.sync.onProfilePinned(peer)
                }
            }
            rig.sync.onPeerFrameOpened(BOB, initEph = INIT_1)
            assertEquals(listOf(BOB), rig.sent)
            assertEquals(1L, rig.metrics.keys().introsAnswered)
        }

    @Test
    fun `a new init is answered inside the floor, once`() =
        runTest {
            // Carol re-floods her first init, then resets: the reset is a new init, and only our answer
            // under it can confirm her side — however recently we answered the old one.
            val rig = IntroSyncRig()
            rig.sealable += CAROL
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_2)
            assertEquals(listOf(CAROL, CAROL), rig.sent)

            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_2)
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_2)
            assertEquals("the new init's own repeats stay floored", 2, rig.sent.size)
            assertEquals(2L, rig.metrics.keys().introsAnswered)
        }

    @Test
    fun `an init marked as a reset is answered once more inside the floor`() =
        runTest {
            // Carol's plain init reached us first (read as a race remnant, say, so our answer went out under the
            // old session); she then seals her reset under that same init (ADR 2026-09.qerd), and the marked frame
            // is the one we adopt. It earns its own answer, once.
            val rig = IntroSyncRig()
            rig.sealable += CAROL
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1, resetFlagged = true)
            assertEquals(listOf(CAROL, CAROL), rig.sent)

            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1, resetFlagged = true)
            rig.sync.onPeerFrameOpened(CAROL, initEph = INIT_1)
            assertEquals("a marked init's repeats, and the plain ones after it, stay floored", 2, rig.sent.size)
        }

    @Test
    fun `both sides importing each other converges with no extra sends`() =
        runTest {
            // Us: pending intro to Bob, Bob's prekey known → sent. Bob's own intro then arrives with its
            // init (both initiated); the engine resolved the race and our session is confirmed.
            val rig = IntroSyncRig()
            rig.sealable += BOB
            rig.sync.want(BOB)
            rig.confirmed += BOB
            rig.sync.onPeerFrameOpened(BOB, initEph = INIT_1)
            assertEquals(IntroState.CONNECTED, rig.sync.state(BOB).first())
            // The answer to Bob's init is the confirming frame for his side — one send, not a storm.
            assertEquals(listOf(BOB, BOB), rig.sent)
            rig.sync.retry()
            assertEquals(2, rig.sent.size)
        }

    @Test
    fun `an already-confirmed peer needs no intro`() =
        runTest {
            val rig = IntroSyncRig()
            rig.confirmed += BOB
            rig.sealable += BOB
            rig.sync.want(BOB)
            assertEquals(emptyList<String>(), rig.sent)
            assertNull(rig.sync.state(BOB).first())
            assertEquals(emptySet<String>(), rig.sync.pairPeers())
        }

    @Test
    fun `pending intros are capped, oldest first`() =
        runTest {
            val rig = IntroSyncRig(maxPending = 2)
            rig.sync.want("a-peer")
            rig.now += 1
            rig.sync.want("b-peer")
            rig.now += 1
            rig.sync.want("c-peer")
            assertEquals(setOf("b-peer", "c-peer"), rig.store.pending.keys)
            assertEquals(setOf("b-peer", "c-peer"), rig.sync.pairPeers())
        }

    @Test
    fun `wantIfRoom fills the free slots and never evicts what was asked for`() =
        runTest {
            val rig = IntroSyncRig(maxPending = 2)
            rig.sync.want("a-peer")
            rig.now += 1
            rig.sync.wantIfRoom("b-peer")
            rig.now += 1
            rig.sync.wantIfRoom("c-peer")
            assertEquals(setOf("a-peer", "b-peer"), rig.store.pending.keys)
            // A peer already pending is left alone; a confirmed one is never registered.
            rig.sync.wantIfRoom("a-peer")
            rig.confirmed += "d-peer"
            rig.sync.wantIfRoom("d-peer")
            assertEquals(setOf("a-peer", "b-peer"), rig.store.pending.keys)
            // Once a slot frees up, the next sweep fills it.
            rig.confirmed += "a-peer"
            rig.sync.retry()
            rig.sync.wantIfRoom("c-peer")
            assertTrue("c-peer" in rig.store.pending.keys)
        }

    @Test
    fun `the store is the source of truth across a restart`() =
        runTest {
            val first = IntroSyncRig()
            first.sync.want(BOB)
            val second = IntroSyncRig().also { it.store.pending = first.store.pending }
            second.sync.prime()
            assertEquals(IntroState.AWAITING_PREKEY, second.sync.state(BOB).first())
            second.sealable += BOB
            second.sync.retry()
            assertEquals(listOf(BOB), second.sent)
        }

    /**
     * The spool plane's cue (ADR 2026-09.dcah): the pair set it derives scopes from moved, or a pending
     * peer's bundle landed. Fired on exactly those, never on a settle or a send — a hook that fires on an
     * unchanged input is the poll it replaced under another name.
     */
    @Test
    fun `the pair set reports each move to the scope table and nothing else`() =
        runTest {
            val rig = IntroSyncRig(maxPending = 2)
            rig.sync.prime()
            assertEquals("a restart is not a change", 0, rig.pairsChanged)

            rig.sync.want(BOB)
            assertEquals("a registration names a new pair peer", 1, rig.pairsChanged)
            rig.sync.want(BOB)
            assertEquals("an idempotent repeat is not a change", 1, rig.pairsChanged)

            rig.sealable += BOB
            rig.sync.onProfilePinned(BOB)
            assertEquals("the pinned bundle is what lets the pair scope derive", 2, rig.pairsChanged)
            rig.sync.onProfilePinned(CAROL)
            assertEquals("a stranger's profile is not a pair input", 2, rig.pairsChanged)
            rig.sync.retry()
            assertEquals("a re-send sweep with nothing to settle moves no peer", 2, rig.pairsChanged)

            rig.confirmed += BOB
            rig.sync.onPeerFrameOpened(BOB, initEph = null)
            assertEquals(setOf(BOB), rig.sync.pairPeers())
            assertEquals("pending → grace keeps the same pair set", 2, rig.pairsChanged)

            rig.now += IntroSync.GRACE_MS
            rig.sync.retry()
            assertEquals(emptySet<String>(), rig.sync.pairPeers())
            assertEquals("a lapsed grace drops the pair peer", 3, rig.pairsChanged)

            rig.sync.want("a-peer")
            rig.now += 1
            rig.sync.want("b-peer")
            rig.now += 1
            rig.sync.want("c-peer")
            assertEquals(setOf("b-peer", "c-peer"), rig.sync.pairPeers())
            assertEquals("each registration is one change, the eviction rides the third", 6, rig.pairsChanged)
        }

    @Test
    fun `before prime the pair set is unknown, so nothing reports`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sync.want(BOB)
            assertEquals(0, rig.pairsChanged)
            rig.sync.prime()
            assertEquals("priming onto a populated store is still not a change", 0, rig.pairsChanged)
            rig.sync.want(CAROL)
            assertEquals(1, rig.pairsChanged)
        }

    @Test
    fun `cancel withdraws a pending intro, stops its re-sends and reports the pair set once`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sync.prime()
            rig.sealable += BOB
            rig.sync.want(BOB)
            val changesBefore = rig.pairsChanged

            rig.sync.cancel(BOB)
            assertEquals(emptyMap<String, Long>(), rig.store.pending)
            assertNull(rig.sync.state(BOB).first())
            assertEquals(changesBefore + 1, rig.pairsChanged)

            rig.now += IntroSync.RESEND_FLOOR_MS
            rig.sync.retry()
            rig.sync.onProfilePinned(BOB)
            assertEquals("no re-send once withdrawn", listOf(BOB), rig.sent)
        }

    @Test
    fun `cancel with nothing pending writes nothing and reports nothing`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sync.prime()
            val writes = rig.store.writes
            rig.sync.cancel(BOB)
            assertEquals(writes, rig.store.writes)
            assertEquals(0, rig.pairsChanged)
        }

    @Test
    fun `cancel leaves a confirmed peer's grace alone`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sync.prime()
            rig.sealable += BOB
            rig.sync.want(BOB)
            rig.confirmed += BOB
            rig.sync.retry()
            assertEquals(IntroState.CONNECTED, rig.sync.state(BOB).first())

            rig.sync.cancel(BOB)
            assertTrue(BOB in rig.store.grace)
            assertEquals(IntroState.CONNECTED, rig.sync.state(BOB).first())
        }

    @Test
    fun `a withdrawn peer can be wanted again and is introduced at once`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sealable += BOB
            rig.sync.want(BOB)
            rig.sync.cancel(BOB)
            rig.sync.want(BOB)
            assertEquals("the floor went with the cancel", listOf(BOB, BOB), rig.sent)
            assertEquals(IntroState.SENT, rig.sync.state(BOB).first())
        }

    @Test
    fun `a peer whose profile lacks the ratchet is never registered`() =
        runTest {
            val rig = IntroSyncRig()
            rig.ratchetless += BOB
            rig.sync.want(BOB)
            rig.sync.wantIfRoom(BOB)
            assertEquals(emptyMap<String, Long>(), rig.store.pending)
            assertEquals(0, rig.store.writes)
            assertNull("no Waiting to reach line", rig.sync.state(BOB).first())
            assertEquals(emptySet<String>(), rig.sync.pairPeers())
        }

    @Test
    fun `a pending intro is withdrawn when the peer's profile arrives without the ratchet`() =
        runTest {
            val rig = IntroSyncRig()
            rig.sync.want(BOB)
            assertEquals(IntroState.AWAITING_PREKEY, rig.sync.state(BOB).first())

            rig.ratchetless += BOB
            rig.sync.onProfilePinned(BOB)
            assertEquals(emptyMap<String, Long>(), rig.store.pending)
            assertEquals("settled without a grace window: nothing ever connected", emptyMap<String, Long>(), rig.store.grace)
            assertNull(rig.sync.state(BOB).first())
            assertEquals(emptyList<String>(), rig.sent)
        }

    @Test
    fun `an intro an older build registered to a ratchetless peer is withdrawn on the heal`() =
        runTest {
            val rig = IntroSyncRig()
            rig.store.pending = mapOf(BOB to rig.now, CAROL to rig.now)
            rig.sync.prime()
            rig.ratchetless += BOB
            rig.sync.retry()
            assertEquals(setOf(CAROL), rig.store.pending.keys)
            assertNull(rig.sync.state(BOB).first())
            assertEquals(IntroState.AWAITING_PREKEY, rig.sync.state(CAROL).first())
        }
}
