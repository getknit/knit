package app.getknit.knit.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The tap on a received file (ADR 2026-09.7ad3): nothing on the device can look inside an archive or an executable,
 * so one is never opened and is saved only after the recipient's word; everything else opens. The chat's bubble and
 * the Files tab both go through [FileOpener], so this is the one place the rule is held.
 */
class FileOpenerTest {
    private val opened = mutableListOf<PendingSave>()
    private val saved = mutableListOf<PendingSave>()
    private val opener = FileOpener(onOpen = { opened += it }, startSave = { saved += it })

    @Test
    fun aRiskyFileIsAskedAboutAndNeverOpened() {
        val archive = PendingSave(hash = "h1", key = "k", name = "photos.zip", mime = "application/zip")

        opener.open(archive)

        assertEquals("the recipient is asked about the archive", archive, opener.risky)
        assertEquals("an archive is never opened", emptyList<PendingSave>(), opened)
        assertEquals("nothing is saved before the recipient answers", emptyList<PendingSave>(), saved)
    }

    /** An APK is caught by its type alone, whatever its name says: the sender chose both. */
    @Test
    fun aPackageUnderAnInnocentNameIsStillAskedAbout() {
        val apk = PendingSave(hash = "h2", key = "k", name = "holiday.jpg", mime = "application/vnd.android.package-archive")

        opener.open(apk)

        assertEquals(apk, opener.risky)
        assertEquals(emptyList<PendingSave>(), opened)
    }

    @Test
    fun decliningARiskyFileSavesNothingAndClearsTheQuestion() {
        opener.open(PendingSave(hash = "h3", key = "k", name = "setup.exe", mime = null))

        opener.answerRisky(save = false)

        assertNull("the question is gone once answered", opener.risky)
        assertEquals("a declined file is never saved", emptyList<PendingSave>(), saved)
        assertEquals("nor opened", emptyList<PendingSave>(), opened)
    }

    @Test
    fun acceptingARiskyFileSavesItOnceAndStillNeverOpensIt() {
        val script = PendingSave(hash = "h4", key = "k", name = "run.bat", mime = "text/plain")
        opener.open(script)

        opener.answerRisky(save = true)
        // A second answer to a question already answered (a double tap on the dialog) saves nothing more.
        opener.answerRisky(save = true)

        assertEquals("saved through the picker exactly once", listOf(script), saved)
        assertNull(opener.risky)
        assertEquals("a risky file is only ever saved, never opened", emptyList<PendingSave>(), opened)
    }

    @Test
    fun anOrdinaryFileOpensWithoutAQuestion() {
        val pdf = PendingSave(hash = "h5", key = "k", name = "ticket.pdf", mime = "application/pdf")

        opener.open(pdf)

        assertEquals(listOf(pdf), opened)
        assertNull("nothing is asked about a file the device can read", opener.risky)
        assertEquals("opening goes through onOpen, never straight to the picker", emptyList<PendingSave>(), saved)
    }
}
