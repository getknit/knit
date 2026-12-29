package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.data.crypto.AnsweredInit
import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Option (d)'s write coalescing (the session-set contract §3; the supervisor's write-cost condition): a burst of answers,
 * a hostile peer's fresh v4 inits included, costs one `identity.key` rewrite per window, the pending list is bounded as the
 * record is, and a failing write loses the pending answers, never the store.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AnsweredInitWriterTest {
    private fun id(n: Int) = SessionId.of(ByteArray(SessionId.SIZE) { n.toByte() })

    @Test
    fun aBurstCostsOneWritePerWindow() =
        runTest {
            val writes = mutableListOf<List<AnsweredInit>>()
            val writer = AnsweredInitWriter(backgroundScope, { batch, _ -> writes += batch }, clock = { testScheduler.currentTime })
            repeat(50) { writer.record("peer", id(it)) }
            runCurrent()
            assertTrue("nothing before the window ends", writes.isEmpty())
            advanceTimeBy(AnsweredInitWriter.COALESCE_MS + 1)
            assertEquals("one write", 1, writes.size)
            assertEquals(50, writes.single().size)

            repeat(3) { writer.record("peer", id(100 + it)) }
            advanceTimeBy(AnsweredInitWriter.COALESCE_MS - 1)
            assertEquals("the next window has its own wait", 1, writes.size)
            advanceTimeBy(2)
            assertEquals(2, writes.size)
        }

    @Test
    fun thePendingListIsBoundedAsTheRecordIs() =
        runTest {
            val writer = AnsweredInitWriter(backgroundScope, { _, _ -> }, clock = { 1_000L })
            repeat(IdentityKeyStore.ANSWERED_MAX * 3) { writer.record("sybil-$it", id(it % 100)) }
            assertTrue(writer.pendingCount() <= IdentityKeyStore.ANSWERED_MAX + 1)
        }

    @Test
    fun aFailingWriteDropsThePendingAnswersOnly() =
        runTest {
            val logged = mutableListOf<String>()
            val writer =
                AnsweredInitWriter(backgroundScope, { _, _ -> error("the Keystore refused") }, clock = { 1_000L }, log = { logged += it })
            writer.record("peer", id(1))
            writer.flush()
            assertEquals(0, writer.pendingCount())
            assertEquals(1, logged.size)
        }

    /** The stored record, as `IdentityKeyStore` keeps it: written whole, forgotten by a predicate on the peer. */
    private class FakeRecord {
        val entries = ArrayList<AnsweredInit>()

        fun write(batch: List<AnsweredInit>) = synchronized(entries) { entries += batch }

        val forgets = AtomicInteger()

        fun forget(drop: (String) -> Boolean) {
            synchronized(entries) { entries.removeAll { drop(it.peerId) } }
            forgets.incrementAndGet()
        }

        fun peers(): Set<String> = synchronized(entries) { entries.mapTo(HashSet()) { it.peerId } }
    }

    @Test
    fun aForgetNeverTouchesTheStoreOnItsCallersThread() =
        runTest {
            val record = FakeRecord()
            record.write(listOf(AnsweredInit("peer", id(1).toByteArray(), 1_000L)))
            val writer = AnsweredInitWriter(this, { batch, _ -> record.write(batch) }, record::forget, clock = { 1_000L })
            writer.record("peer", id(2))

            writer.forget("peer")
            assertEquals("the pending answer goes at once", 0, writer.pendingCount())
            assertEquals("the stored half waits for the writer's own scope", setOf("peer"), record.peers())
            runCurrent()
            assertTrue("then the store lets go of it", record.peers().isEmpty())
        }

    @Test
    fun aForgetDuringAFlushsWriteLeavesNothingOfThePeer() =
        runBlocking {
            val record = FakeRecord()
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            // The writer's IO is one thread, so where its forget stands can be read off that thread.
            val io = AtomicReference<Thread>()
            val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "answered-io").also { io.set(it) } }
            val dispatcher = executor.asCoroutineDispatcher()
            try {
                val writer =
                    AnsweredInitWriter(
                        CoroutineScope(dispatcher),
                        { batch, _ ->
                            entered.countDown()
                            release.await()
                            record.write(batch)
                        },
                        record::forget,
                        clock = { 1_000L },
                    )
                writer.record("peer", id(1))
                writer.record("other", id(2))
                val flushing = thread { writer.flush() }
                assertTrue("the flush is mid-write", entered.await(AWAIT_S, TimeUnit.SECONDS))

                val forgot = writer.forget("peer")
                // Release the write only once the forget has either run on the store or waits behind the write:
                // without the shared monitor it runs first, every time, and the write then puts the peer back.
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_S)
                while (record.forgets.get() == 0 && io.get()?.state != Thread.State.BLOCKED) {
                    check(System.nanoTime() < deadline) { "the forget neither ran nor waited" }
                    delay(1)
                }
                release.countDown()
                flushing.join()
                forgot.join()

                assertEquals("the forget ran after the write it raced, so the peer stays gone", setOf("other"), record.peers())
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun aForgottenPeersNextAnswerWritesItNoMore() =
        runTest {
            val record = FakeRecord()
            val blocked = HashSet<String>()
            val writer =
                AnsweredInitWriter(
                    backgroundScope,
                    { batch, _ -> record.write(batch) },
                    record::forget,
                    clock = { 1_000L },
                    blocked = { it in blocked },
                )
            writer.record("peer", id(1))
            blocked += "peer"
            writer.forget("peer")
            writer.record("peer", id(2)) // its next init, with [blocked] holding the peer
            writer.flush()
            runCurrent()
            assertTrue("nothing of the peer is pending or stored", writer.pendingCount() == 0 && record.peers().isEmpty())
        }

    @Test
    fun aRestoreKeepsOnlyItsWipedPeersAnswers() =
        runTest {
            val record = FakeRecord()
            record.write(listOf(AnsweredInit("wiped", id(1).toByteArray(), 1_000L), AnsweredInit("removed", id(2).toByteArray(), 1_000L)))
            val writer = AnsweredInitWriter(backgroundScope, { batch, _ -> record.write(batch) }, record::forget, clock = { 1_000L })
            writer.record("other", id(3))
            writer.keepOnly(setOf("wiped")).join()
            writer.flush()
            assertEquals(setOf("wiped"), record.peers())
        }

    private companion object {
        const val AWAIT_S = 10L
    }
}
