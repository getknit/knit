package app.getknit.knit.call

import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.transfer.DirectWifi
import app.getknit.knit.transfer.FakeDirectWifi
import app.getknit.knit.transfer.GroupAddress
import app.getknit.knit.transfer.GroupCredentials
import app.getknit.knit.transfer.HostedGroup
import app.getknit.knit.transfer.JoinedGroup
import app.getknit.knit.transfer.TransferRefusal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** A host and two members over loopback, the radio faked (ADR 2026-12.fc65). */
class GroupLaneTest {
    private val loopback = InetAddress.getLoopbackAddress()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nodes = CopyOnWriteArrayList<Node>()

    // Every lane stopped first, which closes its sockets: a read blocked on one ends only then, and a test that failed
    // before its own stop() would otherwise hang the fork here. Bounded, and a hang names each lane's state.
    @After
    fun close() =
        runBlocking {
            val done =
                withTimeoutOrNull(20_000) {
                    nodes.forEach { it.lane.stop() }
                    scope.coroutineContext.job.cancelAndJoin()
                }
            if (done == null) throw AssertionError("teardown hung: ${nodes.joinToString { "${it.id} ${it.lane.snapshot()}" }}")
        }

    private inner class LoopbackWifi : DirectWifi {
        val released = AtomicInteger()

        override fun refusal(): TransferRefusal? = null

        override suspend fun host(
            credentials: GroupCredentials,
            timeoutMs: Long,
            peerChannels: Set<Int>?,
        ) = HostedGroup(listOf(GroupAddress(loopback, 8)), 5180, "lo")

        override suspend fun join(
            credentials: GroupCredentials,
            attemptMs: Long,
            ipv4: Boolean,
        ) = JoinedGroup(loopback, "lo")

        override suspend fun release() {
            released.incrementAndGet()
        }
    }

    private class Ids(
        private val self: String,
    ) : GroupLaneSecurity {
        override fun sign(transcript: ByteArray): ByteArray = sig(self, transcript)

        override suspend fun verify(
            signer: String,
            transcript: ByteArray,
            sig: ByteArray,
        ): Boolean = sig.contentEquals(sig(signer, transcript))

        companion object {
            fun sig(
                id: String,
                transcript: ByteArray,
            ): ByteArray = MessageDigest.getInstance("SHA-256").digest(id.toByteArray() + transcript)
        }
    }

    // A frame's sender, as the host's check names it: the first byte of its signature indexes [SENDERS].
    private fun wire(
        from: Int,
        tag: Byte,
    ) = WireEnvelope(ttl = 1, sig = byteArrayOf(from.toByte(), tag), signed = byteArrayOf(tag, tag))

    private inner class Node(
        val id: String,
        val session: Set<String> = SENDERS.toSet(),
        val refuse: (WireEnvelope) -> Boolean = { false },
        clock: () -> Long = System::currentTimeMillis,
    ) {
        init {
            nodes += this
        }

        val wifi = LoopbackWifi()
        val got = CopyOnWriteArrayList<WireEnvelope>()
        val rosters = CopyOnWriteArrayList<GroupLaneFrame.Roster>()
        val hooks =
            object : GroupLaneHooks {
                override suspend fun admits(memberId: String) = memberId in session

                override fun sessionSize() = session.size

                override fun sessionMembers() = session

                override suspend fun check(wire: WireEnvelope): String? = if (refuse(wire)) null else SENDERS[wire.sig[0].toInt()]

                override suspend fun deliver(
                    wire: WireEnvelope,
                    hostId: String,
                ) {
                    got += wire
                }

                override fun hears(offLane: Set<String>) = GroupLaneFrame.Hears(emptyList(), false, false, false)

                override fun onRoster(roster: GroupLaneFrame.Roster) {
                    rosters += roster
                }
            }
        val lane =
            GroupLane(
                wifi,
                id,
                Ids(id),
                hooks,
                scope,
                clock = clock,
                timings =
                    GroupLaneTimings(
                        rosterMs = 200,
                        hearsMs = 200,
                        pingMs = 200,
                        silenceMs = 2_000,
                        rotationGraceMs = 300,
                        connectRetryMs = 50,
                        redialMs = 50,
                    ),
                // A port nothing on this machine holds: a draw in the ephemeral range can land on a live socket.
                newPort = FakeDirectWifi::freeLoopbackPort,
            )
    }

    private suspend fun until(
        vararg lanes: Node,
        what: () -> Boolean,
    ) {
        val done = withTimeoutOrNull(10_000) { while (!what()) delay(20) } != null
        if (!done) throw AssertionError("never came: ${lanes.joinToString { "${it.id} ${it.lane.snapshot()}" }}")
    }

    private suspend fun up(
        host: Node,
        vararg members: Node,
    ): GroupLaneTicket {
        host.lane.host(SID, 1)
        until(host) { host.lane.invite.value != null }
        val ticket = host.lane.invite.value!!
        // One at a time: every member dials from 127.0.0.1, and the host takes one handshake per address.
        for (m in members) {
            m.lane.join(ticket, SID, host.id)
            until(host, m) { m.lane.up && m.id in host.lane.state.value.members }
        }
        return ticket
    }

    @Test
    fun theHostHandsEachMembersCheckedFrameToTheOthersAndItsOwnToAll() =
        runBlocking {
            val host = Node("host")
            val a = Node("alice")
            val b = Node("bob")
            up(host, a, b)
            a.lane.send(wire(1, 1))
            until { host.got.size == 1 && b.got.size == 1 }
            assertEquals(0, a.got.size)
            host.lane.send(wire(0, 2))
            until { a.got.size == 1 && b.got.size == 2 }
            assertEquals(
                2,
                a.got
                    .single()
                    .sig[1]
                    .toInt(),
            )
            host.lane.stop()
            a.lane.stop()
            b.lane.stop()
            assertEquals(1, host.wifi.released.get())
        }

    @Test
    fun aFrameTheHostsCheckRefusesGoesNowhere() =
        runBlocking {
            val host = Node("host", refuse = { it.sig[1].toInt() == 9 })
            val a = Node("alice")
            val b = Node("bob")
            up(host, a, b)
            a.lane.send(wire(1, 9))
            a.lane.send(wire(1, 3))
            // The host hands a frame on before it delivers its own copy: both are waited for.
            until(host, b) { b.got.size == 1 && host.got.size == 1 }
            assertEquals(
                3,
                b.got
                    .single()
                    .sig[1]
                    .toInt(),
            )
            assertEquals(1, host.got.size)
            assertEquals(1L, host.lane.snapshot().refused)
            host.lane.stop()
        }

    @Test
    fun aFrameTwoMembersPushUpIsHandedOnOnce() =
        runBlocking {
            val host = Node("host")
            val a = Node("alice")
            val b = Node("bob")
            val c = Node("carol")
            up(host, a, b, c)
            // Dave's chunk, off the lane, heard over Bluetooth by Alice and Bob alike.
            val daves = wire(4, 5)
            a.lane.send(daves)
            b.lane.send(daves)
            // The second copy's drop, and the first copy handed on and delivered: then nothing more of Dave's can come.
            until(host, c) { host.lane.snapshot().dupes == 1L && c.got.isNotEmpty() && host.got.isNotEmpty() }
            assertEquals(1, c.got.size)
            assertEquals(1, host.got.size)
            host.lane.stop()
        }

    @Test
    fun aNodeOutsideTheSessionIsNeverOnTheLane() =
        runBlocking {
            val host = Node("host", session = setOf("host", "alice"))
            val a = Node("alice")
            val m = Node("mallory")
            up(host, a)
            m.lane.join(host.lane.invite.value!!, SID, "host")
            until { m.lane.state.value.stage == "failed" || m.lane.state.value.stage == "ended" }
            assertEquals(listOf("host", "alice"), host.lane.state.value.members)
            host.lane.stop()
        }

    @Test
    fun aRotationAdmitsUnderTheNewSecretAndAMemberReconnectsWithIt() =
        runBlocking {
            val host = Node("host")
            val a = Node("alice")
            up(host, a)
            host.lane.rotate(2)
            until {
                host.lane.invite.value
                    ?.kid == 2
            }
            val fresh = host.lane.invite.value!!
            a.lane.reconnect(fresh)
            until { a.lane.up && host.lane.state.value.members.size == 2 && a.lane.snapshot().redials >= 1 }
            a.lane.send(wire(1, 7))
            until { host.got.size == 1 }
            host.lane.stop()
        }

    @Test
    fun theHostDropsAMemberThatLeftTheSession() =
        runBlocking {
            val host = Node("host")
            val a = Node("alice")
            val b = Node("bob")
            up(host, a, b)
            host.lane.prune(setOf("host", "alice"))
            until { host.lane.state.value.members == listOf("host", "alice") }
            host.lane.stop()
        }

    @Test
    fun aMemberFloodingPingsIsMeteredAndCutOffWhileTheOthersCarryOn() =
        runBlocking {
            // From the flood on the host's clock stands still: its meter never refills and no connection reads as silent,
            // so only the meter's strikes can end Mallory's. Before it, Alice's own pings and reports refill as usual.
            val frozen = AtomicLong(-1)
            val host = Node("host", clock = { frozen.get().takeIf { it >= 0 } ?: System.currentTimeMillis() })
            val a = Node("alice")
            val ticket = up(host, a)
            // Mallory is a member with a modified client: proven, then a ping flood far past the host's meter.
            // Mallory's join reads under the socket's read timeout, so a host that never answers fails the test instead of
            // hanging the fork (2026-12-04). The deadlines name the host's state when a step overruns; they cannot end a
            // wait for an IO thread another class starved, since withContext returns only once its block has run.
            val socket = java.net.Socket(loopback, ticket.port).apply { soTimeout = 10_000 }
            val link =
                withTimeoutOrNull(10_000) {
                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                        GroupLaneLink.join(
                            socket.getInputStream(),
                            socket.getOutputStream(),
                            Ids("mallory"),
                            ticket.secret,
                            SID,
                            1,
                            "host",
                            "mallory",
                        )
                    }
                } ?: throw AssertionError("Mallory's join did not finish within 10 s: host ${host.lane.snapshot()}")
            until {
                host.lane.state.value.members
                    .contains("mallory")
            }
            frozen.set(System.currentTimeMillis())
            withTimeoutOrNull(10_000) {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    runCatching { repeat(GroupLane.BURST * 4) { link.send(GroupLaneFrame.Ping(it.toLong())) } }
                }
            } ?: throw AssertionError("Mallory's flood did not finish within 10 s: host ${host.lane.snapshot()}")
            until {
                !host.lane.state.value.members
                    .contains("mallory")
            }
            assertEquals(GroupLane.STRIKES.toLong(), host.lane.snapshot().metered)
            a.lane.send(wire(1, 4))
            until { host.got.size == 1 }
            socket.close()
            host.lane.stop()
        }

    @Test
    fun theHostSendsItsRosterToEveryMember() =
        runBlocking {
            val host = Node("host")
            val a = Node("alice")
            up(host, a)
            until { a.rosters.isNotEmpty() }
            assertEquals(listOf("host", "alice"), a.rosters.last().members)
            host.lane.stop()
        }

    private companion object {
        const val SID = "AAAAAAAAAAAAAAAAAAAAAA"
        val SENDERS = listOf("host", "alice", "bob", "carol", "dave", "mallory")
    }
}
