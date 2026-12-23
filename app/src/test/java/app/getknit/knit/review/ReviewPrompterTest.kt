package app.getknit.knit.review

import android.content.Context
import android.content.pm.InstallSourceInfo
import android.content.pm.PackageManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.settings.ReviewPromptStore
import app.getknit.knit.identity.Identity
import app.getknit.knit.ui.PLAY_LISTING_URL
import app.getknit.knit.ui.REPO_URL
import app.getknit.knit.ui.review.ReviewPromptInbox
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/**
 * What the prompter does around [ReviewPromptPolicy] (the gates themselves are `ReviewPromptPolicyTest`'s): it starts the
 * engagement clock, records an attempt before showing it, asks once in a process, and picks where a rating goes.
 */
@RunWith(AndroidJUnit4::class) // the installer read branches on the platform version
class ReviewPrompterTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val messages = mockk<MessageRepository>()
    private val identity = mockk<Identity> { coEvery { nodeId() } returns ME }
    private val packages = mockk<PackageManager>()
    private val context =
        mockk<Context> {
            every { packageName } returns PACKAGE
            every { packageManager } returns packages
        }
    private val inbox = ReviewPromptInbox()

    private fun TestScope.newStore() =
        ReviewPromptStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "settings.preferences_pb") })

    private fun prompter(
        store: ReviewPromptStore,
        inbox: ReviewPromptInbox = this.inbox,
    ) = ReviewPrompter(context, store, messages, identity, inbox)

    private fun counts(
        fromPeers: Int,
        sent: Int,
    ) {
        coEvery { messages.countFromOthers(ME) } returns fromPeers
        coEvery { messages.countMine(ME) } returns sent
    }

    private fun engagedCounts() = counts(ReviewPromptPolicy.MIN_PEER_MESSAGES, ReviewPromptPolicy.MIN_SENT_MESSAGES)

    private fun twoDaysAgo() = System.currentTimeMillis() - 2 * ReviewPromptPolicy.MIN_ENGAGEMENT_AGE_MS

    @Test
    fun theFirstPeerMessageOnlyStartsTheClock() =
        runTest {
            val store = newStore()
            val prompter = prompter(store)
            counts(fromPeers = 0, sent = 5)
            prompter.maybePrompt()
            assertEquals("nobody has written yet", 0L, store.engagementStartedAt.first())

            engagedCounts()
            val before = System.currentTimeMillis()
            prompter.maybePrompt()
            val started = store.engagementStartedAt.first()
            assertTrue("stamped on this phone's clock: $started", started in before..System.currentTimeMillis())
            assertFalse(inbox.pending.value)

            prompter.maybePrompt()
            assertEquals("a later visit does not restart it", started, store.engagementStartedAt.first())
            assertFalse("and the clock is not a day old", inbox.pending.value)
            assertEquals(0L, store.attemptCount.first())
        }

    @Test
    fun anEngagedUserIsAskedOnceInAProcess() =
        runTest {
            val store = newStore()
            engagedCounts()
            store.setEngagementStartedAt(twoDaysAgo())
            val prompter = prompter(store)
            prompter.maybePrompt()
            assertTrue(inbox.pending.value)
            assertEquals(1L, store.attemptCount.first())
            assertTrue(store.lastAttemptAt.first() > 0L)

            // With the record gone every gate passes again, so only the process's own memory holds the second ask back.
            inbox.consume()
            store.clear()
            store.setEngagementStartedAt(twoDaysAgo())
            prompter.maybePrompt()
            assertFalse(inbox.pending.value)
            assertEquals(0L, store.attemptCount.first())

            val nextProcess = ReviewPromptInbox()
            prompter(store, nextProcess).maybePrompt()
            assertTrue("the same gates ask in a new process", nextProcess.pending.value)
        }

    @Test
    fun aRefusedGateSpendsNeitherTheAttemptNorTheProcess() =
        runTest {
            val store = newStore()
            store.setEngagementStartedAt(twoDaysAgo())
            counts(fromPeers = ReviewPromptPolicy.MIN_PEER_MESSAGES, sent = 0)
            val prompter = prompter(store)
            prompter.maybePrompt()
            assertFalse(inbox.pending.value)
            assertEquals(0L, store.attemptCount.first())

            engagedCounts()
            prompter.maybePrompt()
            assertTrue("the next visit that passes still asks", inbox.pending.value)
        }

    /** The other order would show the dialog again on every start of a phone whose settings cannot be written. */
    @Test
    fun anAttemptThatCouldNotBeRecordedIsNotShown() =
        runTest {
            val store = newStore()
            engagedCounts()
            store.setEngagementStartedAt(twoDaysAgo())
            val full =
                mockk<ReviewPromptStore> {
                    every { engagementStartedAt } returns store.engagementStartedAt
                    every { lastAttemptAt } returns store.lastAttemptAt
                    every { attemptCount } returns store.attemptCount
                    coEvery { recordAttempt(any()) } throws IOException("no space left")
                }
            assertTrue(runCatching { prompter(full).maybePrompt() }.exceptionOrNull() is IOException)
            assertFalse(inbox.pending.value)
        }

    @Test
    fun aRatingGoesToPlayOnlyForACopyPlayInstalled() =
        runTest {
            val prompter = prompter(newStore())
            val source = mockk<InstallSourceInfo>()
            every { packages.getInstallSourceInfo(PACKAGE) } returns source
            every { source.installingPackageName } returns "com.android.vending"
            assertEquals(PLAY_LISTING_URL, prompter.rateUrl())
            listOf("org.fdroid.fdroid", null).forEach { installer ->
                every { source.installingPackageName } returns installer
                assertEquals("$installer", REPO_URL, prompter.rateUrl())
            }
            every { packages.getInstallSourceInfo(PACKAGE) } throws PackageManager.NameNotFoundException()
            assertEquals("an installer the system cannot name", REPO_URL, prompter.rateUrl())
        }

    private companion object {
        const val ME = "aaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val PACKAGE = "app.getknit.knit"
    }
}
