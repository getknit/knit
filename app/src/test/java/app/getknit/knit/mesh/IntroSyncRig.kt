package app.getknit.knit.mesh

import app.getknit.knit.mesh.IntroIds.BOB
import app.getknit.knit.mesh.IntroIds.CAROL
import org.junit.Assert.assertTrue

/** [IntroStore] over three plain fields, checking on every write that a request is always a pending peer. */
internal class FakeIntroStore : IntroStore {
    var pending = mapOf<String, Long>()
    var grace = mapOf<String, Long>()
    var requests = setOf<String>()
    var writes = 0

    override suspend fun pending(): Map<String, Long> = pending

    override suspend fun grace(): Map<String, Long> = grace

    override suspend fun requests(): Set<String> = requests

    override suspend fun write(
        pending: Map<String, Long>,
        grace: Map<String, Long>,
        requests: Set<String>,
    ) {
        assertTrue("requests are always pending peers", pending.keys.containsAll(requests))
        this.pending = pending
        this.grace = grace
        this.requests = requests
        writes++
    }
}

/** An [IntroSync] over fakes, shared by [IntroSyncTest] and [IntroSyncAnswerGateTest]. */
internal class IntroSyncRig(
    maxPending: Int = IntroSync.MAX_PENDING,
    maxOwed: Int = IntroSync.MAX_OWED,
) {
    var now = 1_000_000L
    val store = FakeIntroStore()
    val sealable = mutableSetOf<String>()
    val confirmed = mutableSetOf<String>()

    // Peers whose pinned profile lacks CAP_RATCHET — an iPhone's.
    val ratchetless = mutableSetOf<String>()

    // Peers whose DM the user accepted (the answer gate), whom the user blocked, and whose session we hold as
    // responder with nothing sealed under its root (what a restart leaves behind).
    val accepted = mutableSetOf(BOB, CAROL)
    val blocked = mutableSetOf<String>()

    // Peers whose session we hold as responder with nothing sealed under its root, by that root's init.
    val unansweredResponder = mutableMapOf<String, ByteArray>()

    // The answer gate's two other clauses: peers our session row has sealed to, and members of an accepted group.
    val sealedBefore = mutableSetOf<String>()
    val acceptedGroupMembers = mutableSetOf<String>()
    val sent = mutableListOf<String>()
    val purposes = mutableListOf<Pair<String, IntroPurpose>>()
    var refuseSend = false

    // Runs inside a send, before it returns: a concurrent accept or open landing while a seal is in flight.
    var duringSend: suspend (String) -> Unit = {}
    var pairsChanged = 0

    // Runs after a sealability read and before its answer is used: a concurrent pin landing in that gap.
    var afterSealCheck: suspend (String) -> Unit = {}
    val metrics = MeshMetrics()
    val sync =
        IntroSync(
            store = store,
            canSeal = { peer -> (peer in sealable).also { afterSealCheck(peer) } },
            sendIntro = { peer, purpose ->
                if (refuseSend) {
                    false
                } else {
                    sent += peer
                    purposes += peer to purpose
                    // A seal under the session answers it: nothing is unanswered under that root any more.
                    if (purpose == IntroPurpose.ANSWER) unansweredResponder -= peer
                    duringSend(peer)
                    true
                }
            },
            sessionConfirmed = { it in confirmed },
            ratchetless = { it in ratchetless },
            mayAnswer = { peer ->
                IntroSync.answerGate(
                    blocked = peer in blocked,
                    sealedBefore = { peer in sealedBefore },
                    dmAccepted = { peer in accepted },
                    acceptedGroupMember = { peer in acceptedGroupMembers },
                )
            },
            unansweredResponder = { unansweredResponder[it] },
            blocked = { it in blocked },
            onPairsChanged = { pairsChanged++ },
            metrics = metrics,
            clock = { now },
            maxPending = maxPending,
            maxOwed = maxOwed,
        )
}

/** The peers and inits the intro tests share. */
internal object IntroIds {
    const val BOB = "bbbbbbbbbbbbbbbbbbbbbbbbbb"
    const val CAROL = "cccccccccccccccccccccccccc"
    val INIT_1 = ByteArray(32) { 1 }
    val INIT_2 = ByteArray(32) { 2 }
}
