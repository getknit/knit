package app.getknit.knit.net

import android.net.Network
import android.os.Looper
import app.getknit.knit.linkpreview.PublicAddressPolicy
import app.getknit.knit.mesh.inet.Datagram
import app.getknit.knit.mesh.inet.LinkCandidate
import app.getknit.knit.mesh.inet.LinkDatagrams
import app.getknit.knit.mesh.inet.LinkPort
import app.getknit.knit.mesh.inet.PunchPolicy
import app.getknit.knit.mesh.protocol.LinkSignal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * [LinkDatagrams] over Android (ADR 2026-10.a5yj): each port is one UDP socket bound to a network the gate hands out —
 * never the process default, never the Wi-Fi Aware link — and its candidates are that network's own addresses at the
 * socket's port, kept only where `PunchPolicy.sane` would keep them on the other end. A link's port is on the validated
 * default network ([AndroidInternetGate.currentNetwork]); a link beside a radio's on a Wi-Fi or Ethernet network the phone
 * is on, the default or not, validated or not, held for the socket's life ([AndroidInternetGate.leaseLan],
 * `docs/DIRECT_LINKS.md` L-4-4), and on one with no validated route it lists and reaches its own network alone
 * ([LinkPort.lanOnly]). A name is resolved through the same network and only its public IPv4 addresses are returned
 * (`PublicAddressPolicy`), so a STUN query never leaves for a private or loopback host.
 */
class AndroidLinkDatagrams(
    private val gate: AndroidInternetGate,
) : LinkDatagrams {
    // A Wi-Fi the bind is refused on (a secure VPN's lockdown, a network gone in between) falls back to the default, as a
    // link with no Wi-Fi to lease does (L-4-4).
    override suspend fun open(besideRadio: Boolean): LinkPort? {
        if (besideRadio) {
            gate.leaseLan()?.let { lease ->
                bind(lease.network, lease)?.let { return it }
                lease.release()
            }
        }
        val network = gate.currentNetwork() ?: return null
        return bind(network, lease = null)
    }

    // One socket bound to [network], or null when the bind failed; [lease] is the hold it releases on close, if any.
    private fun bind(
        network: Network,
        lease: AndroidInternetGate.LanLease?,
    ): LinkPort? =
        try {
            val socket = DatagramSocket()
            try {
                network.bindSocket(socket)
            } catch (e: IOException) {
                socket.close()
                throw e
            }
            AndroidLinkPort(socket, network, gate, lease)
        } catch (_: IOException) {
            null
        }

    override fun metered(besideRadio: Boolean): Boolean = (if (besideRadio) gate.lanMetered() else null) ?: gate.isMetered()

    override fun networkKind(): Int =
        when (gate.routeKind()) {
            InternetGate.RouteKind.WIFI -> LinkSignal.NET_WIFI
            InternetGate.RouteKind.CELLULAR -> LinkSignal.NET_CELLULAR
            else -> LinkSignal.NET_OTHER
        }
}

private class AndroidLinkPort(
    private val socket: DatagramSocket,
    private val network: Network,
    private val gate: AndroidInternetGate,
    // The Wi-Fi a link beside a radio holds (L-4-4); null for a port on the validated default network.
    private val lease: AndroidInternetGate.LanLease?,
) : LinkPort {
    override val localPort: Int = socket.localPort

    // A Wi-Fi with no validated route: its own network's addresses alone, listed and reached (L-4-4).
    override val lanOnly: Boolean = lease?.validated == false

    override val networkKind: Int? = lease?.let { if (it.wifi) LinkSignal.NET_WIFI else LinkSignal.NET_OTHER }

    // Read off the capabilities the lease was granted on, so `m` names the network this socket is on (L-2-7).
    override val metered: Boolean? = lease?.metered

    // A close on the main thread (the mesh stopping) sends its BYE and closes the socket off it, in that order.
    private val offMain = OffMainIo({ Looper.getMainLooper().isCurrentThread }, OffMainIo.shared)

    private val own = gate.ownAddresses(network)

    // The network's prefixes: a peer's IPv6 address inside one is on this link (`PunchPolicy.preferred`), and on a port with
    // no route, an address of either family inside one is all it reaches ([reaches], L-4-4).
    private val prefixes = own.filter { it.prefixLength > 0 }

    private val listed: List<LinkCandidate> =
        own.map { address ->
            val kind =
                when (address.bytes.size) {
                    V6_BYTES if address.temporary -> LinkCandidate.Kind.V6_TEMPORARY
                    V6_BYTES -> LinkCandidate.Kind.V6
                    else -> LinkCandidate.Kind.HOST
                }
            LinkCandidate(address.bytes, localPort, kind)
        }

    override val candidates: List<LinkCandidate> =
        if (lanOnly) {
            // Only what the contact's port, on this same network, could use: a stable IPv6 address names the phone on this
            // network for as long as it holds it, so it is listed only where no temporary one stands in for it.
            val lan = listed.filter(PunchPolicy::lanSane)
            val temporary = lan.any { it.kind == LinkCandidate.Kind.V6_TEMPORARY }
            lan.filter { it.kind != LinkCandidate.Kind.V6 || !temporary }
        } else {
            listed.filter(PunchPolicy::sane)
        }

    override fun send(
        address: ByteArray,
        port: Int,
        data: ByteArray,
    ): Boolean =
        offMain.send {
            try {
                socket.send(DatagramPacket(data, data.size, InetAddress.getByAddress(address), port))
                true
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }

    // One reader at a time (the session's), blocking on the I/O pool up to the timeout; a close ends the wait at once.
    override suspend fun receive(timeoutMs: Int): Datagram? =
        withContext(Dispatchers.IO) {
            val buffer = ByteArray(BUFFER_BYTES)
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.soTimeout = timeoutMs.coerceAtLeast(1)
                socket.receive(packet)
                Datagram(buffer.copyOf(packet.length), packet.address.address, packet.port)
            } catch (_: SocketTimeoutException) {
                null
            } catch (_: IOException) {
                null
            }
        }

    override fun resolveV4(host: String): List<ByteArray> =
        try {
            network.getAllByName(host).filter { it is Inet4Address && PublicAddressPolicy.isPublic(it.address) }.map { it.address }
        } catch (_: IOException) {
            emptyList()
        }

    // A Wi-Fi beside a radio stays this port's while the phone is on it, whatever the default does (L-4-4).
    override fun onDefaultNetwork(): Boolean = if (lease != null) gate.stillOnLan(network) else gate.currentNetwork() == network

    override fun onLink(address: ByteArray): Boolean = prefixes.any { PunchPolicy.inPrefix(it.bytes, it.prefixLength, address) }

    // The socket first, then the Wi-Fi it held: released after the BYE has had its send.
    override fun close() =
        offMain.close {
            socket.close()
            lease?.release()
        }

    private companion object {
        const val V6_BYTES = 16

        /** Larger than any datagram a link sends, so nothing it receives is ever cut short. */
        const val BUFFER_BYTES = 2048
    }
}
