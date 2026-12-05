package app.getknit.knit.mesh.spool

import app.getknit.knit.data.crypto.PqSpoolWrapper
import app.getknit.knit.data.crypto.PublishedPqKeys
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.PqKeysContent
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.frameIdOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/**
 * The spool's copy of our own `pqkeys` (ADR 2026-11.d97g; the pqxdh contract §5, revisions 3 and 5; spec C-4.4-16 and
 * C-4.4-17): one stored wrapper of the published frame, the content byte for byte, re-wrapped at half a scope's retention
 * and stored before it is handed out. The round that asks for it is `ScopeSyncTest`'s.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpoolPqKeysTest {
    private val alice = "aaaaaaaaaaaaaaaaaaaaaaaaaa"
    private val ttl = ScopeRegistry.DEFAULT_TTL_MS
    private val publishedAt = 1_000_000L
    private val start = publishedAt + 3 * 24 * 60 * 60_000L

    /** `identity.key`'s post-quantum half, in memory: the published frame, the one wrapper, and every write of it. */
    private class Keys(
        @Volatile var published: PublishedPqKeys?,
    ) {
        @Volatile
        var wrapper: PqSpoolWrapper? = null
        val writes = mutableListOf<PqSpoolWrapper>()

        @Volatile
        var failWrites = false
    }

    private fun published(
        label: String = "published",
        version: Long = publishedAt,
    ): PublishedPqKeys =
        pqKeysFrame(frameIdOf(label), from = alice, sentAt = version, version = version).let {
            PublishedPqKeys(version, 1, it.sig, it.signed)
        }

    /** SHA-512: deterministic, and as long as an Ed25519 signature. */
    private fun sign(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(bytes)

    private fun subject(
        keys: Keys,
        now: () -> Long,
        on: () -> Boolean = { true },
        lock: Mutex = Mutex(),
    ): SpoolPqKeys {
        var minted = 0
        return SpoolPqKeys(
            on = on,
            published = { keys.published },
            stored = { keys.wrapper },
            record = {
                check(!keys.failWrites) { "the keystore refused the write" }
                keys.wrapper = it
                keys.writes += it
            },
            signRaw = ::sign,
            lock = lock,
            clock = now,
            newId = { frameIdOf("wrap${++minted}") },
        )
    }

    @Test
    fun `the first wrap is the published content byte for byte under a new id, stamped now and signed afresh`() =
        runTest {
            val keys = Keys(published())
            val frame = checkNotNull(subject(keys, { start }).current(ttl))

            val original = checkNotNull(WireCodec.decodeEnvelope(keys.published!!.signed))
            val wrapped = frame.envelope
            assertEquals(FrameType.PQKEYS, wrapped.type)
            assertEquals(alice, wrapped.senderId)
            assertNull("addressed to nobody, as the published frame is", wrapped.recipientId)
            assertNull(wrapped.group)
            assertEquals(frameIdOf("wrap1"), wrapped.id)
            assertTrue("a canonical id, or every build from v2.10.0 drops it", FrameId.toBytesOrNull(wrapped.id) != null)
            assertEquals(start, wrapped.sentAt)
            assertArrayEquals("the payload, byte for byte", original.payload, wrapped.payload)
            val before = checkNotNull(WireCodec.decodePayload<PqKeysContent>(original.payload))
            val after = checkNotNull(WireCodec.decodePayload<PqKeysContent>(wrapped.payload))
            assertEquals("no new version: a wrap is not a publish", before.version, after.version)
            assertEquals(before.kem.id, after.kem.id)
            assertArrayEquals(before.kem.pub, after.kem.pub)
            assertArrayEquals(before.kem.sig, after.kem.sig)
            assertArrayEquals(before.idk.pub, after.idk.pub)
            assertArrayEquals(before.idk.sig, after.idk.sig)
            assertArrayEquals("the frame is signed over its own new bytes", sign(frame.signed), frame.sig)
            assertArrayEquals(WireCodec.encodeEnvelope(wrapped), frame.signed)

            val stored = checkNotNull(keys.wrapper) { "stored before it was handed out" }
            assertEquals(1, keys.writes.size)
            assertArrayEquals(frame.signed, stored.signed)
            assertArrayEquals(frame.sig, stored.sig)
            assertEquals(start, stored.sentAt)
        }

    @Test
    fun `the stored wrapper is handed out until half the retention, and re-wrapped at it`() =
        runTest {
            val keys = Keys(published())
            var now = start
            val subject = subject(keys, { now })
            val first = checkNotNull(subject.current(ttl))

            now = start + ttl / 2 - 1
            val kept = checkNotNull(subject.current(ttl))
            assertEquals(first.envelope.id, kept.envelope.id)
            assertArrayEquals(first.signed, kept.signed)
            assertEquals("no write short of half the retention", 1, keys.writes.size)

            now = start + ttl / 2
            val next = checkNotNull(subject.current(ttl))
            assertEquals(frameIdOf("wrap2"), next.envelope.id)
            assertEquals(now, next.envelope.sentAt)
            assertArrayEquals(first.envelope.payload, next.envelope.payload)
            assertEquals(2, keys.writes.size)
            assertSame(keys.writes.last(), keys.wrapper)

            // A scope that keeps frames for less moves the half with it: the round passes its smallest TTL.
            val shorter = 7 * 60 * 60_000L
            now = start + ttl / 2 + shorter / 2
            assertEquals(frameIdOf("wrap3"), checkNotNull(subject.current(shorter)).envelope.id)
        }

    /** A tiny declared retention is floored at [SpoolPqKeys.MIN_REWRAP_TTL_MS]: no round re-wraps under half of it. */
    @Test
    fun `a tiny scope retention never makes every round re-wrap`() =
        runTest {
            val keys = Keys(published())
            var now = start
            val subject = subject(keys, { now })
            val first = checkNotNull(subject.current(60_000L))
            now = start + SpoolPqKeys.MIN_REWRAP_TTL_MS / 2 - 1
            assertEquals("floored: still the first", first.envelope.id, checkNotNull(subject.current(60_000L)).envelope.id)
            assertEquals(1, keys.writes.size)
            now = start + SpoolPqKeys.MIN_REWRAP_TTL_MS / 2
            assertEquals(frameIdOf("wrap2"), checkNotNull(subject.current(60_000L)).envelope.id)
        }

    /**
     * Defence in depth (the stage 2b security review): a stored wrapper whose payload is not the published frame's — a
     * publish whose drop of the wrapper was lost — is never handed out; the published frame is wrapped again.
     */
    @Test
    fun `a stored wrapper of another frame is re-wrapped from the published one`() =
        runTest {
            val keys = Keys(published())
            val subject = subject(keys, { start })
            checkNotNull(subject.current(ttl))
            keys.published = published("newer", version = publishedAt + 1)
            val next = checkNotNull(subject.current(ttl))
            assertEquals(frameIdOf("wrap2"), next.envelope.id)
            assertArrayEquals(checkNotNull(WireCodec.decodeEnvelope(keys.published!!.signed)).payload, next.envelope.payload)
        }

    @Test
    fun `a wrapper stamped past our clock's future window is re-wrapped, and one inside it is kept`() =
        runTest {
            val keys = Keys(published())
            var now = start + Protocol.MAX_FUTURE_SKEW_MS
            val subject = subject(keys, { now })
            val ahead = checkNotNull(subject.current(ttl))

            // The clock steps back by exactly the window: the wrapper is at its edge and stays.
            now = start
            assertEquals(ahead.envelope.id, checkNotNull(subject.current(ttl)).envelope.id)

            // A millisecond further and it is from the future: a new one, stamped by the clock as it is now.
            now = start - 1
            val again = checkNotNull(subject.current(ttl))
            assertEquals(frameIdOf("wrap2"), again.envelope.id)
            assertEquals(start - 1, again.envelope.sentAt)
        }

    @Test
    fun `post-quantum off wraps and stores nothing, and neither does a build that never published`() =
        runTest {
            val off = Keys(published())
            assertNull(subject(off, { start }, on = { false }).current(ttl))
            assertTrue(off.writes.isEmpty())

            val unpublished = Keys(published = null)
            assertNull(subject(unpublished, { start }).current(ttl))
            assertTrue(unpublished.writes.isEmpty())
        }

    @Test
    fun `a wrapper the keystore will not store is never handed out`() =
        runTest {
            val keys = Keys(published()).apply { failWrites = true }
            val subject = subject(keys, { start })
            assertTrue(runCatching { subject.current(ttl) }.isFailure)
            assertNull(keys.wrapper)

            keys.failWrites = false
            assertNotNull(subject.current(ttl))
            assertEquals(1, keys.writes.size)
        }

    /**
     * Why the wrap takes the publisher's lock: a publish that lands while a wrap is pending records a new frame and drops the
     * old wrapper, so the wrap that then runs must wrap the new frame, never store a wrapper of the old one over it.
     */
    @Test
    fun `a wrap waits for the publisher's lock and then wraps what the publish recorded`() =
        runTest {
            val keys = Keys(published())
            val lock = Mutex()
            val subject = subject(keys, { start }, lock = lock)

            lock.lock()
            val pending = async(UnconfinedTestDispatcher(testScheduler)) { subject.current(ttl) }
            assertFalse("held behind the publish", pending.isCompleted)
            assertTrue(keys.writes.isEmpty())
            // The publish under the lock: a new frame recorded, its predecessor's wrapper dropped (`recordPublishedPqKeys`).
            keys.published = published(label = "rotated", version = publishedAt + 1)
            keys.wrapper = null
            lock.unlock()

            val frame = checkNotNull(pending.await())
            val rotated = checkNotNull(WireCodec.decodeEnvelope(keys.published!!.signed))
            assertArrayEquals("the rotated frame's content", rotated.payload, frame.envelope.payload)
            assertEquals(publishedAt + 1, checkNotNull(WireCodec.decodePayload<PqKeysContent>(frame.envelope.payload)).version)
            assertEquals(1, keys.writes.size)
        }
}
