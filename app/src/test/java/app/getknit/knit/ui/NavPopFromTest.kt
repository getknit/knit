package app.getknit.knit.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.contacts.ContactRemovals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * A screen's Back pops only its own entry (GitHub #55). The screen leaving stays drawn and tappable through its exit
 * transition, so a second tap there must not pop the chat list under it, while a tap on a screen still arriving must
 * still leave. Removing a contact ([leaveRemoved]) also closes the DM it deleted, wherever that is on the stack, and
 * [LeaveRemovedContacts] does it from the app root once the removal is done, whether or not the profile is still open
 * (#415).
 * Opening a screen ([navigateFrom]) is held to the same check: a second tap before the chat is drawn over the picker or
 * the list, or an event that lands after the user left, must not open a chat again (#416).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NavPopFromTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private lateinit var nav: NavHostController
    private val entries = mutableMapOf<String, NavBackStackEntry>()
    private val removals = ContactRemovals()

    private fun setHost() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            nav = rememberNavController()
            LeaveRemovedContacts(nav, removals)
            NavHost(
                navController = nav,
                startDestination = LIST,
                enterTransition = { fadeIn(tween(TRANSITION_MS)) },
                exitTransition = { fadeOut(tween(TRANSITION_MS)) },
                popEnterTransition = { fadeIn(tween(TRANSITION_MS)) },
                popExitTransition = { fadeOut(tween(TRANSITION_MS)) },
            ) {
                composable(LIST) { entry ->
                    Text("row", Modifier.testTag(ROW).clickable { nav.navigateFrom(entry, Routes.chat(PEER)) })
                }
                // The new-chat picker's shape: what it opens replaces it.
                composable(Routes.CONTACTS) { entry ->
                    entries[Routes.CONTACTS] = entry
                    Text("start chat", Modifier.testTag(START_CHAT).clickable { startChat(entry) })
                }
                for (route in listOf(CHAT, SETTINGS)) {
                    composable(route) { entry ->
                        entries[route] = entry
                        Text("back", Modifier.testTag("back-$route").clickable { nav.popFrom(entry) })
                    }
                }
                for (route in listOf(Routes.CHAT, Routes.MESSAGE_DETAILS, Routes.PROFILE_DETAILS)) {
                    // The app's own arguments: which chat a pop takes, and whose profile is on top, depend on them.
                    val arguments =
                        when (route) {
                            Routes.CHAT -> Routes.chatArguments
                            Routes.PROFILE_DETAILS -> Routes.profileDetailsArguments
                            else -> emptyList()
                        }
                    composable(route, arguments = arguments) { entry ->
                        entries[route] = entry
                        Text(route)
                    }
                }
            }
        }
        settle()
    }

    private fun startChat(picker: NavBackStackEntry) =
        nav.navigateFrom(picker, Routes.chat(PEER)) { popUpTo(Routes.CONTACTS) { inclusive = true } }

    private fun settle() = compose.mainClock.advanceTimeBy(TRANSITION_MS * 3L)

    private fun routes() = nav.currentBackStack.value.mapNotNull { it.destination.route }

    @Test
    fun aSecondBackTapOnTheLeavingScreenKeepsTheList() {
        setHost()
        compose.runOnUiThread { nav.navigate(CHAT) }
        settle()

        compose.onNodeWithTag("back-$CHAT").performClick()
        compose.mainClock.advanceTimeBy(TRANSITION_MS / 6L)
        compose.onNodeWithTag("back-$CHAT").performClick()
        settle()

        assertEquals(listOf(LIST), routes())
    }

    @Test
    fun backDuringTheEnterTransitionStillLeaves() {
        setHost()
        compose.runOnUiThread { nav.navigate(CHAT) }
        compose.mainClock.advanceTimeBy(TRANSITION_MS / 6L)

        compose.onNodeWithTag("back-$CHAT").performClick()
        settle()

        assertEquals(listOf(LIST), routes())
    }

    @Test
    fun aLateEventFromALeftScreenDoesNotPopTheScreenUnderIt() {
        setHost()
        compose.runOnUiThread { nav.navigate(CHAT) }
        settle()
        compose.runOnUiThread { nav.navigate(SETTINGS) }
        settle()
        val settings = entries.getValue(SETTINGS)

        // The user leaves Settings; its saved event then lands and asks to pop it again.
        compose.runOnUiThread {
            nav.popFrom(settings)
            nav.popFrom(settings)
        }
        settle()

        assertEquals(listOf(LIST, CHAT), routes())
    }

    @Test
    fun aSecondTapOnStartChatOpensTheChatOnce() {
        setHost()
        compose.runOnUiThread { nav.navigate(Routes.CONTACTS) }
        settle()

        compose.onNodeWithTag(START_CHAT).performClick()
        compose.onNodeWithTag(START_CHAT).performClick()
        settle()

        assertEquals(listOf(LIST, Routes.CHAT), routes())
    }

    @Test
    fun aSecondTapOnARowOpensItsChatOnce() {
        setHost()

        compose.onNodeWithTag(ROW).performClick()
        compose.onNodeWithTag(ROW).performClick()
        settle()

        assertEquals(listOf(LIST, Routes.CHAT), routes())
    }

    @Test
    fun aGroupCreatedAfterThePickerWasLeftOpensNothing() {
        setHost()
        compose.runOnUiThread { nav.navigate(Routes.CONTACTS) }
        settle()
        val picker = entries.getValue(Routes.CONTACTS)

        compose.runOnUiThread {
            nav.popFrom(picker)
            startChat(picker)
        }
        settle()

        assertEquals(listOf(LIST), routes())
    }

    /** Opens [steps] one after another over the list, the last of them the profile of [PEER]. */
    private fun openProfileOver(vararg steps: String): NavBackStackEntry = openOver(*steps, Routes.profileDetails(PEER))

    /** Opens [steps] one after another over the list; returns the last profile among them. */
    private fun openOver(vararg steps: String): NavBackStackEntry {
        setHost()
        for (step in steps) {
            compose.runOnUiThread { nav.navigate(step) }
            settle()
        }
        return entries.getValue(Routes.PROFILE_DETAILS)
    }

    @Test
    fun removingAContactClosesTheirDeletedDmToo() {
        openProfileOver(Routes.chat(PEER))

        compose.runOnUiThread { nav.leaveRemoved(PEER) }
        settle()

        assertEquals(listOf(LIST), routes())
    }

    @Test
    fun theirDmClosesFromUnderAMessagesDetailsToo() {
        openProfileOver(Routes.chat(PEER), Routes.messageDetails("m1"))

        compose.runOnUiThread { nav.leaveRemoved(PEER) }
        settle()

        assertEquals(listOf(LIST), routes())
    }

    @Test
    fun theirDmClosesFromUnderAnotherChatToo() {
        openProfileOver(Routes.chat(PEER), Routes.chat(GROUP))

        compose.runOnUiThread { nav.leaveRemoved(PEER) }
        settle()

        assertEquals(listOf(LIST), routes())
    }

    @Test
    fun everyCopyOfTheirDmCloses() {
        openProfileOver(Routes.chat(PEER, "m1"), Routes.messageDetails("m1"), Routes.chat(PEER))

        compose.runOnUiThread { nav.leaveRemoved(PEER) }
        settle()

        assertEquals(listOf(LIST), routes())
    }

    @Test
    fun removingAContactFromAnotherThreadReturnsToIt() {
        openProfileOver(Routes.chat(GROUP))

        compose.runOnUiThread { nav.leaveRemoved(PEER) }
        settle()

        assertEquals(listOf(LIST, Routes.CHAT), routes())
    }

    @Test
    fun aRemovalThatLandsAfterBackStillClosesTheDeletedDm() {
        val profile = openProfileOver(Routes.chat(PEER))

        compose.runOnUiThread {
            nav.popFrom(profile)
            nav.leaveRemoved(PEER)
        }
        settle()

        assertEquals(listOf(LIST), routes())
    }

    @Test
    fun aRemovalThatLandsAfterBackLeavesAnyOtherScreenAlone() {
        val profile = openProfileOver(Routes.chat(GROUP))

        compose.runOnUiThread {
            nav.popFrom(profile)
            nav.leaveRemoved(PEER)
        }
        settle()

        assertEquals(listOf(LIST, Routes.CHAT), routes())
    }

    @Test
    fun anotherPersonsProfileOnTopStays() {
        openOver(Routes.chat(GROUP), Routes.profileDetails(OTHER))

        compose.runOnUiThread { nav.leaveRemoved(PEER) }
        settle()

        assertEquals(listOf(LIST, Routes.CHAT, Routes.PROFILE_DETAILS), routes())
    }

    @Test
    fun aScreenOpenedOverTheirProfileStays() {
        openOver(Routes.chat(GROUP), Routes.profileDetails(PEER), SETTINGS)

        compose.runOnUiThread { nav.leaveRemoved(PEER) }
        settle()

        assertEquals(listOf(LIST, Routes.CHAT, Routes.PROFILE_DETAILS, SETTINGS), routes())
    }

    // --- From the app root, once the removal is done (#415) ---

    @Test
    fun aRemovalDoneWhileTheProfileIsOpenClosesItAndTheirDm() {
        openProfileOver(Routes.chat(PEER))

        removals.offer(PEER)
        settle()

        assertEquals(listOf(LIST), routes())
        assertEquals(emptySet<String>(), removals.pending.value)
    }

    @Test
    fun aRemovalDoneAfterBackStillClosesTheDmTheUserWentBackTo() {
        val profile = openProfileOver(Routes.chat(PEER))
        compose.runOnUiThread { nav.popFrom(profile) }
        settle()

        removals.offer(PEER)
        settle()

        assertEquals(listOf(LIST), routes())
    }

    @Test
    fun aRemovalDoneAfterBackLeavesAnyOtherScreenAlone() {
        val profile = openProfileOver(Routes.chat(GROUP))
        compose.runOnUiThread { nav.popFrom(profile) }
        settle()

        removals.offer(PEER)
        settle()

        assertEquals(listOf(LIST, Routes.CHAT), routes())
        assertEquals(emptySet<String>(), removals.pending.value)
    }

    @Test
    fun aRemovalRecordedBeforeTheAppIsDrawnIsReadOnTheFirstDraw() {
        removals.offer(PEER)

        setHost()

        assertEquals(emptySet<String>(), removals.pending.value)
    }

    private companion object {
        const val PEER = "peer1"
        const val OTHER = "peer2"
        const val GROUP = "g-1"
        const val LIST = "list"
        const val CHAT = "chat"
        const val SETTINGS = "settings"
        const val ROW = "row"
        const val START_CHAT = "start-chat"
        const val TRANSITION_MS = 300
    }
}
