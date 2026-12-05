package app.getknit.knit.mesh.link

import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import java.util.Locale

/**
 * The per-frame dedup key the Bluetooth plane's carriers share — the side channel's heard set
 * ([app.getknit.knit.mesh.bluetooth.SideCarousel.frameKey]) and the per-link crossing memo ([LinkCrossings]).
 *
 * The signature's first bytes, not the envelope id: a re-seal keeps its id but carries a fresh signature, and
 * the id would suppress it. An unsigned frame (the blob request, the v3 point-to-point tick — ADR 059) has no
 * signature, so it keys on its id under its own namespace, which needs the decoded envelope. The same rule as
 * the LoRa plane's `dedupKey`.
 *
 * A post-quantum key answer — a `pqkeys` frame written point to point (`relay = false`) by `KeyExchange`, its author's
 * signed bytes verbatim — keys under a namespace of its own ([ANSWER]), apart from the flood of the same bytes. It answers
 * an explicit `keyreq`, so the far end lacks it: a flood that crossed the link may have been dropped unread there
 * (`InboundPipeline.reopenPqKeysFor`), or was a relay of the asker's own frame back to it, and a memo keyed on the flood
 * withheld the answer for the seen window (the pqkeys lab: Alice's answer never crossed after Bob's router relayed her own
 * flood back to her). One answer of a frame still crosses a link once per window: a link that stays up delivers what it
 * took, and a new link forgets. A profile keeps its flood's key: custody carries it, and a digest round writes its key
 * ahead (`relay = false`) beside its custody copy, two writes this key folds into one (`CustodyPaceLabTest`).
 */
object FrameKey {
    private const val SIG_KEY_BYTES = 8

    /** The namespace of a `pqkeys` answer's key: never a hex digit, so it never meets a flood's. */
    private const val ANSWER = "a:"

    /** The key for [wire], whose routing envelope [env] the caller has already decoded. */
    fun of(
        wire: WireEnvelope,
        env: RelayEnvelope,
    ): String =
        when {
            wire.sig.isEmpty() -> "u:${env.id}"
            isKeyAnswer(wire, env.type) -> ANSWER + ofSig(wire.sig)
            else -> ofSig(wire.sig)
        }

    /**
     * The key for a wire whose envelope was not decoded, or null when it is unsigned — its id would be needed,
     * and decoding for it is not worth what the key buys on a point-to-point frame. A signed point-to-point frame is
     * decoded for its type, the one place a `pqkeys` answer can be; a flood never is.
     */
    fun ofSigned(wire: WireEnvelope): String? =
        when {
            wire.sig.isEmpty() -> null
            !wire.relay -> WireCodec.decodeEnvelope(wire.signed)?.let { of(wire, it) } ?: ofSig(wire.sig)
            else -> ofSig(wire.sig)
        }

    private fun isKeyAnswer(
        wire: WireEnvelope,
        type: String,
    ): Boolean = !wire.relay && type == FrameType.PQKEYS

    private fun ofSig(sig: ByteArray): String {
        val n = minOf(SIG_KEY_BYTES, sig.size)
        return buildString(n * 2) { for (i in 0 until n) append("%02x".format(Locale.ROOT, sig[i])) }
    }
}
