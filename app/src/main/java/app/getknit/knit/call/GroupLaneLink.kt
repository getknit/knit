package app.getknit.knit.call

import app.getknit.knit.mesh.crypto.GroupLaneCrypto
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom

/**
 * The identity half of the lane's handshake (ADR 2026-12.fc65): this phone's signature over a transcript, and whether a
 * signature is a given node's under the key this phone pinned for it. Implemented over `MessageCrypto` and the key
 * directory in production; tests sign with fixed identities.
 */
interface GroupLaneSecurity {
    /** This phone's identity signature over [transcript]. */
    fun sign(transcript: ByteArray): ByteArray

    /** Whether [sig] over [transcript] is [signer]'s, under the key this phone pinned for [signer]. */
    suspend fun verify(
        signer: String,
        transcript: ByteArray,
        sig: ByteArray,
    ): Boolean
}

/**
 * One sealed connection of a group call's lane, over its streams (ADR 2026-12.fc65). Pure and transport-neutral, like
 * `CallLane`, and JVM-tested in `GroupLaneLinkTest`.
 *
 * The member writes a fresh nonce, the host a fresh nonce, and each direction is sealed under a key derived from the lane
 * secret and both nonces, its frames numbered: a frame replayed, dropped, moved or recorded from an earlier connection
 * fails its tag and ends the read. The member's first sealed frame is [GroupLaneFrame.Hello], signed with its identity
 * over the handshake; the host takes it only from a member [admits] names and answers [GroupLaneFrame.Welcome], signed
 * the same way, which the member takes only from the host it dialled. Anyone holding the Wi-Fi passphrase alone reads
 * and injects nothing.
 *
 * Each frame on the stream is `len(u32be) ‖ sealed`. Blocking I/O: callers run it on an I/O dispatcher and stop it by
 * closing the socket under it.
 */
class GroupLaneLink private constructor(
    input: InputStream,
    output: OutputStream,
    private val sealer: GroupLaneCrypto.Sealer,
    private val opener: GroupLaneCrypto.Opener,
    /** The node id at the other end, proven by its signature. */
    val peerId: String,
) {
    private val reader = DataInputStream(BufferedInputStream(input))
    private val writer = DataOutputStream(BufferedOutputStream(output))
    private val writeLock = Any()

    /** Seals and writes [frame]; throws [IOException] when the connection is gone. Safe from any thread. */
    fun send(frame: GroupLaneFrame) {
        val plain = GroupLaneFrames.encode(frame)
        if (plain.size - 1 > GroupLaneFrames.MAX_BODY) throw IOException("lane frame of ${plain.size} bytes")
        synchronized(writeLock) { writeSealed(writer, sealer.seal(plain)) }
    }

    /**
     * The next frame, or null at a clean end of the stream. A frame that fails its tag, or is not a well-formed frame,
     * throws [IOException]: the connection is over.
     */
    fun receive(): GroupLaneFrame? {
        val sealed = readSealed(reader) ?: return null
        val plain = opener.open(sealed) ?: throw IOException("lane frame failed its tag")
        return GroupLaneFrames.decode(plain) ?: throw IOException("lane frame did not decode")
    }

    // The same connection, its peer now proven as [peerId]: the reader keeps what it buffered.
    private constructor(
        unproven: GroupLaneLink,
        peerId: String,
    ) : this(unproven.reader, unproven.writer, unproven.sealer, unproven.opener, peerId)

    /** Forgets the connection's keys. */
    fun wipe() {
        sealer.wipe()
        opener.wipe()
    }

    companion object {
        const val NONCE_BYTES = GroupLaneCrypto.NONCE_BYTES

        // A sealed frame is its body, a type byte and a 16-byte tag.
        private const val TAG_BYTES = 16
        private const val MAX_SEALED = GroupLaneFrames.MAX_BODY + 1 + TAG_BYTES

        /**
         * The host's end of a connection just accepted: reads the member's nonce, writes its own, and takes the member's
         * hello only from a node id [admits] names whose signature verifies. Throws [IOException] for anything else.
         */
        @Suppress("LongParameterList", "ThrowsCount") // every fact the handshake binds, each refusal its own
        suspend fun host(
            input: InputStream,
            output: OutputStream,
            security: GroupLaneSecurity,
            laneSecret: ByteArray,
            sid: String,
            kid: Int,
            hostId: String,
            admits: suspend (String) -> Boolean,
            rng: SecureRandom = SecureRandom(),
        ): GroupLaneLink {
            val memberNonce = ByteArray(NONCE_BYTES).also(DataInputStream(input)::readFully)
            val hostNonce = ByteArray(NONCE_BYTES).also(rng::nextBytes)
            output.write(hostNonce)
            output.flush()
            val keys = GroupLaneCrypto.keys(laneSecret, hostNonce, memberNonce)
            val (sealer, opener) = GroupLaneCrypto.host(keys, sid)
            keys.wipe()
            val link = GroupLaneLink(input, output, sealer, opener, peerId = "")
            try {
                val hello = link.receive() as? GroupLaneFrame.Hello ?: throw IOException("first frame not a hello")
                val member = hello.memberId
                if (member == hostId || !admits(member)) throw IOException("hello from a non-member")
                val said = GroupLaneCrypto.helloTranscript(sid, kid, hostId, member, hostNonce, memberNonce)
                if (!security.verify(member, said, hello.sig)) throw IOException("hello failed its signature")
                val proven = GroupLaneLink(link, member)
                val welcome = GroupLaneCrypto.welcomeTranscript(sid, kid, hostId, member, hostNonce, memberNonce)
                proven.send(GroupLaneFrame.Welcome(hostId, security.sign(welcome)))
                return proven
            } catch (e: IOException) {
                link.wipe()
                throw e
            }
        }

        /**
         * The member's end of a connection just dialled to the host [hostId]: writes its nonce, reads the host's, sends
         * its signed hello and takes the welcome only from [hostId]. Throws [IOException] for anything else.
         */
        @Suppress("LongParameterList", "ThrowsCount") // every fact the handshake binds, each refusal its own
        suspend fun join(
            input: InputStream,
            output: OutputStream,
            security: GroupLaneSecurity,
            laneSecret: ByteArray,
            sid: String,
            kid: Int,
            hostId: String,
            selfId: String,
            rng: SecureRandom = SecureRandom(),
        ): GroupLaneLink {
            val memberNonce = ByteArray(NONCE_BYTES).also(rng::nextBytes)
            output.write(memberNonce)
            output.flush()
            val hostNonce = ByteArray(NONCE_BYTES).also(DataInputStream(input)::readFully)
            val keys = GroupLaneCrypto.keys(laneSecret, hostNonce, memberNonce)
            val (sealer, opener) = GroupLaneCrypto.member(keys, sid)
            keys.wipe()
            val link = GroupLaneLink(input, output, sealer, opener, hostId)
            try {
                val hello = GroupLaneCrypto.helloTranscript(sid, kid, hostId, selfId, hostNonce, memberNonce)
                link.send(GroupLaneFrame.Hello(selfId, security.sign(hello)))
                val welcome = link.receive() as? GroupLaneFrame.Welcome ?: throw IOException("first answer not a welcome")
                if (welcome.hostId != hostId) throw IOException("welcome from another host")
                val said = GroupLaneCrypto.welcomeTranscript(sid, kid, hostId, selfId, hostNonce, memberNonce)
                if (!security.verify(hostId, said, welcome.sig)) throw IOException("welcome failed its signature")
                return link
            } catch (e: IOException) {
                link.wipe()
                throw e
            }
        }

        private fun writeSealed(
            writer: DataOutputStream,
            sealed: ByteArray,
        ) {
            writer.writeInt(sealed.size)
            writer.write(sealed)
            writer.flush()
        }

        private fun readSealed(reader: DataInputStream): ByteArray? {
            val len =
                try {
                    reader.readInt()
                } catch (_: EOFException) {
                    return null
                }
            if (len !in TAG_BYTES + 1..MAX_SEALED) throw IOException("lane frame of $len bytes")
            return ByteArray(len).also(reader::readFully)
        }
    }
}
