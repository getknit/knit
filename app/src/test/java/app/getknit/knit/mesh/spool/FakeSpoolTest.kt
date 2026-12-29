package app.getknit.knit.mesh.spool

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fake relay's own store rules, where a lab or sync test leans on them as the daemon's. */
class FakeSpoolTest {
    private suspend fun SpoolSocket.push(
        q: Long,
        scope: ByteArray,
        data: ByteArray,
    ): ByteArray {
        send(SpoolCodec.encode(SpoolPush(t = SpoolRecordType.PUSH, q = q, scope = scope, blobId = sha256(data), data = data)))
        return answer()
    }

    /** The next `ok` or `err`, past any digest or event the spool says meanwhile. */
    private suspend fun SpoolSocket.answer(): ByteArray =
        withTimeout(5_000) {
            var record = incoming.receive()
            while (SpoolCodec.peekType(record) !in setOf(SpoolRecordType.OK, SpoolRecordType.ERR)) record = incoming.receive()
            record
        }

    /** Subscribes [scope] declaring a store life of [ttlMs], and takes the digest that answers it. */
    private suspend fun SpoolSocket.sub(
        q: Long,
        scope: ByteArray,
        ttlMs: Long,
    ) {
        val bounds = ScopeBounds(maxFrames = 400, ttlMs = ttlMs, maxBlob = 65_536)
        send(SpoolCodec.encode(SpoolSub(t = SpoolRecordType.SUB, q = q, subs = listOf(ScopeSub(scope, bounds)))))
        withTimeout(5_000) {
            do {
                val type = SpoolCodec.peekType(incoming.receive())
            } while (type != SpoolRecordType.DIGEST)
        }
    }

    /** Puts one whole one-chunk attachment [aid] holding [data] into [scope]. */
    private suspend fun SpoolSocket.aput(
        q: Long,
        scope: ByteArray,
        aid: ByteArray,
        data: ByteArray,
    ): ByteArray {
        val record =
            SpoolAput(t = SpoolRecordType.APUT, q = q, scope = scope, aid = aid, idx = 0, total = 1, cid = sha256(data), data = data)
        send(SpoolCodec.encode(record))
        return answer()
    }

    private suspend fun FakeSpool.hello(): SpoolSocket = dial("wss://fake").also { withTimeout(5_000) { it.incoming.receive() } }

    @Test
    fun `a push that would create a scope past the store's cap is refused quota and creates nothing`() =
        runBlocking {
            // knit-spool's `SpoolServer.handlePush`: a push into a scope the store does not hold meets the new-scope gates, the
            // cap among them, as a SUB would.
            val spool = FakeSpool(scopeQuota = 1)
            val socket = spool.dial("wss://fake")
            withTimeout(5_000) { socket.incoming.receive() } // the hello

            val first = socket.push(1, ByteArray(32) { 1 }, byteArrayOf(1, 2, 3))
            assertEquals(SpoolRecordType.OK, SpoolCodec.peekType(first))
            assertEquals(1, spool.heldScopeCount)

            val second = checkNotNull(SpoolCodec.decode<SpoolErr>(socket.push(2, ByteArray(32) { 2 }, byteArrayOf(4, 5, 6))))
            assertEquals(SpoolErrCode.QUOTA, second.code)
            assertEquals("the refused push made no scope", 1, spool.heldScopeCount)
        }

    @Test
    fun `a relay with a life ages a blob out at that life, tells the scope's digest and refuses it again`() =
        runBlocking {
            var now = 1_000L
            val life = 48 * 60 * 60_000L
            val spool = FakeSpool(lifeMs = life, lifeClock = { now })
            val socket = spool.dial("wss://fake")
            withTimeout(5_000) { socket.incoming.receive() } // the hello
            val scope = ByteArray(32) { 3 }
            val data = byteArrayOf(7, 8, 9)
            assertEquals(SpoolRecordType.OK, SpoolCodec.peekType(socket.push(1, scope, data)))
            val idHex = hex(sha256(data))
            assertEquals(setOf(idHex), spool.liveIds(hex(scope)))

            // knit-spool's `sweepScope` ages a blob once `arrivedAt + ttl < now`: still there at the life itself.
            now += life
            spool.ageOut()
            assertEquals("still live at its life exactly", setOf(idHex), spool.liveIds(hex(scope)))

            now += 1
            spool.ageOut()
            assertTrue("gone a millisecond past its life", spool.liveIds(hex(scope)).isEmpty())
            val digest =
                withTimeout(5_000) {
                    var record = socket.incoming.receive()
                    while (SpoolCodec.peekType(record) != SpoolRecordType.DIGEST) record = socket.incoming.receive()
                    checkNotNull(SpoolCodec.decode<SpoolDigest>(record))
                }
            assertEquals(hex(scope), hex(digest.scope))
            assertEquals("the digest counts it gone", 0, digest.count)
            val again = checkNotNull(SpoolCodec.decode<SpoolErr>(socket.push(2, scope, data)))
            assertEquals("a re-push of the same bytes", SpoolErrCode.TOMBSTONED, again.code)
            assertTrue(spool.liveIds(hex(scope)).isEmpty())
        }

    @Test
    fun `a tombstone lapses one life after the removal, and the same bytes are taken again after it`() =
        runBlocking {
            // knit-spool's `removeToTombstone` / `dropAttachment` stamp a tombstone `now + ttl`, and `sweepScope` drops it once
            // that lies before now: a re-push refused `tombstoned` through the whole window is stored again after it.
            var now = 1_000L
            val life = 48 * 60 * 60_000L
            val spool = FakeSpool(lifeMs = life, lifeClock = { now })
            val socket = spool.hello()
            val scope = ByteArray(32) { 4 }
            socket.sub(1, scope, ttlMs = life)
            val data = byteArrayOf(1, 1, 2)
            val aid = ByteArray(32) { 9 }
            val chunk = byteArrayOf(5, 6)
            assertEquals(SpoolRecordType.OK, SpoolCodec.peekType(socket.push(2, scope, data)))
            assertEquals(SpoolRecordType.OK, SpoolCodec.peekType(socket.aput(3, scope, aid, chunk)))

            now += life + 1
            spool.ageOut()
            val removedAt = now
            assertTrue("aged out", spool.liveIds(hex(scope)).isEmpty())

            now = removedAt + life
            val blobInside = checkNotNull(SpoolCodec.decode<SpoolErr>(socket.push(4, scope, data)))
            assertEquals("the blob's tombstone holds through its last millisecond", SpoolErrCode.TOMBSTONED, blobInside.code)
            val attachInside = checkNotNull(SpoolCodec.decode<SpoolErr>(socket.aput(5, scope, aid, chunk)))
            assertEquals("the attachment's tombstone holds through its last millisecond", SpoolErrCode.TOMBSTONED, attachInside.code)

            now += 1
            assertEquals(
                "the blob is taken again once its tombstone lapsed",
                SpoolRecordType.OK,
                SpoolCodec.peekType(socket.push(6, scope, data)),
            )
            assertEquals(setOf(hex(sha256(data))), spool.liveIds(hex(scope)))
            assertEquals(
                "the attachment is taken again once its tombstone lapsed",
                SpoolRecordType.OK,
                SpoolCodec.peekType(socket.aput(7, scope, aid, chunk)),
            )
        }

    @Test
    fun `a commons ages at its own pinned life, shorter than the relay's`() =
        runBlocking {
            // knit-spool ages each scope by its own `bounds.ttlMs`: the commons's operator-pinned 24 h, a DM scope's 48 h.
            var now = 1_000L
            val relayLife = 48 * 60 * 60_000L
            val commonsLife = 24 * 60 * 60_000L
            val commons = ByteArray(32) { 5 }
            val spool =
                FakeSpool(
                    commons = commons to SpoolCommonsInfo(maxFrames = 400, ttlMs = commonsLife, maxBlob = 65_536),
                    lifeMs = relayLife,
                    lifeClock = { now },
                )
            val socket = spool.hello()
            val dm = ByteArray(32) { 6 }
            assertEquals(SpoolRecordType.OK, SpoolCodec.peekType(socket.push(1, commons, byteArrayOf(1))))
            assertEquals(SpoolRecordType.OK, SpoolCodec.peekType(socket.push(2, dm, byteArrayOf(2))))

            now += commonsLife + 1
            spool.ageOut()
            assertTrue("the commons's blob is gone past its own life", spool.liveIds(hex(commons)).isEmpty())
            assertEquals("the other scope's is not", 1, spool.liveIds(hex(dm)).size)

            now += relayLife - commonsLife
            spool.ageOut()
            assertTrue("the other scope's goes at the relay's life", spool.liveIds(hex(dm)).isEmpty())
        }

    @Test
    fun `a scope ages at the life its SUB declared, clamped to the relay's`() =
        runBlocking {
            // knit-spool's `subscribe` applies the declared `ttlMs` clamped to `maxTtlMs`, and the sweep ages by that.
            var now = 1_000L
            val relayLife = 48 * 60 * 60_000L
            val shortLife = 12 * 60 * 60_000L
            val spool = FakeSpool(lifeMs = relayLife, lifeClock = { now })
            val socket = spool.hello()
            val short = ByteArray(32) { 7 }
            val long = ByteArray(32) { 8 }
            socket.sub(1, short, ttlMs = shortLife)
            socket.sub(2, long, ttlMs = 3 * relayLife)
            assertEquals(SpoolRecordType.OK, SpoolCodec.peekType(socket.push(3, short, byteArrayOf(3))))
            assertEquals(SpoolRecordType.OK, SpoolCodec.peekType(socket.push(4, long, byteArrayOf(4))))

            now += shortLife + 1
            spool.ageOut()
            assertTrue("the short scope ages at its declared life", spool.liveIds(hex(short)).isEmpty())
            assertEquals(1, spool.liveIds(hex(long)).size)

            now += relayLife - shortLife
            spool.ageOut()
            assertTrue("a declaration past the relay's life is clamped to it", spool.liveIds(hex(long)).isEmpty())
        }
}
