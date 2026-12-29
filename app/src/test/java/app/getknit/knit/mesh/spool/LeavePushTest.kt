package app.getknit.knit.mesh.spool

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/** A detached leave push's pins ([LeavePush], [firstWithin]): taken only when the push can run, and always given back. */
@OptIn(ExperimentalCoroutinesApi::class)
class LeavePushTest {
    private val pins = ConcurrentHashMap<String, Int>()

    private fun push(body: suspend () -> Boolean) = LeavePush(listOf("s1"), pins, body)

    @Test
    fun `a push that lands gives its pin back`() =
        runTest {
            val held = CompletableDeferred<Unit>()
            val host = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
            val took = async { firstWithin(host, 5_000, listOf(push { held.await().let { true } })) }
            testScheduler.runCurrent()
            assertEquals("pinned while it runs", mapOf("s1" to 1), pins.toMap())
            held.complete(Unit)
            advanceUntilIdle()
            assertTrue(took.await())
            assertTrue("given back", pins.isEmpty())
            host.cancel()
        }

    @Test
    fun `a push that throws gives its pin back and ends no other`() =
        runTest {
            val host = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
            val took = async { firstWithin(host, 5_000, listOf(push { error("refused") }, push { true })) }
            advanceUntilIdle()
            assertTrue("the other push landed", took.await())
            assertTrue(pins.isEmpty())
            host.cancel()
        }

    @Test
    fun `a session already cancelled takes no pin and pushes nothing`() =
        runTest {
            val host = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
            host.cancel()
            var ran = false
            assertFalse(firstWithin(host, 5_000, listOf(push { true.also { ran = true } })))
            assertTrue(pins.isEmpty())
            assertFalse(ran)
            assertFalse("no session", firstWithin(null, 5_000, listOf(push { true })))
            assertTrue(pins.isEmpty())
        }

    @Test
    fun `a session cancelled before its pushes start still gives their pins back`() =
        runTest {
            val host = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
            // Undispatched: the call pins and queues its launch, and nothing has run yet when the session goes.
            val took =
                async(
                    start = CoroutineStart.UNDISPATCHED,
                ) { firstWithin(host, 5_000, listOf(push { CompletableDeferred<Boolean>().await() })) }
            assertEquals("pinned at the call", mapOf("s1" to 1), pins.toMap())
            host.cancel()
            advanceUntilIdle()
            assertFalse(took.await())
            assertTrue("a push cancelled before it ran gives its pin back", pins.isEmpty())
        }
}
