package app.getknit.knit.mesh.inet

import java.io.Closeable

/**
 * The UDP a direct link rides (ADR 2026-10.a5yj), behind a seam so everything above it — the punch, the lane, the
 * stream — stays pure and runs against an in-process fake (`FakeLinkNet`) in unit tests and the lab. The Android side
 * (`net/AndroidLinkDatagrams`) binds every socket to a network the Internet gate hands out, never the process default
 * and never the Wi-Fi Aware link, as `UdpTurnProbe` does.
 */
interface LinkDatagrams {
    /**
     * One fresh UDP port, or null when there is no network for it. On the validated default network, as every link was
     * first made; [besideRadio], for a link to a peer a phone radio links (`docs/DIRECT_LINKS.md` L-4-4), on a Wi-Fi or
     * Ethernet network the phone is on first — the default or not, validated or not — and the validated default only with
     * none. A Wi-Fi with no validated route gives a [LinkPort.lanOnly] port.
     */
    suspend fun open(besideRadio: Boolean = false): LinkPort?

    /** The kind of the default network now, as [app.getknit.knit.mesh.protocol.LinkSignal]'s `nt` names it. */
    fun networkKind(): Int

    /**
     * Whether the network a port opened now with [besideRadio] would bind to is metered (L-2-7): the Wi-Fi a link beside
     * a radio takes, not the mobile data that may be the default beside it. Default: nothing is metered.
     */
    fun metered(besideRadio: Boolean): Boolean = false
}

/**
 * One bound UDP socket. [candidates] are this phone's own addresses on its network at [localPort] — its IPv6 global
 * addresses and its LAN IPv4 one — and never the reflexive address, which only a STUN answer on this same socket can
 * tell ([StunMapped]). [receive] waits up to its timeout, and [close] ends the wait.
 */
interface LinkPort : Closeable {
    val localPort: Int

    val candidates: List<LinkCandidate>

    /** Sends [data] to [address] (4 or 16 bytes) at [port]; false when the network refused it. Never throws. */
    fun send(
        address: ByteArray,
        port: Int,
        data: ByteArray,
    ): Boolean

    /** The next datagram, or null when none came within [timeoutMs] or the port is closed. */
    suspend fun receive(timeoutMs: Int): Datagram?

    /** [host]'s public IPv4 addresses, resolved through this port's network; empty when it names none. */
    fun resolveV4(host: String): List<ByteArray>

    /**
     * Whether the network this port is bound to is still the one a new port would be bound to: the validated default for
     * a port on it, and for a port on a Wi-Fi beside a radio (L-4-4), that Wi-Fi while the phone is still on it, whatever
     * the default does. A socket stays on the network it was bound to, and the phone has left that one once it reads
     * false: lost already, or torn down soon after (`DirectLinks.onRouteChanged` closes the link it carries).
     */
    fun onDefaultNetwork(): Boolean = true

    /**
     * Whether [address] (4 or 16 bytes) lies inside one of the prefixes of the network this port is bound to — a peer on
     * the same link, which a datagram reaches without leaving it (`PunchPolicy.preferred`). Default false.
     */
    fun onLink(address: ByteArray): Boolean = false

    /**
     * Whether this port is bound to a Wi-Fi with no validated route (`docs/DIRECT_LINKS.md` L-4-4): its [candidates] are its
     * own network's addresses alone, it never asks a STUN server, and it sends to and hears from only what it [reaches].
     */
    val lanOnly: Boolean get() = false

    /**
     * Whether [address] (4 or 16 bytes) may be sent to or heard from on this port: anything on a port with a route; on a
     * [lanOnly] one, only an address inside one of its network's own prefixes ([onLink]), IPv4 or IPv6 — one filter for a
     * listed target, an address a PROBE taught, and the source an up link follows.
     */
    fun reaches(address: ByteArray): Boolean = !lanOnly || onLink(address)

    /** The kind of the network this port is bound to, as `LinkSignal.nt` names it, or null to read the default's. */
    val networkKind: Int? get() = null

    /**
     * Whether the network this port is bound to is metered (L-2-7), read once when it was bound, or null to read it as
     * [LinkDatagrams.metered] does: what the signals this port's attempt sends say, never a second read of a network the
     * socket may not be on.
     */
    val metered: Boolean? get() = null

    /** Releases the socket and ends a pending [receive]. Never throws and never blocks, so any coroutine may call it. */
    override fun close()
}

/** One datagram in: its bytes and where it came from. */
class Datagram(
    val data: ByteArray,
    val address: ByteArray,
    val port: Int,
)

/** A STUN server's host and port, read off a URL `call/StunServers` already accepted. */
object StunUrl {
    private const val DEFAULT_PORT = 3478
    private val URL = Regex("""^stuns?:(\[[0-9A-Fa-f:.]{2,45}]|[A-Za-z0-9.-]{1,253})(?::(\d{1,5}))?$""")

    /** The host (brackets dropped from an IPv6 literal) and port of [url], or null when it is not a STUN URL. */
    fun parse(url: String): Pair<String, Int>? {
        val match = URL.matchEntire(url) ?: return null
        val host = match.groupValues[1].removePrefix("[").removeSuffix("]")
        val port = match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: DEFAULT_PORT
        return (host to port).takeIf { port in 1..MAX_PORT }
    }

    private const val MAX_PORT = 65_535
}
