package app.getknit.knit.mesh

import androidx.annotation.AnyThread
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The [MeshController] the app binds: [start], [stop] and [restart] run on [worker], one at a time and in the order
 * they were asked, and every other member goes straight to [mesh] on the caller's thread.
 *
 * Their callers are on the main thread (the service's start, pause, resume and `onDestroy`, Diagnostics' Restart mesh),
 * and the work behind them blocks and touches the network: Bluetooth's stop waits out a bring-up in flight and closes
 * its sockets, and a direct link's close sends its BYE. Android answers a datagram sent on the main thread with
 * `NetworkOnMainThreadException`: Restart mesh with a direct link up closed the app from 2.11.0 to 2.13.0-alpha.1
 * (d2d51d75c). Every transport's [MeshTransport.start] and [MeshTransport.stop] therefore runs here, never on main.
 *
 * One serial worker keeps the calls in the order the service made them, so a pause's stop never lands after the
 * resume's start that followed it, and a restart never interleaves with either. A throw on the worker is still the
 * uncaught crash it was on the main thread. [MeshManager] itself stays synchronous for the mesh lab and its tests.
 */
class OffMainMeshController(
    private val mesh: MeshController,
    private val worker: Executor,
) : MeshController by mesh {
    @AnyThread
    override fun start() = worker.execute(mesh::start)

    @AnyThread
    override fun stop() = worker.execute(mesh::stop)

    @AnyThread
    override fun restart() = worker.execute(mesh::restart)

    companion object {
        /** The thread the mesh's lifecycle runs on, named for a thread dump. */
        const val WORKER_NAME = "knit-mesh-lifecycle"

        /** One thread, so the calls run one at a time in the order asked. The app's lives as long as its process. */
        fun newWorker(): ExecutorService = Executors.newSingleThreadExecutor { task -> Thread(task, WORKER_NAME).apply { isDaemon = true } }
    }
}
