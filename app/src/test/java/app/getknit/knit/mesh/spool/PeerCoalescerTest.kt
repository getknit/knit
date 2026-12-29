package app.getknit.knit.mesh.spool

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** [PeerCoalescer]: one drain job at a time, the batch taken whole, and a cancelled job never holding up the next. */
@OptIn(ExperimentalCoroutinesApi::class)
class PeerCoalescerTest {
    @Test
    fun `offers while the lock is held drain once, as one batch`() =
        runTest {
            val lock = Mutex()
            val drained = mutableListOf<Set<String>>()
            val coalescer = PeerCoalescer(lock) { drained += it }
            lock.lock()
            repeat(100) { coalescer.offer(if (it % 2 == 0) "bob" else "carol", backgroundScope) }
            runCurrent()
            assertEquals(1, coalescer.launches())
            lock.unlock()
            runCurrent()
            assertEquals(listOf(setOf("bob", "carol")), drained)
        }

    @Test
    fun `a drain cancelled before it took its batch leaves the next offer free to drain it`() =
        runTest {
            val lock = Mutex()
            val drained = mutableListOf<Set<String>>()
            val coalescer = PeerCoalescer(lock) { drained += it }
            lock.lock()
            val first = CoroutineScope(backgroundScope.coroutineContext + Job())
            coalescer.offer("bob", first)
            runCurrent()
            first.cancel()
            runCurrent()
            lock.unlock()
            val second = CoroutineScope(backgroundScope.coroutineContext + Job())
            coalescer.offer("carol", second)
            runCurrent()
            assertEquals("the stopped job's peer is drained with the new one", listOf(setOf("bob", "carol")), drained)
        }
}
