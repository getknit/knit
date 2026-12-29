package app.getknit.knit.mesh

import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import kotlinx.coroutines.CancellationException

/**
 * What an adoption replays (the relay-reroot contract's rule 4, revisions 11, 13, 14, 18 and 19): a DM step's commit newly
 * anchored a peer's init, and the frames sealed under that init that failed while we did not hold its root — case F: the
 * re-root's own DM reaching us ahead of the re-root, inside our incidental floor — were custodied before they failed, so no
 * digest re-offers them and nobody re-seals them.
 *
 * The backlog is the peer's DM chat frames to us still in custody with no message row, whose header carries that init:
 * selected by sender and recipient in custody's index first, the bytes of that pair's rows alone
 * ([ForwardStore.liveDmChatFrames], revision 14), then by the ephemeral, never by a `sentAt` window, which would compare two
 * clocks; oldest first, so the chain walks forward. Each goes through the normal inbound path ([deliver]) and applies its
 * whole content, as a late live arrival would (revision 18); a frame that opened since stops at the exists-gate or drops as
 * a duplicate. A re-anchor of a root we had left (ADR 2026-10.j67x's replaced-era case) can apply a frame that already
 * opened once more: one extra 24 h re-seal pass and seed flush at most, accepted (revision 19). Custody is on disk for its
 * day, so this needs no state of its own and holds across a restart.
 *
 * One frame's failure is logged and the walk goes on, and the spool's re-pull ([repull], revision 15: copies custody never
 * held) runs whatever the walk did. Pure of Android: the store, the gates and the delivery are injected.
 */
internal class AnchorReplay(
    private val custody: ForwardStore,
    private val rowExists: suspend (frameId: String, senderId: String) -> Boolean,
    private val deliver: suspend (CarriedFrame) -> Unit,
    private val repull: (peerId: String) -> Unit,
    private val log: (String) -> Unit = {},
) {
    /** Replays [peer]'s backlog to [me] under the init [initEph], skipping the adopting frame [except], as of [now]. */
    suspend fun replay(
        peer: String,
        me: String,
        initEph: ByteArray,
        except: String,
        now: Long,
    ) {
        try {
            custody
                .liveDmChatFrames(senderId = peer, recipientId = me, now = now)
                .filter { it.envelope.id != except && ridesInit(it, initEph) }
                .forEach { replayOne(peer, it) }
        } finally {
            repull(peer)
        }
    }

    private suspend fun replayOne(
        peer: String,
        frame: CarriedFrame,
    ) {
        try {
            if (rowExists(frame.envelope.id, peer)) return
            log("replaying ${frame.envelope.id} from $peer: the init it rides was adopted")
            deliver(frame)
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception, // one frame never ends the walk
        ) {
            log("replaying ${frame.envelope.id} from $peer failed: ${e.message}")
        }
    }

    private fun ridesInit(
        frame: CarriedFrame,
        initEph: ByteArray,
    ): Boolean =
        WireCodec
            .decodePayload<ChatContent>(frame.envelope.payload)
            ?.enc
            ?.takeIf { EncEnvelope.isDmRatchetVersion(it.v) }
            ?.r
            ?.init
            ?.eph
            ?.contentEquals(initEph) == true
}
