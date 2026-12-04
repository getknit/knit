package app.getknit.knit.blepair

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.contacts.ContactImporter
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
 * One side adds, the other is asked (ADR 2026-11.sc3w), between two fresh identities that have exchanged nothing but
 * the profiles their link floods. The smaller id (the adder, A) imports the larger's contact link, which
 * `ble-pair-test.sh` mints on the peer and hands this side as [ARG_PEER_CARD]; the larger (B) receives the marked intro.
 *
 * - B shows one request from A, with no message thread, and holds its answer: its intro driver counted a held answer
 *   and answered none, and its session with A is a responder it has never sealed on.
 * - A, right after the import, has no confirmed session with B and its profile line waits. That A goes on waiting
 *   until B adds it is B's to prove (the held answer above): A cannot see B's state, so each side logs when it saw the
 *   turn (B just before its Add, A when its session confirmed) for the run log to compare.
 * - B taps Add (the accept Message Requests writes); both sessions confirm and A's line turns Connected. Then a DM goes
 *   each way, with its ✓✓.
 *
 * It must run before any class that DMs: a DM accepts, and nothing may have accepted either side here. Neither side
 * sends anything to the other before B's Add (no DM: B's ✓✓ for A's DM is a seal on the session, and so an answer; a
 * room post's tick no longer seals toward an author B is quiet toward, ADR 2026-12.ajfq, but this class keeps to the
 * add alone), so the two meet on the waits below alone, each bounded by its own timeout.
 */
@RunWith(AndroidJUnit4::class)
class BlePairFirstContactTest : BlePairTest() {
    private val importer: ContactImporter by lazy { GlobalContext.get().get() }
    private val metrics: MeshMetrics by lazy { GlobalContext.get().get() }

    @Test
    fun aOneSidedAddReachesThePeerAsARequestAndConnectsOnceAdded() =
        runBlocking<Unit> {
            // A first-run test: a KNIT_PAIR_KEEP run's identities already accepted each other in an earlier run.
            assumeTrue(
                "needs two identities nothing has accepted (drop KNIT_PAIR_KEEP)",
                peer !in settings.acceptedConversations.first() && session() == null,
            )
            awaitLink()
            if (isSmaller) addTheirLinkAndWait() else seeTheRequestThenAdd()

            // Both sides: a confirmed session, then a DM each way with its ✓✓.
            awaitSession("a confirmed session") { it.confirmed }
            val mine = sendDm("first DM from ${self.take(8)}")
            awaitPeerDm("first DM from ${peer.take(8)}")
            awaitTick(mine)
        }

    /** A: imports B's link, waits without a confirmed session, then sees B's answer confirm it. */
    private suspend fun addTheirLinkAndWait() {
        val card = checkNotNull(args(ARG_PEER_CARD)) { "no $ARG_PEER_CARD argument (ble-pair-test.sh mints it)" }
        val ready = importer.preview(ContactCard.parse(card)) as? ContactImporter.Preview.Ready
        checkNotNull(ready) { "the peer's card did not preview as ready" }
        assertEquals(peer, ready.nodeId)
        importer.import(ready)
        note("imported the peer's link")
        // The waiting line: the intro is out (or waits for the peer's prekey), and nothing has answered it.
        val waiting = mesh.introState(peer).first()
        assertTrue(
            "right after the import A's line waits, got $waiting",
            waiting == IntroState.SENT || waiting == IntroState.AWAITING_PREKEY,
        )
        assertFalse("right after the import A has no confirmed session", session()?.confirmed == true)

        val started = System.currentTimeMillis()
        within(ADD_TIMEOUT_MS, { "A's line never turned Connected; session ${session().describe()}" }) {
            mesh.introState(peer).first { it == IntroState.CONNECTED }
        }
        // Wall clock, for the run log to set beside B's "adding A back at": A must not confirm before B added it.
        note("connected at ${System.currentTimeMillis()}, ${System.currentTimeMillis() - started} ms after the import")
    }

    /** B: sees one request with no thread and no answer sent, then adds A back. */
    private suspend fun seeTheRequestThenAdd() {
        val started = System.currentTimeMillis()
        within(REQUEST_TIMEOUT_MS, { "no request from A within $REQUEST_TIMEOUT_MS ms; session ${session().describe()}" }) {
            settings.contactRequests.standing.first { list -> list.any { it.nodeId == peer } }
        }
        note("the request showed ${System.currentTimeMillis() - started} ms after the link")
        // The held answer is counted in the same step that opened the intro; wait for the count, not the clock.
        within(DM_TIMEOUT_MS, { "B never held an answer" }) { while (metrics.keys().introAnswersHeld < 1) delay(POLL_MS) }

        val requests = settings.contactRequests.standing.first()
        assertEquals("one request, from A", listOf(peer), requests.map { it.nodeId })
        assertTrue("the request is a row of its own: no message thread", messages.observeNewestMessages(peer, WINDOW).first().isEmpty())
        assertEquals("B sent A no answer", 0L, metrics.keys().introsAnswered)
        val held = checkNotNull(session()) { "B opened no session with A" }
        assertTrue("B is a responder it never sealed on", !held.weAreInitiator && held.sendEpoch == 0)

        // Add: the accept Message Requests writes.
        note("adding A back at ${System.currentTimeMillis()}")
        settings.accept(peer)
        within(DM_TIMEOUT_MS, { "the request never cleared after Add" }) {
            settings.contactRequests.standing.first { list -> list.none { it.nodeId == peer } }
        }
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
        const val REQUEST_TIMEOUT_MS = 180_000L
        const val ADD_TIMEOUT_MS = 180_000L
    }
}
