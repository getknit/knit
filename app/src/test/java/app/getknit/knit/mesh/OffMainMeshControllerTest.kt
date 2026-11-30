package app.getknit.knit.mesh

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * The mesh's start, stop and restart leave the caller's thread (the main thread, in the app) for one worker, in the
 * order they were asked; everything else still runs where it is called. Restart mesh on the main thread used to close
 * a direct link there, whose BYE Android refused with `NetworkOnMainThreadException` (d2d51d75c).
 */
class OffMainMeshControllerTest {
    /** An executor that only queues, so a test runs what it holds when it chooses. */
    private class Queue : Executor {
        val tasks = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }

        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    /** Records each lifecycle call with the thread it ran on; [onStart] runs inside start, before it returns. */
    private class Recording(
        val onStart: () -> Unit = {},
        val onStop: () -> Unit = {},
        private val fake: FakeMeshController = FakeMeshController(),
    ) : MeshController by fake {
        val calls: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())

        override fun start() {
            calls += "start" to Thread.currentThread().name
            onStart()
            calls += "started" to Thread.currentThread().name
        }

        override fun stop() {
            calls += "stop" to Thread.currentThread().name
            onStop()
        }

        override fun restart() {
            calls += "restart" to Thread.currentThread().name
        }

        override fun heal() {
            calls += "heal" to Thread.currentThread().name
        }

        fun names() = synchronized(calls) { calls.map { it.first } }
    }

    private val worker = OffMainMeshController.newWorker()

    @After
    fun shutDownWorker() {
        worker.shutdownNow()
    }

    @Test
    fun startStopAndRestartReturnBeforeTheMeshRunsThem() {
        val queue = Queue()
        val mesh = Recording()
        val controller = OffMainMeshController(mesh, queue)

        controller.start()
        controller.stop()
        controller.restart()

        assertEquals("nothing ran on the caller's thread", emptyList<String>(), mesh.names())
        queue.runAll()
        assertEquals(listOf("start", "started", "stop", "restart"), mesh.names())
    }

    @Test
    fun everyOtherMemberStillRunsOnTheCallersThread() {
        val queue = Queue()
        val mesh = Recording()
        val controller = OffMainMeshController(mesh, queue)

        controller.heal()

        // Nothing was queued and the queue never ran: heal went straight through, on this thread.
        assertEquals(0, queue.tasks.size)
        assertEquals(listOf("heal" to Thread.currentThread().name), mesh.calls.toList())
    }

    @Test
    fun theAppsWorkerRunsTheCallsInTheOrderAskedOnOneThreadThatIsNotTheCallers() {
        val startEntered = CountDownLatch(1)
        val releaseStart = CountDownLatch(1)
        val stopEntered = CountDownLatch(1)
        // Written on the worker before the drain barrier below, read after it.
        var stopRanDuringStart: Boolean? = null
        val mesh =
            Recording(
                onStart = {
                    startEntered.countDown()
                    releaseStart.await(AWAIT_MS, TimeUnit.MILLISECONDS)
                    // Still inside start, with the stop already asked: give a worker that runs calls side by side a
                    // bounded chance to show it. A slow host can only miss the overlap, never invent one.
                    stopRanDuringStart = stopEntered.await(OVERLAP_WINDOW_MS, TimeUnit.MILLISECONDS)
                },
                onStop = { stopEntered.countDown() },
            )
        val controller = OffMainMeshController(mesh, worker)

        controller.start()
        assertTrue("start reached the worker", startEntered.await(AWAIT_MS, TimeUnit.MILLISECONDS))
        // Asked while start is still running: they wait behind it rather than run beside it.
        controller.stop()
        controller.restart()
        releaseStart.countDown()
        val drained = CountDownLatch(1)
        worker.execute { drained.countDown() }
        assertTrue("the worker drained", drained.await(AWAIT_MS, TimeUnit.MILLISECONDS))

        assertEquals("the stop waited for the start to return", false, stopRanDuringStart)
        // A stop asked during a start runs after that start has returned (#292's stop, start, stop order).
        assertEquals(listOf("start", "started", "stop", "restart"), mesh.names())
        val threads = mesh.calls.map { it.second }.toSet()
        assertEquals("every call on the one worker: ${mesh.calls}", setOf(OffMainMeshController.WORKER_NAME), threads)
        assertTrue("never the caller's thread", Thread.currentThread().name !in threads)
    }

    private companion object {
        // Sized for the one-vCPU CI runner (testing.md, shape 7), as MeshManagerTest's is.
        const val AWAIT_MS = 10_000L

        // How long a held start waits to see a stop arrive beside it; on the serial worker it always runs out.
        const val OVERLAP_WINDOW_MS = 500L
    }
}
