package app.getknit.knit.blepair

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.contacts.ContactImporter
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.mesh.IntroState
import app.getknit.knit.mesh.MeshMetrics
import app.getknit.knit.mesh.RatchetPeerState
import app.getknit.knit.mesh.crypto.ContactCard
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

/**
 * A tick to someone who added us doesn't answer their add (ADR 2026-12.ajfq, #377), between two fresh identities over
 * real Bluetooth. The smaller id (the adder, A) imports the larger's contact link, which `ble-pair-test.sh` mints on the
 * peer and hands this side as [ARG_PEER_CARD], and posts in Nearby. B holds A's request and ticks the post.
 *
 * - B's tick goes as the cleartext receipt: `receiptsQuiet` moves, B's session with A stays a responder it has never
 *   sealed on, and B answers nothing.
 * - A sees B's tick on its post while its own session stays unconfirmed and its line still waits.
 * - Then B adds A back; both sessions confirm, and a DM goes each way with its ✓✓.
 *
 * The two meet through Nearby posts alone until B's Add, since a room post accepts nothing and its tick toward a quiet
 * author answers nothing: A posts a second time once it has read B's tick, and B adds only after that post arrives. So
 * B's answer never races A's reading of the tick. Run it alone on fresh identities, once each way:
 * `KNIT_PAIR_CLASSES=app.getknit.knit.blepair.BlePairQuietTickTest KNIT_PAIR_DIALER=a scripts/ble-pair-test.sh run`,
 * then with `KNIT_PAIR_DIALER=b`.
 */
@RunWith(AndroidJUnit4::class)
class BlePairQuietTickTest : BlePairTest() {
    private val importer: ContactImporter by lazy { GlobalContext.get().get() }
    private val metrics: MeshMetrics by lazy { GlobalContext.get().get() }

    @Test
    fun aTickForTheAddersNearbyPostGoesClearAndAnswersNothing() =
        runBlocking<Unit> {
            // A first-run test: a KNIT_PAIR_KEEP run's identities already accepted each other in an earlier run.
            assumeTrue(
                "needs two identities nothing has accepted (drop KNIT_PAIR_KEEP)",
                peer !in settings.acceptedConversations.first() && session() == null,
            )
            awaitLink()
            if (isSmaller) addPostAndReadTheTick() else tickTheAddersPostThenAdd()

            awaitSession("a confirmed session") { it.confirmed }
            val mine = sendDm("first DM from ${self.take(8)}")
            awaitPeerDm("first DM from ${peer.take(8)}")
            awaitTick(mine)
        }

    /** A: imports B's link, posts in Nearby, reads B's tick with its own session still unconfirmed, and says so. */
    private suspend fun addPostAndReadTheTick() {
        val card = checkNotNull(args(ARG_PEER_CARD)) { "no $ARG_PEER_CARD argument (ble-pair-test.sh mints it)" }
        val ready = importer.preview(ContactCard.parse(card)) as? ContactImporter.Preview.Ready
        checkNotNull(ready) { "the peer's card did not preview as ready" }
        assertEquals(peer, ready.nodeId)
        importer.import(ready)
        note("imported the peer's link")

        val post = body(ADDERS_POST)
        assertTrue("sendChat refused the post", mesh.sendChat(post, recipientId = null))
        awaitRow(Conversations.NEARBY, DM_TIMEOUT_MS, "B's tick on the adder's post") {
            it.senderId == self && it.body == post && it.received
        }
        // B adds only after A's next post, so nothing of B's that could confirm A is on its way yet.
        val state = session()
        assertFalse("B's tick confirmed A's session: ${state.describe()}", state?.confirmed == true)
        val line = mesh.introState(peer).first()
        assertTrue(
            "A's line still waits after B's tick, got $line",
            line == IntroState.SENT || line == IntroState.AWAITING_PREKEY,
        )
        note("read B's tick at ${System.currentTimeMillis()}; session ${state.describe()}")
        assertTrue("sendChat refused the second post", mesh.sendChat(body(TICK_READ), recipientId = null))

        within(ADD_TIMEOUT_MS, { "A's line never turned Connected; session ${session().describe()}" }) {
            mesh.introState(peer).first { it == IntroState.CONNECTED }
        }
        note("connected at ${System.currentTimeMillis()}")
    }

    /** B: holds A's request, ticks A's post in the clear without sealing anything to A, then adds A back. */
    private suspend fun tickTheAddersPostThenAdd() {
        within(REQUEST_TIMEOUT_MS, { "no request from A within $REQUEST_TIMEOUT_MS ms; session ${session().describe()}" }) {
            settings.contactRequests.standing.first { list -> list.any { it.nodeId == peer } }
        }
        within(DM_TIMEOUT_MS, { "B never held an answer" }) { while (metrics.keys().introAnswersHeld < 1) delay(POLL_MS) }

        awaitRow(Conversations.NEARBY, DM_TIMEOUT_MS, "the adder's post") { it.senderId == peer && it.body == body(ADDERS_POST) }
        // `am instrument` starts a fresh process, so this counter counts this run's quiet ticks alone.
        within(DM_TIMEOUT_MS, { "B's tick never went clear; receiptsQuiet ${metrics.receipts().receiptsQuiet}" }) {
            while (metrics.receipts().receiptsQuiet < 1) delay(POLL_MS)
        }
        assertStillQuiet("after ticking the adder's post")

        // A has read the tick: B's answer can no longer race A's reading of it.
        awaitRow(Conversations.NEARBY, DM_TIMEOUT_MS, "the adder's note that it read the tick") {
            it.senderId == peer && it.body == body(TICK_READ)
        }
        assertStillQuiet("after the adder's second post")

        note("adding A back at ${System.currentTimeMillis()}; receiptsQuiet ${metrics.receipts().receiptsQuiet}")
        settings.accept(peer)
        within(DM_TIMEOUT_MS, { "the request never cleared after Add" }) {
            settings.contactRequests.standing.first { list -> list.none { it.nodeId == peer } }
        }
    }

    /** B's session with A is a responder it has never sealed on, and B has answered nothing. */
    private suspend fun assertStillQuiet(`when`: String) {
        val held = checkNotNull(session()) { "B opened no session with A" }
        assertTrue("B sealed to A $`when`: ${held.describe()}", !held.weAreInitiator && held.sendEpoch == 0)
        assertEquals("B answered A $`when`", 0L, metrics.keys().introsAnswered)
    }

    private suspend fun awaitSession(
        what: String,
        match: (RatchetPeerState) -> Boolean,
    ) = within(ADD_TIMEOUT_MS, { "no $what with the peer; ${session().describe()}" }) {
        while (session()?.let(match) != true) delay(POLL_MS)
    }

    /** [block] within [timeoutMs], else an AssertionError saying [what] (read once it failed, so it shows the state then). */
    private suspend fun within(
        timeoutMs: Long,
        what: suspend () -> String,
        block: suspend () -> Unit,
    ) {
        val failure = runCatching { withTimeout(timeoutMs) { block() } }.exceptionOrNull() ?: return
        throw AssertionError(what(), failure)
    }

    private suspend fun session(): RatchetPeerState? = mesh.ratchetState().firstOrNull { it.peerId == peer }

    private fun RatchetPeerState?.describe(): String =
        this?.let { "confirmed=${it.confirmed} initiator=${it.weAreInitiator} sendEpoch=${it.sendEpoch} has=${it.hasSession}" }
            ?: "none"

    private fun args(key: String): String? =
        androidx.test.platform.app.InstrumentationRegistry
            .getArguments()
            .getString(key)

    private companion object {
        /** The peer's contact link (its `knit://c/…` form), minted on the peer by `ble-pair-test.sh`. */
        const val ARG_PEER_CARD = "knitBlePeerCard"
        const val ADDERS_POST = "the adder's Nearby post"
        const val TICK_READ = "the adder read the tick"
        const val REQUEST_TIMEOUT_MS = 180_000L
        const val ADD_TIMEOUT_MS = 180_000L
    }
}
