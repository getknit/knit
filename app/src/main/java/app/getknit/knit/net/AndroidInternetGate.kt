package app.getknit.knit.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.system.OsConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The [InternetGate] over Android's default network — the one `ConnectivityManager` user outside
 * `mesh/wifiaware/` (`rules/mesh.md`), and deliberately a narrow one: it asks the platform whether the
 * **default** network is a validated route to the Internet and hands that [Network] out for a fetch to bind
 * to. It never requests a network and never calls `bindProcessToNetwork`, which is process-global and would
 * drag the mesh's own sockets onto whatever the default happens to be.
 *
 * "Validated" is the platform's word: `NET_CAPABILITY_VALIDATED` is set only once Android has confirmed the
 * network reaches the Internet, so a captive portal (Internet claimed, not delivered) and a Wi-Fi Aware link
 * (no upstream at all; excluded again by transport, belt and braces) both read as offline. Data Saver is
 * checked explicitly rather than through the blocked-status callback, which reports a foreground app as
 * unblocked — a preview is a convenience, and the user's byte preference wins.
 *
 * [online] and [routeChanges] share one network callback, registered only while either is collected and
 * dropped when the last collector leaves, so a phone that never turns link previews or relays on never
 * registers one. [isOnline] is the per-fetch snapshot and needs no subscription at all.
 *
 * One wider door, for a direct link beside a radio alone (`docs/DIRECT_LINKS.md` L-4-4, GitLab #237): [lanNetwork] names a
 * Wi-Fi or Ethernet network the phone is on whether or not it reaches the Internet and whether or not it is the default,
 * and [leaseLan] hands it out to bind one socket to. Where mobile data is the default, that Wi-Fi is a background network
 * no app may bind, so the lease **requests** it — the gate's one request, held for that socket's life and released with it,
 * which keeps the Wi-Fi usable to this app and changes nothing about the default. [currentNetwork], [isOnline],
 * [routeKind] and [online] stay validated-only: no fetch, spool, model download or TURN probe ever gets that network.
 */
class AndroidInternetGate(
    context: Context,
    scope: CoroutineScope,
) : InternetGate {
    private val connectivity: ConnectivityManager? = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    /** The validated default network this instant, for a fetch to bind its sockets and lookups to, or null. */
    fun currentNetwork(): Network? {
        val cm = connectivity ?: return null
        val network = cm.activeNetwork ?: return null
        val capabilities = cm.getNetworkCapabilities(network) ?: return null
        return network.takeIf { reachesTheInternet(capabilities) }
    }

    override fun isOnline(): Boolean = currentNetwork() != null

    /**
     * Whether the phone has a default network at all this instant, validated or not: a LAN with no Internet, or a route
     * still validating, counts. What a call's callee asks before refusing a live offer it could gather for on nothing
     * (docs/VOICE_CALLS.md C-3.3-8). A Wi-Fi Aware or Wi-Fi Direct network is never the default.
     */
    fun hasAnyNetwork(): Boolean = connectivity?.activeNetwork != null

    /**
     * One address this phone holds on a network: its raw bytes (4 or 16), whether it is an IPv6 temporary one, and the
     * length of its network's prefix — which peers are on the same link.
     */
    class OwnAddress(
        val bytes: ByteArray,
        val temporary: Boolean,
        val prefixLength: Int = 0,
    )

    /**
     * This phone's own addresses on [network] (a direct link's host candidates, ADR 2026-10.a5yj), read off its link
     * properties: every address but a deprecated one, which the kernel is already phasing out. Empty when the network
     * is gone. Classifying them — which are global, which are a LAN's — is the caller's (`PunchPolicy.sane`).
     */
    fun ownAddresses(network: Network): List<OwnAddress> {
        val properties = connectivity?.getLinkProperties(network) ?: return emptyList()
        return properties.linkAddresses
            .filter { it.flags and OsConstants.IFA_F_DEPRECATED == 0 }
            .map {
                OwnAddress(it.address.address, temporary = it.flags and OsConstants.IFA_F_TEMPORARY != 0, prefixLength = it.prefixLength)
            }
    }

    override fun routeKind(): InternetGate.RouteKind {
        val cm = connectivity ?: return InternetGate.RouteKind.NONE
        val network = cm.activeNetwork ?: return InternetGate.RouteKind.NONE
        val capabilities = cm.getNetworkCapabilities(network) ?: return InternetGate.RouteKind.NONE
        if (!reachesTheInternet(capabilities)) return InternetGate.RouteKind.NONE
        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> InternetGate.RouteKind.WIFI
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> InternetGate.RouteKind.CELLULAR
            else -> InternetGate.RouteKind.OTHER
        }
    }

    override fun isDataRestricted(): Boolean {
        val cm = connectivity ?: return false
        return cm.isActiveNetworkMetered && cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    }

    /**
     * The validated default network as a stream, re-read from the snapshot on every callback rather than
     * trusting the callback's own arguments: VALIDATED usually lands in a later onCapabilitiesChanged than
     * the onAvailable that announced the network, and onLost may precede the next default's onAvailable.
     * One registered callback serves both [online] and [routeChanges]; it is registered while either has
     * a collector and dropped [STOP_TIMEOUT_MS] after the last one leaves.
     */
    private val network: SharedFlow<Network?> =
        callbackFlow {
            val cm = connectivity
            if (cm == null) {
                trySend(null)
                awaitClose { }
                return@callbackFlow
            }
            val callback =
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        trySend(currentNetwork())
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        networkCapabilities: NetworkCapabilities,
                    ) {
                        trySend(currentNetwork())
                    }

                    override fun onLost(network: Network) {
                        trySend(currentNetwork())
                    }

                    override fun onBlockedStatusChanged(
                        network: Network,
                        blocked: Boolean,
                    ) {
                        trySend(currentNetwork())
                    }
                }
            // The registration can throw (too many callbacks in the process, or a build missing the permission);
            // the snapshot below still answers, and the stream simply stays at that value.
            val registered = runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
            trySend(currentNetwork())
            awaitClose {
                if (registered) {
                    val _ = runCatching { cm.unregisterNetworkCallback(callback) }
                }
            }
        }.shareIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), replay = 1)

    override val online: StateFlow<Boolean> =
        network
            .map { it != null }
            .distinctUntilChanged()
            .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), isOnline())

    // `Network` equality is its netId, so the same Wi-Fi re-validating or changing signal collapses under
    // `distinctUntilChanged`; the replayed current network is dropped so subscribing is never an event.
    override val routeChanges: Flow<Unit> =
        network
            .distinctUntilChanged()
            .drop(1)
            .filterNotNull()
            .map { }

    /**
     * Metered unless the default network's capabilities have `NET_CAPABILITY_NOT_METERED` (see [InternetGate.isMetered]):
     * read off the platform's default (`activeNetwork`), validated or not, so a phone with no network reads metered.
     * `NET_CAPABILITY_TEMPORARILY_NOT_METERED` is deliberately not read.
     */
    override fun isMetered(): Boolean {
        val cm = connectivity ?: return true
        val network = cm.activeNetwork ?: return true
        val capabilities = cm.getNetworkCapabilities(network) ?: return true
        return !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /**
     * A socket's hold on a Wi-Fi or Ethernet network for a direct link beside a radio ([leaseLan], L-4-4): the [network] to
     * bind, whether it has a [validated] route to the Internet, and [release], which drops the request that kept it usable
     * while mobile data is the default — a no-op when it is the default itself. Released once, by the socket's close.
     */
    class LanLease internal constructor(
        val network: Network,
        val validated: Boolean,
        val wifi: Boolean,
        // Whether [network] is metered, read off the capabilities the lease was granted on: what the link's `m` says.
        val metered: Boolean,
        private val onRelease: () -> Unit,
    ) {
        private val released = AtomicBoolean(false)

        fun release() {
            if (released.compareAndSet(false, true)) onRelease()
        }
    }

    // The Wi-Fi and Ethernet networks the phone is on now, the default or not, kept by [lanWatch] while it is collected.
    private val lans = ConcurrentHashMap<Network, NetworkCapabilities>()

    // A leased network lost under its socket, said by the lease's own request: what [lanChanges] tells beside the watch.
    private val lanLost = MutableSharedFlow<Unit>(extraBufferCapacity = 8)

    /**
     * The Wi-Fi and Ethernet networks the phone is on, by a passive watch (a listen, never a request): every one the
     * platform says it is on, the default or a background one beside mobile data, validated or not, VPNs, Wi-Fi Aware and
     * captive portals aside ([isLan]). Registered while [lanChanges] is collected.
     */
    private val lanWatch: SharedFlow<Set<Network>> =
        callbackFlow {
            val cm = connectivity
            if (cm == null) {
                trySend(emptySet())
                awaitClose { }
                return@callbackFlow
            }
            val callback =
                object : ConnectivityManager.NetworkCallback() {
                    override fun onCapabilitiesChanged(
                        network: Network,
                        networkCapabilities: NetworkCapabilities,
                    ) {
                        if (isLan(networkCapabilities)) lans[network] = networkCapabilities else lans.remove(network)
                        trySend(lans.keys.toSet())
                    }

                    override fun onLost(network: Network) {
                        lans.remove(network)
                        trySend(lans.keys.toSet())
                    }
                }
            val registered = runCatching { cm.registerNetworkCallback(lanRequest(), callback) }.isSuccess
            trySend(lans.keys.toSet())
            awaitClose {
                if (registered) {
                    val _ = runCatching { cm.unregisterNetworkCallback(callback) }
                }
                lans.clear()
            }
        }.shareIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), replay = 1)

    /**
     * Each time the Wi-Fi and Ethernet networks the phone is on change, one leased under a socket lost included — never on
     * subscribing. Collected by the links while they are on (`di/DirectLinkWiring`), which is what keeps [lanWatch] up.
     */
    val lanChanges: Flow<Unit> =
        merge(
            lanWatch
                .distinctUntilChanged()
                .drop(1)
                .map { },
            lanLost,
        )

    /**
     * A Wi-Fi or Ethernet network the phone is on now, for a direct link beside a radio (L-4-4), and its capabilities: the
     * default network when it is one, validated or not, else one beside mobile data that [lanWatch] has seen. Null with
     * none. Never a VPN (whose capabilities carry the transports under it), Wi-Fi Aware or a captive portal — and none at
     * all while the person's VPN is the default: a link then rides the VPN as everything else does, never the Wi-Fi
     * under it (which a bypassable VPN would let a socket reach, outside the tunnel the person chose).
     */
    @Suppress("ReturnCount") // the VPN's refusal, the default, then a network beside it
    fun lanNetwork(): Pair<Network, NetworkCapabilities>? {
        val cm = connectivity ?: return null
        val active = cm.activeNetwork
        val activeCapabilities = active?.let(cm::getNetworkCapabilities)
        if (activeCapabilities != null && throughVpn(activeCapabilities)) return null
        if (active != null && activeCapabilities != null && isLan(activeCapabilities)) return active to activeCapabilities
        return lans.keys.firstNotNullOfOrNull { network -> cm.getNetworkCapabilities(network)?.takeIf(::isLan)?.let { network to it } }
    }

    /** Whether [lanNetwork]'s network is metered, or null with none: what a link beside a radio would pay on (L-2-7). */
    fun lanMetered(): Boolean? = lanNetwork()?.second?.let { !it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }

    /** Whether the phone is still on [network] as a Wi-Fi or Ethernet network a direct link beside a radio may ride. */
    fun stillOnLan(network: Network): Boolean = connectivity?.getNetworkCapabilities(network)?.let(::isLan) == true

    /**
     * A Wi-Fi or Ethernet network the phone is on, held for one socket to bind (L-4-4), or null with none ([lanNetwork]).
     * Every lease requests one (Wi-Fi or Ethernet, Internet not required, never a VPN) for the socket's life, which the
     * network the phone is already on satisfies within [LAN_WAIT_MS] or the lease is not made: a Wi-Fi beside mobile data
     * is a background network the platform lets no app bind, and a default one turns into such a network when mobile data
     * takes over, so the hold is what keeps the socket's network usable whichever it was. The request makes no network the
     * default and starts no connection. A caller cancelled while it waits leaves no request behind.
     */
    @Suppress("ReturnCount") // nothing to lease, or the request came to nothing
    suspend fun leaseLan(): LanLease? {
        val cm = connectivity ?: return null
        lanNetwork() ?: return null
        val available = CompletableDeferred<Network>()
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities,
                ) {
                    if (isLan(networkCapabilities)) available.complete(network)
                }

                override fun onLost(network: Network) {
                    lans.remove(network)
                    lanLost.tryEmit(Unit)
                }
            }
        // Refused (the per-app request limit, a build missing the permission): no lease, so no link on a Wi-Fi of its own.
        if (runCatching { cm.requestNetwork(lanRequest(), callback) }.isFailure) return null
        val release = { runCatching { cm.unregisterNetworkCallback(callback) }.let { } }
        var lease: LanLease? = null
        try {
            val held = withTimeoutOrNull(LAN_WAIT_MS) { available.await() } ?: return null
            val heldCapabilities = cm.getNetworkCapabilities(held)?.takeIf(::isLan) ?: return null
            val metered = !heldCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            lease = LanLease(held, validated(heldCapabilities), wifi(heldCapabilities), metered, release)
            return lease
        } finally {
            if (lease == null) release()
        }
    }

    // What a direct link beside a radio may ride: a phone's own Wi-Fi or Ethernet, never a VPN on top of one (its
    // capabilities carry the transports beneath it), a Wi-Fi Aware data path, a restricted network or a captive portal
    // nobody has passed (no link works behind one, and the portal's operator would only see the attempt).
    private fun isLan(capabilities: NetworkCapabilities): Boolean =
        (
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        ) &&
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI_AWARE) &&
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) &&
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)

    private fun validated(capabilities: NetworkCapabilities): Boolean = reachesTheInternet(capabilities)

    private fun throughVpn(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)

    private fun wifi(capabilities: NetworkCapabilities): Boolean = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)

    // Wi-Fi or Ethernet, Internet not required (a LAN with no uplink), never a VPN: the watch's and the lease's request.
    private fun lanRequest(): NetworkRequest =
        NetworkRequest
            .Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

    private fun reachesTheInternet(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) &&
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI_AWARE)

    private companion object {
        /** How long the callback outlives the last collector, so a screen rotation does not re-register it. */
        const val STOP_TIMEOUT_MS = 5_000L

        /** How long a lease waits for the platform to hand back the Wi-Fi it already holds ([leaseLan]). */
        const val LAN_WAIT_MS = 1_000L
    }
}
