package app.getknit.knit.mesh

import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.protocol.frameIdOf
import app.getknit.knit.mesh.spool.ScopeSync
import org.junit.Assert.assertEquals
import org.junit.Test

/** The lanes a direct link's signal may come by (`LinkSignalLane`, docs/DIRECT_LINKS.md L-2-2, L-2-8). */
class LinkSignalLaneTest {
    // One way a `link` copy can arrive: its plane, who handed it in, off a link or not, that link sealed or not, its wrapper.
    private data class Shape(
        val kind: TransportKind,
        val from: String,
        val onLink: Boolean,
        val sealed: Boolean,
        val ttl: Int,
        val relay: Boolean,
    )

    private val env =
        RelayEnvelope(
            type = FrameType.LINK,
            id = frameIdOf("link"),
            senderId = "alice",
            sentAt = 0L,
            recipientId = "me",
            payload = ByteArray(0),
        )

    private fun wire(
        ttl: Int = 0,
        relay: Boolean = false,
    ) = WireEnvelope(ttl = ttl, relay = relay, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(env))

    private val spool = "${ScopeSync.SPOOL_SOURCE_PREFIX}wss://relay.example"

    @Test
    fun aSpoolsSigIsTheRelayLaneWhateverElseItSays() {
        for (kind in TransportKind.entries) {
            val lane = LinkSignalLane.of(wire(ttl = 5, relay = true), env, spool, kind, onLink = false, sealed = false)
            assertEquals(LinkSignalLane.Lane.RELAY, lane)
        }
    }

    /**
     * Only its author's own sealed link from a phone radio, point to point, is the radio lane: never LoRa or a direct link.
     * `Other` is the fakes' and the lab's radio, which stand in for a phone's; no plane on a phone reports it on a link.
     */
    @Test
    fun theRadioLaneIsTheAuthorsOwnSealedPhoneRadioLinkPointToPointAndNothingElse() {
        val shapes =
            TransportKind.entries.flatMap { kind ->
                listOf("alice", "carol").flatMap { from ->
                    listOf(true, false).flatMap { onLink ->
                        listOf(true, false).flatMap { sealed ->
                            listOf(0 to false, 1 to false, 0 to true).map { (ttl, relay) -> Shape(kind, from, onLink, sealed, ttl, relay) }
                        }
                    }
                }
            }
        val admitted =
            shapes.mapNotNull { s ->
                LinkSignalLane.of(wire(s.ttl, s.relay), env, s.from, s.kind, s.onLink, s.sealed)?.let { lane ->
                    assertEquals(LinkSignalLane.Lane.RADIO, lane)
                    "${s.kind}/${s.from}/${s.onLink}/${s.sealed}/${s.ttl}/${s.relay}"
                }
            }
        assertEquals(
            listOf("Bluetooth/alice/true/true/0/false", "WifiAware/alice/true/true/0/false", "Other/alice/true/true/0/false"),
            admitted,
        )
    }
}
