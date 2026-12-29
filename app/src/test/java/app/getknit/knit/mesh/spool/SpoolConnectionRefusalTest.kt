package app.getknit.knit.mesh.spool

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How a connection reads a spool's `rate` that carries no `q` and no scope (its record bucket refusing before it decodes):
 * the oldest record still unanswered was cut, a request or a `sub`; and how long a LIST refused `rate` waits.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpoolConnectionRefusalTest {
    private class RecordingLink : SpoolLink {
        val sent = mutableListOf<ByteArray>()

        override fun send(bytes: ByteArray): Boolean {
            sent.add(bytes)
            return true
        }

        override fun close(
            code: Int,
            reason: String,
        ) = Unit

        inline fun <reified T> last(): T = SpoolCodec.decode<T>(sent.last())!!
    }

    private val scope = ByteArray(32) { it.toByte() }
    private val other = ByteArray(32) { (it + 1).toByte() }

    private fun id(seed: Int) = ByteArray(32) { (it + seed).toByte() }

    private fun connection(
        link: SpoolLink,
        onScopeError: suspend (String?, String, Long?) -> Unit = { _, _, _ -> },
    ) = SpoolConnection("ws://spool/spool/v1", link, {}, {}, onScopeError)

    private fun serverHello() =
        SpoolCodec.encode(
            SpoolHello(
                t = SpoolRecordType.HELLO,
                v = SPOOL_RECORD_VERSION,
                min = SPOOL_RECORD_VERSION,
                limits = SpoolLimits(maxBlob = 64, maxRecord = 4096, maxScopes = 8, maxPull = 2, maxFramesCap = 10, maxTtlMs = 1),
            ),
        )

    private fun rateNoQ(retryMs: Long? = null) =
        SpoolCodec.encode(SpoolErr(t = SpoolRecordType.ERR, code = SpoolErrCode.RATE, retryMs = retryMs))

    private fun digest(of: ByteArray) =
        SpoolCodec.encode(
            SpoolDigest(
                t = SpoolRecordType.DIGEST,
                scope = of,
                digest = ByteArray(8),
                count = 0,
                full = false,
                bounds = ScopeRegistry.DEFAULT_BOUNDS,
            ),
        )

    private fun sub(of: ByteArray) = listOf(ScopeSub(scope = of, bounds = ScopeRegistry.DEFAULT_BOUNDS))

    /**
     * A `rate` with no `q` and no scope is the spool's record bucket refusing the oldest record still unanswered: here a
     * `sub` already answered by its digest is passed over, the push in flight is cut first, then the LIST, then the `sub` sent
     * last. A `sub` that had an answer, and one sent after the cut record, stay marked until their own turn.
     */
    @Test
    fun `a rate with no q cuts the oldest unanswered record, one per refusal`() =
        runTest {
            val link = RecordingLink()
            val refused = mutableListOf<Pair<String?, String>>()
            val conn = connection(link, onScopeError = { s, c, _ -> refused += s to c })
            conn.onMessage(serverHello())
            val answered = id(10)
            val later = id(11)
            conn.sub(sub(answered))
            conn.onMessage(digest(answered))
            var push: SpoolReply? = null
            var list: SpoolReply.Listing? = null
            var listDone = false
            launch { push = conn.push(scope, other, byteArrayOf(1)) }
            launch {
                list = conn.list(scope)
                listDone = true
            }
            runCurrent()
            conn.sub(sub(later))

            conn.onMessage(rateNoQ(retryMs = 0))
            runCurrent()
            assertEquals("the push, oldest unanswered, is cut", SpoolErrCode.RATE, (push as? SpoolReply.Failed)?.code)
            assertFalse("the LIST still waits", listDone)
            assertTrue("the answered sub stays marked", conn.isSubscribed(hex(answered)))
            assertTrue("the later sub stays marked", conn.isSubscribed(hex(later)))

            conn.onMessage(rateNoQ(retryMs = 0))
            advanceTimeBy(5_001)
            runCurrent()
            assertTrue("the next refusal cut the LIST", listDone && list == null)
            assertTrue(conn.isSubscribed(hex(later)))
            assertTrue("no sub refused yet", refused.isEmpty())

            conn.onMessage(rateNoQ())
            runCurrent()
            assertFalse("the third cut the later sub", conn.isSubscribed(hex(later)))
            assertEquals(listOf<Pair<String?, String>>(hex(later) to SpoolErrCode.RATE), refused)
            assertTrue(conn.isSubscribed(hex(answered)))
        }

    /**
     * A `sub` record partly answered (a digest for one of its scopes) was decoded, so it is not the record a `rate` with no
     * `q` cut: the push sent after it is, and the record's unanswered scope stays marked.
     */
    @Test
    fun `a rate with no q passes over a sub record partly answered`() =
        runTest {
            val link = RecordingLink()
            val refused = mutableListOf<Pair<String?, String>>()
            val conn = connection(link, onScopeError = { s, c, _ -> refused += s to c })
            conn.onMessage(serverHello())
            val a = id(20)
            val b = id(21)
            conn.sub(
                listOf(
                    ScopeSub(scope = a, bounds = ScopeRegistry.DEFAULT_BOUNDS),
                    ScopeSub(scope = b, bounds = ScopeRegistry.DEFAULT_BOUNDS),
                ),
            )
            conn.onMessage(digest(a))
            var push: SpoolReply? = null
            launch { push = conn.push(scope, other, byteArrayOf(1)) }
            runCurrent()

            conn.onMessage(rateNoQ(retryMs = 0))
            runCurrent()
            assertEquals("the push is cut", SpoolErrCode.RATE, (push as? SpoolReply.Failed)?.code)
            assertTrue("the unanswered scope of the partly answered record stays marked", conn.isSubscribed(hex(b)))
            assertTrue(conn.isSubscribed(hex(a)))
            assertTrue("no sub refused", refused.isEmpty())
        }

    /** A LIST refused `rate` waits the `sub` hold's floor and at most its cap before it returns; a close ends the wait. */
    @Test
    fun `a refused LIST waits five seconds to a minute, and no longer than the connection`() =
        runTest {
            for ((retryMs, wait) in listOf(0L to 5_000L, (Long.MAX_VALUE - 1) to 60_000L)) {
                val link = RecordingLink()
                val conn = connection(link)
                conn.onMessage(serverHello())
                var done = false
                launch {
                    conn.list(scope)
                    done = true
                }
                runCurrent()
                val q = link.last<SpoolList>().q
                conn.onMessage(SpoolCodec.encode(SpoolErr(t = SpoolRecordType.ERR, code = SpoolErrCode.RATE, q = q, retryMs = retryMs)))
                advanceTimeBy(wait - 1)
                runCurrent()
                assertFalse("still waiting just short of ${wait}ms", done)
                advanceTimeBy(2)
                runCurrent()
                assertTrue("done at ${wait}ms", done)
            }

            val link = RecordingLink()
            val conn = connection(link)
            conn.onMessage(serverHello())
            val listing = async(UnconfinedTestDispatcher(testScheduler)) { conn.list(scope) }
            val q = link.last<SpoolList>().q
            conn.onMessage(SpoolCodec.encode(SpoolErr(t = SpoolRecordType.ERR, code = SpoolErrCode.RATE, q = q, retryMs = 60_000)))
            conn.onClosed()
            runCurrent()
            assertTrue("a close ends the wait", listing.isCompleted)
        }
}
