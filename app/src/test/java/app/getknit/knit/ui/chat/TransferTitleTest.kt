package app.getknit.knit.ui.chat

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.message.AppUpdateRecord
import app.getknit.knit.data.message.TransferPhase
import app.getknit.knit.translate.TranslateDirection
import app.getknit.knit.translate.TranslateDirections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** What a transfer is called on its card and in the chat list ([transferTitle]): this phone's own words, never the sender's label. */
@RunWith(AndroidJUnit4::class)
class TransferTitleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun title(
        models: List<Long>? = null,
        app: AppUpdateRecord? = null,
        context: Context = this.context,
    ) = transferTitle(
        context,
        TransferView(
            id = "t1",
            outgoing = false,
            name = SENT_NAME,
            size = 2_000L,
            mime = null,
            phase = TransferPhase.Offered,
            bytes = 0L,
            savedUri = null,
            reason = null,
            interrupted = false,
            models = models,
            app = app,
        ),
    )

    @Test
    fun aFileIsCalledByItsName() {
        assertEquals(SENT_NAME, title())
    }

    @Test
    fun anAppUpdateIsCalledByTheVersionItsCodeNames() {
        assertEquals("Knit 2.14.0-rc.1", title(app = AppUpdateRecord(21_400_201L, sha256 = "")))
        // No version of ours has this code, so none is made up.
        assertEquals("Knit update", title(app = AppUpdateRecord(21_400_501L, sha256 = "")))
    }

    @Test
    fun oneModelIsCalledByItsLanguagesInTheReadersOwn() {
        val pins = listOf(TranslateDirections.EN_ES.pin)
        assertEquals("English → Spanish", title(models = pins))

        val french = Configuration(context.resources.configuration).apply { setLocale(Locale.FRENCH) }
        assertEquals("Anglais → Espagnol", title(models = pins, context = context.createConfigurationContext(french)))
    }

    @Test
    fun severalModelsAreCounted() {
        val pins = listOf(TranslateDirections.EN_ES.pin, TranslateDirections.EN_DE.pin)
        assertEquals("2 translation models", title(models = pins))
    }

    /** Naming the one this phone knows would leave the other out of what is being offered. */
    @Test
    fun aModelThisPhoneDoesNotKnowIsCountedAndTheKnownOneNotNamed() {
        assertNull("the fixture pins no model", TranslateDirection.ofPin(UNKNOWN_PIN))
        assertEquals("1 translation model", title(models = listOf(UNKNOWN_PIN)))
        assertEquals("2 translation models", title(models = listOf(TranslateDirections.EN_ES.pin, UNKNOWN_PIN)))
    }

    private companion object {
        const val SENT_NAME = "what the sender called it"

        /** Pins are unsigned 32-bit, so this is past every one. */
        const val UNKNOWN_PIN = 1L shl 32
    }
}
