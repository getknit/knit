package app.getknit.knit.call

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest

/**
 * A lane connection's handshake and seal over loopback sockets (ADR 2026-12.fc65). Identities sign with a stand-in: a
 * digest of the signer's id and the transcript, checked only for ids the test pinned. The real signatures and keys are
 * `GroupLaneCryptoTest`'s.
 */
class GroupLaneLinkTest {
    private class Ids(
        private val self: String,
        private val pinned: Set<String>,
    ) : GroupLaneSecurity {
        override fun sign(transcript: ByteArray): ByteArray = sig(self, transcript)

        override suspend fun verify(
            signer: String,
            transcript: ByteArray,
            sig: ByteArray,
        ): Boolean = signer in pinned && sig.contentEquals(sig(signer, transcript))

        companion object {
            fun sig(
                id: String,
                transcript: ByteArray,
            ): ByteArray = MessageDigest.getInstance("SHA-256").digest(id.toByteArray() + transcript)
        }
    }

    private val secret = ByteArray(32) { 7 }
    private val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())

    @After
    fun close() = server.close()

    private suspend fun <T> pair(
        host: suspend (Socket) -> GroupLaneLink,
        member: suspend (Socket) -> T,
    ): Pair<Result<GroupLaneLink>, Result<T>> =
        withContext(Dispatchers.IO) {
            withTimeout(10_000) {
                val h =
                    async {
                        val s = server.accept()
                        runCatching { host(s) }.also { if (it.isFailure) s.close() }
                    }
                val socket = Socket(server.inetAddress, server.localPort)
                val m = runCatching { member(socket) }
                if (m.isFailure) socket.close()
                h.await() to m
            }
        }

    private suspend fun hostSide(
        s: Socket,
        admits: Set<String> = setOf("alice"),
        security: GroupLaneSecurity = Ids("host", setOf("alice", "mallory")),
        laneSecret: ByteArray = secret,
    ) = GroupLaneLink.host(s.getInputStream(), s.getOutputStream(), security, laneSecret, SID, 3, "host", { it in admits })

    private suspend fun memberSide(
        s: Socket,
        self: String = "alice",
        claims: String = self,
        hostId: String = "host",
        laneSecret: ByteArray = secret,
    ) = GroupLaneLink.join(s.getInputStream(), s.getOutputStream(), Ids(self, setOf("host")), laneSecret, SID, 3, hostId, claims)

    @Test
    fun aMemberAndItsHostProveEachOtherAndCarrySealedFrames() =
        runBlocking {
            val (h, m) = pair({ hostSide(it) }, { memberSide(it) })
            val host = h.getOrThrow()
            val member = m.getOrThrow()
            assertEquals("alice", host.peerId)
            assertEquals("host", member.peerId)
            withContext(Dispatchers.IO) {
                member.send(GroupLaneFrame.Ping(5))
                assertEquals(5L, (host.receive() as GroupLaneFrame.Ping).at)
                host.send(GroupLaneFrame.Pong(5, 6))
                assertEquals(6L, (member.receive() as GroupLaneFrame.Pong).peerAt)
            }
        }

    @Test
    fun aNodeTheSessionDoesNotAdmitIsRefused() =
        runBlocking {
            val (h, m) = pair({ hostSide(it, admits = emptySet()) }, { memberSide(it) })
            assertTrue(h.isFailure)
            assertTrue(m.isFailure)
        }

    @Test
    fun aMemberClaimingAnotherMembersIdFailsItsSignature() =
        runBlocking {
            // Mallory holds the lane secret (a member) and claims to be Alice; she can only sign as herself.
            val (h, _) = pair({ hostSide(it, admits = setOf("alice", "mallory")) }, { memberSide(it, self = "mallory", claims = "alice") })
            assertTrue(h.isFailure)
        }

    @Test
    fun aWelcomeFromAnotherHostIsRefused() =
        runBlocking {
            // A host that holds the lane secret and admits anyone, but is not the host the member dialled.
            val lax =
                object : GroupLaneSecurity {
                    override fun sign(transcript: ByteArray) = Ids.sig("mallory", transcript)

                    override suspend fun verify(
                        signer: String,
                        transcript: ByteArray,
                        sig: ByteArray,
                    ) = true
                }
            val (_, m) =
                pair({ s ->
                    GroupLaneLink.host(s.getInputStream(), s.getOutputStream(), lax, secret, SID, 3, "mallory", { true })
                }, { memberSide(it) })
            assertEquals("welcome from another host", m.exceptionOrNull()?.message)
        }

    @Test
    fun aDiallerWithoutTheLaneSecretGetsNoFurtherThanItsHello() =
        runBlocking {
            val (h, m) = pair({ hostSide(it) }, { memberSide(it, laneSecret = ByteArray(32) { 9 }) })
            assertTrue(h.isFailure)
            assertTrue(m.isFailure)
        }

    @Test
    fun aRecordedConnectionReplayedToANewOneFails() =
        runBlocking {
            // Record everything an honest member writes on one connection.
            val recorded = ByteArrayOutputStream()
            val (h1, m1) =
                pair({ hostSide(it) }, { s ->
                    val tee = Tee(s.getOutputStream(), recorded)
                    GroupLaneLink.join(s.getInputStream(), tee, Ids("alice", setOf("host")), secret, SID, 3, "host", "alice")
                })
            assertTrue(h1.isSuccess && m1.isSuccess)
            // Replay it, byte for byte, as a new connection: the host's fresh nonce makes every frame fail its tag.
            val replay = recorded.toByteArray()
            val (h2, _) =
                pair({ hostSide(it) }, { s ->
                    s.getOutputStream().apply {
                        write(replay)
                        flush()
                    }
                    withContext(Dispatchers.IO) { s.getInputStream().read(ByteArray(64)) }
                })
            assertTrue(h2.isFailure)
        }

    @Test
    fun aFrameThatFailsItsTagEndsTheConnection() =
        runBlocking {
            val out = ByteArrayOutputStream()
            // A length and junk where a sealed frame should be.
            val junk = byteArrayOf(0, 0, 0, 20) + ByteArray(20)
            val input: InputStream = ByteArrayInputStream(ByteArray(16) + junk)
            val failed =
                runCatching {
                    GroupLaneLink.host(input, out, Ids("host", setOf("alice")), secret, SID, 3, "host", { true })
                }
            assertTrue(failed.exceptionOrNull() is IOException)
        }

    private class Tee(
        private val a: OutputStream,
        private val b: OutputStream,
    ) : OutputStream() {
        override fun write(x: Int) {
            a.write(x)
            b.write(x)
        }

        override fun write(
            buf: ByteArray,
            off: Int,
            len: Int,
        ) {
            a.write(buf, off, len)
            b.write(buf, off, len)
        }

        override fun flush() = a.flush()
    }

    private companion object {
        const val SID = "AAAAAAAAAAAAAAAAAAAAAA"
    }
}
