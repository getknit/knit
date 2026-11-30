package app.getknit.knit.update

import android.app.Application
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.message.AppUpdateRecord
import app.getknit.knit.mesh.protocol.FrameId
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.nio.file.Files
import java.security.MessageDigest

/**
 * The last step of a peer update (ADR 2026-11.29m7): [UpdateInstaller] hands a staged APK to the platform only with the
 * person's "Install unknown apps" grant, only while it is still there, only when the archive is still a newer build
 * of this package from this install's signers, and only when the bytes it writes into the session are still the bytes
 * the transfer pinned. A file swapped after the transfer's check is abandoned, never committed. Robolectric's
 * `PackageInstaller` takes the session; this phone's own build and the archive parser are stood in for.
 */
@RunWith(AndroidJUnit4::class)
class UpdateInstallerTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val root = Files.createTempDirectory("update-installer").toFile()
    private val staging = UpdateStaging(root)
    private val build = mockk<AndroidAppBuild>()
    private val installer = UpdateInstaller(app, staging, build)

    private val bytes = ByteArray(8192) { (it * 13 + 5).toByte() }
    private val id = FrameId.new()
    private val record = AppUpdateRecord(versionCode = NEWER, sha256 = hexSha256(bytes), requestId = FrameId.new())

    @Before
    fun setUp() {
        coEvery { build.local() } returns LocalBuild(INSTALLED, canServe = false, canInstall = true)
        coEvery { build.signers() } returns setOf(SIGNER)
        every { build.inspect(any()) } returns ArchiveFacts(app.packageName, NEWER, NEWER_NAME, setOf(SIGNER))
        grant(true)
    }

    @After
    fun tearDown() {
        // The shadow keeps the grant in a static: put it back for whichever class runs next in this fork.
        grant(false)
        root.deleteRecursively()
    }

    /** The neighbour of every refusal below: the pinned bytes of a newer build are committed, and the session recorded. */
    @Test
    fun thePinnedBytesOfANewerBuildAreCommittedAndTheSessionRecorded() =
        runTest {
            stage(bytes)

            assertEquals(InstallState.Installing, installer.install(id, record))

            val session = sessions().single()
            val pending = requireNotNull(staging.readPending()) { "a committed session leaves its pending install" }
            assertEquals("the receiver acts on this session alone", session.sessionId, pending.sessionId)
            assertEquals(id, pending.transferId)
            assertEquals(app.packageName, session.appPackageName)
            assertEquals(InstallState.Installing, installer.states.value[id])
        }

    @Test
    fun withoutTheInstallGrantNothingIsWrittenAndTheStageIsKept() =
        runTest {
            grant(false)
            stage(bytes)

            assertEquals(InstallState.NeedsGrant, installer.install(id, record))

            assertEquals("no session is opened", emptyList<PackageInstaller.SessionInfo>(), sessions())
            assertNotNull("the update waits for the grant", staging.stagedApk(id))
        }

    @Test
    fun anUpdateNoLongerStagedIsGone() =
        runTest {
            assertEquals(InstallState.Gone, installer.install(id, record))
            assertEquals(emptyList<PackageInstaller.SessionInfo>(), sessions())
        }

    @Test
    fun aBuildThatMayNotTakeUpdatesNeverOpensASession() =
        runTest {
            coEvery { build.local() } returns LocalBuild(INSTALLED, canServe = false, canInstall = false)
            stage(bytes)

            assertEquals(InstallState.Failed, installer.install(id, record))
            assertEquals(emptyList<PackageInstaller.SessionInfo>(), sessions())
        }

    /** The archive is read again at install: one that no longer passes (here, another signer) is discarded, not installed. */
    @Test
    fun anArchiveRefusedAtInstallIsDiscardedAndNeverWritten() =
        runTest {
            every { build.inspect(any()) } returns ArchiveFacts(app.packageName, NEWER, NEWER_NAME, setOf("someone-else"))
            stage(bytes)

            assertEquals(InstallState.Failed, installer.install(id, record))

            assertEquals(emptyList<PackageInstaller.SessionInfo>(), sessions())
            assertNull("a refused archive does not stay staged", staging.stagedApk(id))
        }

    /**
     * The staged file changed after the transfer checked it: the session is written from it and hashed as it goes, and
     * bytes that are no longer the pinned ones are abandoned, never committed, with no pending install left for the
     * status receiver to act on.
     */
    @Test
    fun bytesThatNoLongerMatchThePinAreAbandonedNeverCommitted() =
        runTest {
            val swapped = bytes.copyOf().also { it[100] = (it[100] + 1).toByte() }
            stage(swapped)

            assertEquals(InstallState.Failed, installer.install(id, record))

            assertEquals("the session is abandoned", emptyList<PackageInstaller.SessionInfo>(), sessions())
            assertNull("no pending install for the receiver to act on", staging.readPending())
        }

    private fun stage(content: ByteArray) {
        val apk = checkNotNull(staging.incomingApk(id)).apply { parentFile!!.mkdirs() }
        apk.writeBytes(content)
        check(staging.markCommitted(id))
    }

    private fun sessions(): List<PackageInstaller.SessionInfo> = app.packageManager.packageInstaller.allSessions

    private fun grant(allowed: Boolean) = shadowOf(app.packageManager).setCanRequestPackageInstalls(allowed)

    private companion object {
        const val SIGNER = "c0ffee"
        const val NEWER_NAME = "2.14.0"
        val NEWER: Long = checkNotNull(VersionNames.codeOf(NEWER_NAME))
        val INSTALLED =
            AppBuild(
                versionCode = checkNotNull(VersionNames.codeOf("2.13.0")),
                versionName = "2.13.0",
                certPin = 1L,
                size = 1L,
                minSdk = 29,
                slim = false,
            )

        fun hexSha256(bytes: ByteArray): String = AppUpdateRecord.hexOf(MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}
