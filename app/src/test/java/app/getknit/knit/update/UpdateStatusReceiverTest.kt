package app.getknit.knit.update

import android.app.Application
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.mesh.protocol.FrameId
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.Shadows.shadowOf
import java.nio.file.Files

/**
 * What [UpdateStatusReceiver] does with an install session's status (ADR 2026-11.29m7). A pending status carries an
 * intent for Knit to launch, and Knit launches it as itself: launched as written, a forged one would open Knit's
 * unexported screens, or carry Knit's FileProvider grants, to whoever wrote it. So only the installer's own confirm
 * screen is ever started, and only with every URI grant, the selector and the clip data stripped. The policy's verdict
 * alone is `UpdateStagingTest`'s; this drives the receiver over a Koin graph of a real staging and a mock installer
 * and reads what reached `startActivity`.
 */
@RunWith(AndroidJUnit4::class)
class UpdateStatusReceiverTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val root = Files.createTempDirectory("update-status").toFile()
    private val staging = UpdateStaging(root)
    private val installer = mockk<UpdateInstaller>(relaxed = true)
    private val transferId = FrameId.new()

    @Before
    fun setUp() {
        startKoin {
            modules(
                module {
                    single { staging }
                    single { installer }
                },
            )
        }
        staging.writePending(transferId, VERSION, SESSION)
    }

    @After
    fun tearDown() {
        stopKoin()
        root.deleteRecursively()
    }

    @Test
    fun theInstallersConfirmScreenIsStartedWithEveryGrantSelectorAndClipStripped() {
        val forged =
            installerConfirm().apply {
                addFlags(GRANTS)
                data = Uri.parse("content://app.getknit.knit.files/secret")
                selector = Intent(Intent.ACTION_VIEW).setClassName(app.packageName, "app.getknit.knit.MainActivity")
                clipData = ClipData.newRawUri("grant", Uri.parse("content://app.getknit.knit.files/other"))
            }

        receive(PackageInstaller.STATUS_PENDING_USER_ACTION, SESSION, forged)

        val started = shadowOf(app).nextStartedActivity
        assertNotNull("the installer's own confirmation is shown", started)
        assertEquals(InstallStatusPolicy.CONFIRM_INSTALL, started.action)
        assertEquals(INSTALLER, started.component)
        assertEquals("no URI grant survives: ${Integer.toHexString(started.flags)}", 0, started.flags and GRANTS)
        assertEquals("it opens in a task of its own", Intent.FLAG_ACTIVITY_NEW_TASK, started.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertNull("no selector may swap another screen in", started.selector)
        assertNull("no clip data may carry a grant", started.clipData)
    }

    @Test
    fun aConfirmIntentNamingOneOfKnitsOwnScreensIsNeverStarted() {
        val forged = Intent(InstallStatusPolicy.CONFIRM_INSTALL).setClassName(app.packageName, "app.getknit.knit.MainActivity")

        receive(PackageInstaller.STATUS_PENDING_USER_ACTION, SESSION, forged)

        assertNull("Knit never launches its own screen for a status", shadowOf(app).nextStartedActivity)
    }

    /** Any other intent than the installer's confirmation is no confirmation: the install is given up, nothing shown. */
    @Test
    fun aPendingStatusCarryingAnyOtherIntentEndsTheInstallAndStartsNothing() {
        val forged = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addFlags(GRANTS)

        receive(PackageInstaller.STATUS_PENDING_USER_ACTION, SESSION, forged)

        assertNull(shadowOf(app).nextStartedActivity)
        verify(exactly = 1) { installer.onFailed(transferId) }
    }

    @Test
    fun aStatusForASessionKnitDidNotStartIsIgnored() {
        receive(PackageInstaller.STATUS_PENDING_USER_ACTION, SESSION + 1, installerConfirm())
        receive(PackageInstaller.STATUS_FAILURE, SESSION + 1, null)

        assertNull("a stranger's session shows nothing", shadowOf(app).nextStartedActivity)
        verify(exactly = 0) { installer.onFailed(any()) }
    }

    @Test
    fun aFailedInstallOfOurSessionClearsItsUpdate() {
        receive(PackageInstaller.STATUS_FAILURE_ABORTED, SESSION, null)

        verify(exactly = 1) { installer.onFailed(transferId) }
        assertNull(shadowOf(app).nextStartedActivity)
    }

    private fun installerConfirm() = Intent(InstallStatusPolicy.CONFIRM_INSTALL).setComponent(INSTALLER)

    private fun receive(
        status: Int,
        session: Int,
        confirm: Intent?,
    ) {
        val intent =
            Intent()
                .putExtra(PackageInstaller.EXTRA_STATUS, status)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, session)
        if (confirm != null) intent.putExtra(Intent.EXTRA_INTENT, confirm)
        UpdateStatusReceiver().onReceive(app, intent)
    }

    private companion object {
        const val SESSION = 42
        const val VERSION = 21_400_900L
        val INSTALLER = ComponentName("com.google.android.packageinstaller", "com.android.packageinstaller.InstallStart")
        const val GRANTS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
    }
}
