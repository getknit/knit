package app.getknit.knit.ui.components

import android.app.Application
import android.content.Intent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.R
import app.getknit.knit.ui.addcontact.AddContactEvent
import app.getknit.knit.ui.addcontact.AddContactEventsEffect
import app.getknit.knit.ui.relay.InternetRelayEvent
import app.getknit.knit.ui.relay.RelayEventsEffect
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * The two screens whose view model sends messages and actions down one flow: an action is answered while a message is
 * still up, however many came first (#419). No `SnackbarHost` is drawn, so a message shown here never goes by itself and
 * anything that waits for it waits for good. The flows hold one event, as the view models' do.
 */
@RunWith(AndroidJUnit4::class)
class SnackbarEventsTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val snackbar = SnackbarHostState()
    private val showing get() = snackbar.currentSnackbarData?.visuals?.message

    private val addContact = MutableSharedFlow<AddContactEvent>(extraBufferCapacity = 1)
    private val relays = MutableSharedFlow<InternetRelayEvent>(extraBufferCapacity = 1)
    private val imported = mutableListOf<String>()

    private fun collecting(effect: @Composable () -> Unit) {
        compose.setContent { effect() }
        compose.waitForIdle()
    }

    private fun <T> MutableSharedFlow<T>.send(vararg events: T) =
        events.forEach { event ->
            tryEmit(event)
            compose.waitForIdle()
        }

    private fun sharedText() =
        shadowOf(app)
            .nextStartedActivity
            ?.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            ?.getStringExtra(Intent.EXTRA_TEXT)

    @Test
    fun anImportOpensTheProfileWhileMessagesAreUp() {
        collecting { AddContactEventsEffect(addContact, snackbar, onImported = { imported += it }) }

        addContact.send(AddContactEvent.Self, AddContactEvent.Invalid, AddContactEvent.Imported("bob"))

        assertEquals(listOf("bob"), imported)
    }

    @Test
    fun aContactLinkIsSharedWhileMessagesAreUp() {
        collecting { AddContactEventsEffect(addContact, snackbar, onImported = {}) }

        addContact.send(AddContactEvent.Self, AddContactEvent.Invalid, AddContactEvent.ShareLink(LINK))

        assertEquals(app.getString(R.string.contact_link_share_text).format(LINK), sharedText())
    }

    @Test
    fun aRelayInviteIsSharedWhileMessagesAreUp() {
        collecting { RelayEventsEffect(relays, snackbar) }

        relays.send(
            InternetRelayEvent.InviteApplied("one.example"),
            InternetRelayEvent.InviteApplied("two.example"),
            InternetRelayEvent.ShareInvite(LINK),
        )

        assertEquals(app.getString(R.string.relays_invite_share_text).format(LINK), sharedText())
    }

    /** Taps that fail one after another say so once each, the newest at once, and leave no queue to sit through. */
    @Test
    fun theNewestMessageReplacesTheOneShowing() {
        collecting { AddContactEventsEffect(addContact, snackbar, onImported = {}) }

        addContact.send(AddContactEvent.Self)
        assertEquals(app.getString(R.string.verify_self), showing)

        addContact.send(AddContactEvent.Self, AddContactEvent.Invalid)
        assertEquals(app.getString(R.string.add_contact_invalid), showing)

        compose.runOnIdle { snackbar.currentSnackbarData?.dismiss() }
        compose.waitForIdle()
        assertNull(showing)
    }

    private companion object {
        const val LINK = "https://example.org/link"
    }
}
