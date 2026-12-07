package app.getknit.knit.call

import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.runCatchingUnlessCancelled
import app.getknit.knit.transfer.DirectWifi
import app.getknit.knit.transfer.DirectWifiException
import app.getknit.knit.transfer.GroupCredentials
import app.getknit.knit.transfer.HostedGroup
import app.getknit.knit.transfer.JoinedGroup
import app.getknit.knit.transfer.TransferManager
import app.getknit.knit.transfer.inPrefix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** One raise or join of a lane, as the controller drives it ([GroupLane]; faked in `GroupLaneControllerTest`). */
interface GroupLaneHandle {
    val state: StateFlow<GroupLaneState>
    val invite: StateFlow<GroupLaneTicket?>
    val up: Boolean

    fun host(
        sid: String,
        kid: Int,
    )

    fun join(
        ticket: GroupLaneTicket,
        sid: String,
        hostId: String,
    )

    fun rotate(kid: Int)

    /** Host: drops the connection of every member no longer in [members] (it left the session, or was blocked). */
    fun prune(members: Set<String>)

    fun reconnect(ticket: GroupLaneTicket)

    fun send(wire: WireEnvelope)

    suspend fun stop()

    /** [state] with its counters read now: they move per frame, and [state] publishes only when the lane does. */
    fun snapshot(): GroupLaneState
}

/** The lane's timings; tests shorten them. */
data class GroupLaneTimings(
    val groupUpMs: Long = 15_000,
    val joinWindowMs: Long = 20_000,
    val joinAttemptMs: Long = 10_000,
    val joinRetryMs: Long = 2_000,
    val connectMs: Int = 3_000,
    val connectTries: Int = 5,
    val connectRetryMs: Long = 1_000,
    val handshakeMs: Long = 5_000,
    val pingMs: Long = 1_000,
    val silenceMs: Long = 3_000,
    val rosterMs: Long = 2_000,
    val hearsMs: Long = 2_000,
    val redials: Int = 5,
    val redialMs: Long = 500,
    val rotationGraceMs: Long = 5_000,
    // Two HERE periods and slack: a member off the lane that only listens still beacons every 20 s, and keeps its bridge.
    val uplinkEvidenceMs: Long = 45_000,
)

/**
 * What the lane needs from the call and the mesh: who may be on it, which frames may cross it, and where frames off it go.
 * Every check here is the call's and the mesh's own; the lane trusts nothing a peer says about itself.
 */
interface GroupLaneHooks {
    /** Whether [memberId] is a current, accepted, unblocked member in the joined session. */
    suspend fun admits(memberId: String): Boolean

    /** How many members the joined session holds (HERE roster), this phone included: no more connect than that. */
    fun sessionSize(): Int

    /** The session's members (HERE roster) this phone knows, itself included: the lane's members and the rest. */
    fun sessionMembers(): Set<String>

    /**
     * The host's check of a call frame from a member before it forwards or delivers it: a `gcall` or `gtalk` with a
     * canonical id, signed under its sender's pinned key, fresh, from a member in the session. Its sender, or null when
     * refused. No decrypt.
     */
    suspend fun check(wire: WireEnvelope): String?

    /** A call frame off the lane, to this phone's router (under the lane's own source, hop spent). */
    suspend fun deliver(
        wire: WireEnvelope,
        hostId: String,
    )

    /** This phone's own report for bridge choice: off-lane members it hears directly, and its fitness. */
    fun hears(offLane: Set<String>): GroupLaneFrame.Hears

    /** The lane's roster as the host last decided it: who is on it, and who bridges whom. */
    fun onRoster(roster: GroupLaneFrame.Roster)
}

/** A lane's state for the call and the debug bridge: never a secret, a passphrase or a port (ADR 2026-12.fc65). */
data class GroupLaneState(
    val role: Role = Role.NONE,
    val stage: String = "idle",
    val hostId: String? = null,
    val members: List<String> = emptyList(),
    val frequencyMhz: Int? = null,
    val rttMs: Long? = null,
    val forwarded: Long = 0,
    val refused: Long = 0,
    val turnedAway: Long = 0,
    val dupes: Long = 0,
    val metered: Long = 0,
    val outDropped: Long = 0,
    val redials: Long = 0,
    val error: String? = null,
) {
    enum class Role { NONE, HOST, MEMBER }
}

/**
 * What a member joins a lane by: the group's name and passphrase, the lane's port and secret, and the host's talk key
 * the invite rode. Never logged whole.
 */
class GroupLaneTicket(
    val credentials: GroupCredentials,
    val port: Int,
    val secret: ByteArray,
    val kid: Int,
) {
    /** A copy with a secret of its own. */
    fun copy(): GroupLaneTicket = GroupLaneTicket(credentials, port, secret.copyOf(), kid)

    override fun toString(): String = "GroupLaneTicket(kid=$kid)"
}

/**
 * One raise or one join of a group call's Wi-Fi Direct lane (ADR 2026-12.fc65): [host] raises a group and takes its
 * members' connections, [join] joins one and holds a connection to its host, and [stop] ends either and gives the radio
 * back once. A new instance per raise or join; [wifi] is the lease's view under an owner unique to it.
 *
 * Host: each connection is a [GroupLaneLink] (sealed, identity-admitted). A member's call frame is checked
 * ([GroupLaneHooks.check]) before anything else, then deduplicated by its id and bytes, then handed to every other
 * member and this phone. Each connection is metered, one per member, at most the session's size, and at most
 * [UNPROVEN] mid-handshake. Every [GroupLaneTimings.rosterMs] the host decides the roster and the bridges
 * ([GroupBridgePlan]) from what each connection reported and actually uplinked.
 *
 * Member: dials the host's address only, redials a connection lost while the group holds, reports its [GroupLaneFrame.Hears]
 * and takes the host's roster. Every frame off the lane goes to [GroupLaneHooks.deliver]; the router and the pipeline
 * check it again as any copy.
 */
@Suppress("TooManyFunctions")
class GroupLane(
    private val wifi: DirectWifi,
    private val selfId: String,
    private val security: GroupLaneSecurity,
    private val hooks: GroupLaneHooks,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timings: GroupLaneTimings = GroupLaneTimings(),
    private val rng: SecureRandom = SecureRandom(),
    private val log: (String) -> Unit = {},
    // The port a host's lane listens on; tests hand a free one.
    private val newPort: () -> Int = { TransferManager.PORT_MIN + rng.nextInt(TransferManager.PORT_MAX - TransferManager.PORT_MIN + 1) },
) : GroupLaneHandle {
    private val _state = MutableStateFlow(GroupLaneState())
    override val state: StateFlow<GroupLaneState> = _state

    private val _invite = MutableStateFlow<GroupLaneTicket?>(null)

    /** While hosting: what to hand the members. */
    override val invite: StateFlow<GroupLaneTicket?> = _invite

    private val released = AtomicBoolean(false)
    private val conns = ConcurrentHashMap<String, Conn>()
    private val servers = mutableListOf<ServerSocket>()
    private val unproven = Semaphore(UNPROVEN)
    private val seen = LinkedHashSet<String>()
    private var job: Job? = null

    private val forwarded = AtomicLong()
    private val refused = AtomicLong()
    private val turnedAway = AtomicLong()
    private val dupes = AtomicLong()
    private val metered = AtomicLong()
    private val outDropped = AtomicLong()
    private val redials = AtomicLong()

    @Volatile private var sid = ""

    // The talk key the lane's secret rides and the secret itself, swapped as one: a handshake never reads a mixed pair.
    private class Keyed(
        val kid: Int,
        val secret: ByteArray,
    )

    private val keyed = AtomicReference(Keyed(0, ByteArray(0)))

    // Remote addresses mid-handshake on the host: one at a time each, so one dialler cannot hold every slot.
    private val handshaking: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile private var hostId: String? = null

    @Volatile private var rtt: Long? = null

    /** Whether a frame sent now rides the lane: a member holds its connection, or the host has at least one member. */
    override val up: Boolean get() = conns.isNotEmpty()

    private inner class Conn(
        val socket: Socket,
        val link: GroupLaneLink,
        val kid: Int,
    ) {
        val peer: String get() = link.peerId

        @Volatile var heardAt = clock()

        @Volatile var hears: GroupLaneFrame.Hears? = null

        val out = Channel<GroupLaneFrame>(OUT_QUEUE)
        val bucket = Bucket()

        // Off-lane senders whose frames this connection uplinked, and when last.
        val uplinked = ConcurrentHashMap<String, Long>()

        fun close() {
            val _ = runCatching { socket.close() }
            out.close()
        }
    }

    // A connection's meter: [BURST] frames at once, [PER_SECOND] a second after; [STRIKES] refusals in a row end it.
    private inner class Bucket {
        private var tokens = BURST.toDouble()
        private var at = clock()
        private var strikes = 0

        @Synchronized
        fun take(): Boolean? {
            val now = clock()
            tokens = minOf(BURST.toDouble(), tokens + (now - at) * PER_SECOND / MS_PER_SECOND)
            at = now
            if (tokens >= 1) {
                tokens -= 1
                strikes = 0
                return true
            }
            strikes += 1
            return if (strikes >= STRIKES) null else false
        }
    }

    // ---- host ----

    /** Raises a group for session [sid] under the talk key [kid] and takes members until [stop]. */
    override fun host(
        sid: String,
        kid: Int,
    ) {
        this.sid = sid
        hostId = selfId
        keyed.set(Keyed(kid, ByteArray(SECRET_BYTES).also(rng::nextBytes)))
        val creds = GroupCredentials.random(rng)
        val port = newPort()
        publish { it.copy(role = GroupLaneState.Role.HOST, stage = "raising", hostId = selfId) }
        job =
            scope.launch {
                try {
                    val group = wifi.host(creds, timings.groupUpMs, null)
                    bind(group, port)
                    _invite.value = keyed.get().let { GroupLaneTicket(creds, port, it.secret.copyOf(), it.kid) }
                    publish { it.copy(stage = "hosting", frequencyMhz = group.frequencyMhz) }
                    coroutineScope {
                        synchronized(servers) { servers.toList() }.forEach { server -> launch { acceptLoop(server, group) } }
                        launch { hostTicks() }
                    }
                } catch (e: DirectWifiException) {
                    fail("host: ${e.refusal ?: e.message}")
                } catch (e: IOException) {
                    fail("host: ${e.javaClass.simpleName}")
                } finally {
                    withContext(NonCancellable) { shutDown() }
                }
            }
    }

    /**
     * The host's talk key moved to [kid]: a new secret for new admissions at once. Connections already proven stay: a
     * member reconnects under the new secret once it has the new invite ([reconnect]), and one that left the session is
     * dropped by [prune], not by the rotation.
     */
    override fun rotate(kid: Int) {
        if (_state.value.role != GroupLaneState.Role.HOST || kid == keyed.get().kid) return
        val old = keyed.getAndSet(Keyed(kid, ByteArray(SECRET_BYTES).also(rng::nextBytes)))
        val now = keyed.get()
        _invite.value?.let { _invite.value = GroupLaneTicket(it.credentials, it.port, now.secret.copyOf(), now.kid) }
        // A handshake that read the old pair just now finishes within its bound; then the old secret goes.
        scope.launch {
            delay(timings.handshakeMs)
            old.secret.fill(0)
        }
    }

    override fun prune(members: Set<String>) {
        if (_state.value.role != GroupLaneState.Role.HOST) return
        conns.values.filter { it.peer !in members }.forEach { drop(it, "left") }
    }

    private fun bind(
        group: HostedGroup,
        port: Int,
    ) {
        var last: IOException? = null
        for (address in group.addresses) {
            try {
                val server = ServerSocket().apply { bind(InetSocketAddress(address.address, port), BACKLOG) }
                synchronized(servers) { servers += server }
            } catch (e: IOException) {
                last = e
            }
        }
        if (servers.isEmpty()) throw last ?: IOException("no address to listen on")
    }

    private suspend fun acceptLoop(
        server: ServerSocket,
        group: HostedGroup,
    ) = coroutineScope {
        while (isActive) {
            val socket =
                try {
                    runInterruptible { server.accept() }
                } catch (_: IOException) {
                    return@coroutineScope
                }
            val from = slotFor(socket, group)
            if (from == null) {
                turnedAway.incrementAndGet()
                val _ = runCatching { socket.close() }
                continue
            }
            launch {
                val conn =
                    try {
                        admit(socket)
                    } finally {
                        unproven.release()
                        handshaking.remove(from)
                    }
                if (conn == null) {
                    turnedAway.incrementAndGet()
                    val _ = runCatching { socket.close() }
                } else {
                    carry(conn)
                }
            }
        }
    }

    // A handshake slot for [socket]: its address, when it dialled from inside the group, no handshake from that address
    // is running, and fewer than [UNPROVEN] are; null otherwise (nothing held).
    private fun slotFor(
        socket: Socket,
        group: HostedGroup,
    ): String? {
        if (group.addresses.none { socket.inetAddress.inPrefix(it.address, it.prefixLength) }) return null
        val from = socket.inetAddress?.hostAddress.orEmpty()
        if (!handshaking.add(from)) return null
        if (unproven.tryAcquire()) return from
        handshaking.remove(from)
        return null
    }

    // The handshake under one bound for the whole of it; null when the dialler is not a member or not in time.
    private suspend fun admit(socket: Socket): Conn? {
        val k = keyed.get()
        val link =
            bounded(socket) {
                socket.tcpNoDelay = true
                GroupLaneLink.host(socket.getInputStream(), socket.getOutputStream(), security, k.secret, sid, k.kid, selfId, hooks::admits)
            } ?: return null
        if (conns.size >= hooks.sessionSize() && !conns.containsKey(link.peerId)) return null
        val conn = Conn(socket, link, k.kid)
        conns.put(link.peerId, conn)?.let { drop(it, "replaced") }
        log("member ${link.peerId.take(ID_CHARS)} in (${conns.size})")
        publishMembers()
        return conn
    }

    private suspend fun hostTicks() {
        while (true) {
            delay(timings.rosterMs)
            val roster = roster()
            conns.values.forEach { offer(it, roster) }
            hooks.onRoster(roster)
        }
    }

    // Who is on the lane, and the bridges from what each connection reported and actually uplinked recently.
    private fun roster(): GroupLaneFrame.Roster {
        val members = listOf(selfId) + conns.keys.sorted()
        val offLane = hooks.sessionMembers() - members.toSet()
        val now = clock()
        val candidates =
            conns.values.mapNotNull { c ->
                val h = c.hears ?: return@mapNotNull null
                val evidenced = h.heard.filter { it in offLane && (c.uplinked[it] ?: 0) >= now - timings.uplinkEvidenceMs }
                BridgeCandidate(c.peer, evidenced.toSet(), h.sco, h.charging, h.batteryLow)
            } +
                hooks.hears(offLane).let { BridgeCandidate(selfId, it.heard.toSet() intersect offLane, it.sco, it.charging, it.batteryLow) }
        val bridges = GroupBridgePlan.choose(offLane, candidates).mapValues { it.value.sorted() }
        return GroupLaneFrame.Roster(members, bridges)
    }

    // ---- member ----

    /** Joins [ticket]'s group and holds a connection to [hostId]'s lane for session [sid]. */
    override fun join(
        ticket: GroupLaneTicket,
        sid: String,
        hostId: String,
    ) {
        val credentials = ticket.credentials
        val port = ticket.port
        this.sid = sid
        keyed.set(Keyed(ticket.kid, ticket.secret.copyOf()))
        this.hostId = hostId
        publish { it.copy(role = GroupLaneState.Role.MEMBER, stage = "joining", hostId = hostId) }
        job =
            scope.launch {
                try {
                    val group = joinWithRetries(credentials)
                    var dials = 0
                    while (isActive && dials <= timings.redials) {
                        publish { it.copy(stage = "dialling") }
                        val conn = dial(group, port, hostId)
                        if (conn != null) {
                            publish { it.copy(stage = "lane") }
                            publishMembers()
                            coroutineScope {
                                launch { memberTicks(conn) }
                                carry(conn)
                                coroutineContext.cancelChildren()
                            }
                            // A connection that came up (a rekey's reconnect, a reset) starts the count again.
                            dials = 0
                        }
                        dials += 1
                        redials.incrementAndGet()
                        delay(timings.redialMs)
                    }
                    fail("lane lost")
                } catch (e: DirectWifiException) {
                    fail("join: ${e.refusal ?: e.message}")
                } catch (e: IOException) {
                    fail("join: ${e.javaClass.simpleName}")
                } finally {
                    withContext(NonCancellable) { shutDown() }
                }
            }
    }

    /** The host's invite moved to a new secret under a new key (same group): reconnect with it, keeping the group. */
    override fun reconnect(ticket: GroupLaneTicket) {
        if (_state.value.role != GroupLaneState.Role.MEMBER || ticket.kid == keyed.get().kid) return
        val old = keyed.getAndSet(Keyed(ticket.kid, ticket.secret.copyOf()))
        conns.values.forEach { drop(it, "rekeyed") }
        old.secret.fill(0)
    }

    private suspend fun joinWithRetries(credentials: GroupCredentials): JoinedGroup {
        val deadline = clock() + timings.joinWindowMs
        while (true) {
            try {
                return wifi.join(credentials, timings.joinAttemptMs, ipv4 = true)
            } catch (e: DirectWifiException) {
                if (clock() >= deadline || e.refusal != null) throw e
                delay(timings.joinRetryMs)
            }
        }
    }

    // Dials the group owner (never an address a peer named) and runs the handshake; null when it fails every try.
    private suspend fun dial(
        group: JoinedGroup,
        port: Int,
        hostId: String,
    ): Conn? {
        repeat(timings.connectTries) {
            val socket = Socket()
            val k = keyed.get()
            val link =
                bounded(socket) {
                    socket.tcpNoDelay = true
                    socket.connect(InetSocketAddress(group.ownerAddress, port), timings.connectMs)
                    GroupLaneLink.join(socket.getInputStream(), socket.getOutputStream(), security, k.secret, sid, k.kid, hostId, selfId)
                }
            if (link != null) return Conn(socket, link, k.kid).also { conn -> conns[hostId] = conn }
            val _ = runCatching { socket.close() }
            delay(timings.connectRetryMs)
        }
        return null
    }

    private suspend fun memberTicks(conn: Conn) {
        while (true) {
            delay(timings.hearsMs)
            offer(conn, hooks.hears(hooks.sessionMembers() - _state.value.members.toSet()))
        }
    }

    // ---- either end ----

    // [block] on [socket] under one bound for the whole of it: the socket is closed when it runs out, which ends any
    // blocking read under it. Null when it fails or runs out.
    private suspend fun <T> bounded(
        socket: Socket,
        block: suspend () -> T,
    ): T? {
        val watchdog =
            scope.launch {
                delay(timings.handshakeMs)
                val _ = runCatching { socket.close() }
            }
        return try {
            runCatchingUnlessCancelled { block() }.getOrNull()
        } finally {
            watchdog.cancel()
        }
    }

    /**
     * Sends this phone's call frame [wire] down the lane: to every member from the host, to the host from a member. A
     * member's uplink of a frame it heard over the radios goes the same way.
     */
    override fun send(wire: WireEnvelope) {
        if (_state.value.role == GroupLaneState.Role.HOST && !firstSeen(wire)) return
        val frame = GroupLaneFrame.Wire(wire)
        conns.values.forEach { offer(it, frame) }
    }

    /** Ends the lane, takes the group down and gives the radio back, once. */
    override suspend fun stop() {
        conns.values.forEach { c -> val _ = runCatching { c.link.send(GroupLaneFrame.Bye) } }
        // Every socket first: a read blocked on one ends only when it closes, and cancellation cannot interrupt it. Then
        // the job is joined (its finally shuts the lane down), so the radio is back before the next lease.
        closeSockets()
        job?.cancelAndJoin()
        shutDown()
    }

    private fun closeSockets() {
        val bound = synchronized(servers) { servers.toList().also { servers.clear() } }
        bound.forEach { val _ = runCatching { it.close() } }
        conns.values.forEach { it.close() }
    }

    // Reads, writes and pings one connection until any of them ends; then drops it.
    // Any failure on the connection (a closed socket, keys wiped under a send, a hook that threw) ends that connection
    // alone, never the accept loop or the group it runs in.
    private suspend fun carry(conn: Conn) {
        runCatchingUnlessCancelled {
            coroutineScope {
                val reader = launch { runCatchingUnlessCancelled { read(conn) } }
                launch {
                    runCatchingUnlessCancelled { for (frame in conn.out) runInterruptible { conn.link.send(frame) } }
                    conn.close()
                }
                launch {
                    while (true) {
                        delay(timings.pingMs)
                        if (clock() - conn.heardAt > timings.silenceMs) break
                        offer(conn, GroupLaneFrame.Ping(clock()))
                    }
                    conn.close()
                }
                reader.join()
                coroutineContext.cancelChildren()
            }
        }
        drop(conn, "ended")
    }

    @Suppress("CyclomaticComplexMethod") // a flat dispatch over the frame types
    private suspend fun read(conn: Conn) {
        while (true) {
            val frame =
                try {
                    runInterruptible { conn.link.receive() }
                } catch (_: IOException) {
                    null
                } ?: return
            // The host meters every frame a member sends, its pings and reports too; a member trusts its host's.
            if (hostId == selfId) {
                when (conn.bucket.take()) {
                    null -> {
                        metered.incrementAndGet()
                        return
                    }

                    false -> {
                        metered.incrementAndGet()
                        continue
                    }

                    true -> {}
                }
            }
            conn.heardAt = clock()
            when (frame) {
                is GroupLaneFrame.Wire -> onWire(conn, frame.wire)
                is GroupLaneFrame.Ping -> offer(conn, GroupLaneFrame.Pong(frame.at, clock()))
                is GroupLaneFrame.Pong -> rtt = clock() - frame.at
                is GroupLaneFrame.Roster -> if (conn.peer == hostId && hostId != selfId) onRoster(frame) else return
                is GroupLaneFrame.Hears -> if (hostId == selfId) conn.hears = frame else return
                GroupLaneFrame.Bye -> return
                is GroupLaneFrame.Hello, is GroupLaneFrame.Welcome -> return
            }
        }
    }

    // A member's call frame on the host: checked, deduplicated, handed to every other member and this phone; on a member,
    // the host's frame to this phone.
    private suspend fun onWire(
        conn: Conn,
        wire: WireEnvelope,
    ) {
        if (hostId != selfId) {
            hooks.deliver(wire, conn.peer)
            return
        }
        val sender = hooks.check(wire)
        if (sender == null) {
            refused.incrementAndGet()
            return
        }
        if (!conns.containsKey(sender) && sender != selfId && sender != conn.peer) conn.uplinked[sender] = clock()
        if (!firstSeen(wire)) return
        val frame = GroupLaneFrame.Wire(wire)
        conns.values.forEach {
            if (it !== conn) {
                offer(it, frame)
                forwarded.incrementAndGet()
            }
        }
        hooks.deliver(wire, selfId)
    }

    private fun onRoster(roster: GroupLaneFrame.Roster) {
        publish { it.copy(members = roster.members) }
        hooks.onRoster(roster)
    }

    // The host's dedup, by the frame's bytes and signature, taken only after its check.
    private fun firstSeen(wire: WireEnvelope): Boolean {
        val digest =
            MessageDigest.getInstance("SHA-256").run {
                update(wire.signed)
                update(wire.sig)
                digest()
            }
        val key = digest.joinToString("") { "%02x".format(Locale.ROOT, it) }
        synchronized(seen) {
            if (!seen.add(key)) {
                dupes.incrementAndGet()
                return false
            }
            if (seen.size > SEEN_MAX) seen.remove(seen.first())
        }
        return true
    }

    private fun offer(
        conn: Conn,
        frame: GroupLaneFrame,
    ) {
        if (conn.out.trySend(frame).isFailure) outDropped.incrementAndGet()
    }

    private fun drop(
        conn: Conn,
        why: String,
    ) {
        conn.close()
        conn.link.wipe()
        if (conns.remove(conn.peer, conn)) {
            log("connection ${conn.peer.take(ID_CHARS)} $why (${conns.size})")
            publishMembers()
        }
    }

    private fun publishMembers() {
        if (_state.value.role == GroupLaneState.Role.HOST) publish { it.copy(members = listOf(selfId) + conns.keys.sorted()) }
        publish { it.copy(rttMs = rtt) }
    }

    private fun fail(why: String) {
        log("lane: $why")
        publish { it.copy(stage = "failed", error = why) }
    }

    private suspend fun shutDown() {
        closeSockets()
        conns.values.toList().forEach { drop(it, "stopped") }
        _invite.value?.secret?.fill(0)
        _invite.value = null
        keyed.get().secret.fill(0)
        if (released.compareAndSet(false, true)) {
            wifi.release()
            publish { it.copy(stage = if (it.stage == "failed") "failed" else "ended") }
        }
    }

    override fun snapshot(): GroupLaneState = counted(_state.value)

    private fun publish(change: (GroupLaneState) -> GroupLaneState) {
        _state.value = counted(change(_state.value))
    }

    private fun counted(s: GroupLaneState): GroupLaneState =
        s.copy(
            forwarded = forwarded.get(),
            refused = refused.get(),
            turnedAway = turnedAway.get(),
            dupes = dupes.get(),
            metered = metered.get(),
            outDropped = outDropped.get(),
            redials = redials.get(),
            rttMs = rtt,
        )

    companion object {
        const val SECRET_BYTES = 32

        /** Connections a host takes mid-handshake at once. */
        const val UNPROVEN = 4

        // A member's frames a connection takes at once and per second: several speakers' honest rate, as walkieBudget.
        const val BURST = 64
        const val PER_SECOND = 10.0

        // Metered frames in a row that end a connection.
        const val STRIKES = 64

        private const val OUT_QUEUE = 64
        private const val MS_PER_SECOND = 1000.0
        private const val ID_CHARS = 6
        private const val SEEN_MAX = 2048
        private const val BACKLOG = 8
    }
}
