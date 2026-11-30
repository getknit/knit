package app.getknit.knit.di

import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.identity.Identity
import app.getknit.knit.mesh.MeshController
import app.getknit.knit.mesh.MeshManager
import app.getknit.knit.mesh.OffMainMeshController
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.koin.core.KoinApplication
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * The `MeshController` the app resolves runs the mesh's restart and stop on its lifecycle worker, never on the caller's
 * thread (ADR 2026-11.tmkt). Restart mesh and the service call it on the main thread, where a direct link's BYE was a
 * `NetworkOnMainThreadException` (d2d51d75c). Every other suite builds its own controller, so a binding that went back
 * to the bare manager would leave them green: this resolves the production definition.
 */
class MeshControllerWiringTest {
    private val manager = mockk<MeshManager>(relaxed = true)
    private val scope = CoroutineScope(Job())
    private val app: KoinApplication =
        koinApplication {
            allowOverride(true)
            modules(
                meshModule,
                module {
                    single<CoroutineScope> { scope }
                    single { mockk<SettingsStore>(relaxed = true) }
                    single { mockk<Identity>(relaxed = true) }
                    single { mockk<IdentityKeyStore>(relaxed = true) }
                    single { manager }
                },
            )
        }

    @After
    fun tearDown() {
        app.close()
        scope.coroutineContext[Job]?.cancel()
    }

    @Test
    fun theAppsRestartRunsOnTheLifecycleWorkerNotTheCaller() {
        val ran = CompletableFuture<String>()
        every { manager.restart() } answers { ran.complete(Thread.currentThread().name) }

        app.koin.get<MeshController>().restart()

        assertEquals(OffMainMeshController.WORKER_NAME, ran.get(AWAIT_MS, TimeUnit.MILLISECONDS))
    }

    @Test
    fun theAppsStopRunsOnTheLifecycleWorkerNotTheCaller() {
        val ran = CompletableFuture<String>()
        every { manager.stop() } answers { ran.complete(Thread.currentThread().name) }

        app.koin.get<MeshController>().stop()

        assertEquals(OffMainMeshController.WORKER_NAME, ran.get(AWAIT_MS, TimeUnit.MILLISECONDS))
    }

    private companion object {
        // Sized for the one-vCPU CI runner (testing.md, shape 7).
        const val AWAIT_MS = 10_000L
    }
}
