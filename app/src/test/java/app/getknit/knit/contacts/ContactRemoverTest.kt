package app.getknit.knit.contacts

import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.draft.DraftRepository
import app.getknit.knit.data.settings.ChatMutes
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.identity.Identity
import app.getknit.knit.mesh.MeshController
import app.getknit.knit.notifications.Notifier
import app.getknit.knit.ui.group
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * The removal sequence on plain JVM (ADR 2026-09.adgd): each of our own contact signals is cleared, the
 * explicit accept last, a group whose acceptance rested on the peer alone is accepted first, and nothing the
 * mesh converges on — the peer row, the session, custody, the block list — is touched.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ContactRemoverTest {
    private val settings = mockk<SettingsStore>(relaxed = true)
    private val peers = mockk<PeerRepository>(relaxed = true)
    private val messages = mockk<MessageRepository>(relaxed = true)
    private val groups = mockk<GroupRepository>(relaxed = true)
    private val drafts = mockk<DraftRepository>(relaxed = true)
    private val mesh = mockk<MeshController>(relaxed = true)
    private val notifier = mockk<Notifier>(relaxed = true)
    private val identity = mockk<Identity>(relaxed = true)
    private val forgetUpdates = mockk<(String) -> Unit>(relaxed = true)
    private val mutes = mockk<ChatMutes>(relaxed = true)

    // River is a contact three ways (accepted, verified, a DM we wrote in) and the only known peer who has
    // posted in Ridge, a group we neither accepted nor wrote in — so Ridge is a chat only because of River.
    private val ridge = group(groupId = "g-ridge", members = listOf("river", "me", "sky"), createdBy = "river")
    private val accepted = MutableStateFlow(setOf(RIVER))
    private val senders = MutableStateFlow(mapOf("g-ridge" to setOf(RIVER)))

    @Before
    fun setUp() {
        coEvery { identity.nodeId() } returns ME
        every { messages.observeConversations(any()) } returns flowOf(listOf(RIVER, "g-ridge"))
        every { messages.observeConversationsIAuthoredIn(ME) } returns flowOf(listOf(RIVER))
        every { messages.observeGroupSenders(any()) } returns senders
        every { groups.observeGroups() } returns flowOf(listOf(ridge))
        every { settings.acceptedConversations } returns accepted
        every { settings.blockedNodeIds } returns MutableStateFlow(emptySet())
        every { settings.chatMutes } returns mutes
        coEvery { peers.verifiedNodeIds() } returns listOf(RIVER)
    }

    private val removals = ContactRemovals()

    private fun remover() = ContactRemover(settings, peers, messages, groups, drafts, mesh, notifier, identity, forgetUpdates, removals)

    @Test
    fun clearsEveryOwnSignalAfterPinningTheGroupAndTheAcceptLast() =
        runTest {
            remover().remove(RIVER)

            coVerifyOrder {
                settings.accept("g-ridge")
                mesh.cancelIntro(RIVER)
                mesh.forgetReadsFor(RIVER)
                notifier.forgetConversation(RIVER)
                // Before the thread goes: a waiting update ask must not write its card back into it (ADR 2026-11.29m7).
                forgetUpdates(RIVER)
                // The thread goes without joining the deleted record, and the peer's record goes with it (session-set §4).
                messages.deleteByConversation(RIVER, remember = false)
                messages.forgetDeletedFrom(RIVER)
                mesh.dropScopeAnchor(RIVER)
                drafts.clear(RIVER)
                // The deleted thread's mute goes with it (ADR 2026-11.sp7k).
                mutes.unmute(RIVER)
                peers.setVerified(RIVER, false)
                // The user's own name and photo for them are our signals too (ADR 2026-12.ak69, 2026-12.zffz).
                peers.clearNickname(RIVER)
                peers.clearLocalPhoto(RIVER)
                settings.unaccept(RIVER)
            }
        }

    @Test
    fun aGroupThatStandsWithoutThePeerIsNotAccepted() =
        runTest {
            // Val, a verified peer, has posted in Ridge too: it stays a chat whoever is removed.
            senders.value = mapOf("g-ridge" to setOf(RIVER, "val"))
            coEvery { peers.verifiedNodeIds() } returns listOf(RIVER, "val")

            remover().remove(RIVER)

            coVerify(exactly = 0) { settings.accept(any()) }
            coVerify { settings.unaccept(RIVER) }
        }

    @Test
    fun nothingTheMeshConvergesOnIsTouched() =
        runTest {
            remover().remove(RIVER)

            // The peer row stays (the key pin), and no other mesh call goes out — no reset, no session drop. The
            // anchor a backup would carry goes (ADR 2026-11.dgj2): local state the peer never sees.
            coVerify { peers.verifiedNodeIds() }
            coVerify { peers.setVerified(RIVER, false) }
            coVerify { peers.clearNickname(RIVER) }
            coVerify { peers.clearLocalPhoto(RIVER) }
            confirmVerified(peers)
            coVerify { mesh.cancelIntro(RIVER) }
            // The reads still owed to them are dropped (ADR 2026-11.z6jw): local, nothing is sent.
            coVerify { mesh.forgetReadsFor(RIVER) }
            coVerify { mesh.dropScopeAnchor(RIVER) }
            confirmVerified(mesh)
            // The group rows are read, never written; the block list is read, never written.
            verify { groups.observeGroups() }
            confirmVerified(groups)
            coVerify(exactly = 0) { settings.block(any(), any()) }
            coVerify(exactly = 0) { settings.unblock(any(), any()) }
        }

    @Test
    fun removingOurselvesDoesNothing() =
        runTest {
            remover().remove(ME)

            coVerify(exactly = 0) { settings.unaccept(any()) }
            coVerify(exactly = 0) { messages.deleteByConversation(any(), any()) }
            coVerify(exactly = 0) { peers.setVerified(any(), any()) }
            confirmVerified(mesh)
            assertEquals(emptySet<String>(), removals.pending.value)
        }

    /** The app leaves the deleted DM on this record (#415), so it is made only once every write has landed. */
    @Test
    fun theRemovalIsRecordedOnlyOnceItsLastWriteIsDone() =
        runTest {
            var recordedBeforeTheAcceptWent: Set<String>? = null
            coEvery { settings.unaccept(RIVER) } coAnswers {
                recordedBeforeTheAcceptWent = removals.pending.value
                mockk(relaxed = true)
            }

            remover().remove(RIVER)

            assertEquals(emptySet<String>(), recordedBeforeTheAcceptWent)
            assertEquals(setOf(RIVER), removals.pending.value)
        }

    @Test
    fun aRemovalCutShortBeforeItsWritesIsNotRecorded() =
        runTest {
            val gate = CompletableDeferred<List<String>>()
            coEvery { peers.verifiedNodeIds() } coAnswers { gate.await() }

            val job = launch { remover().remove(RIVER) }
            runCurrent()
            job.cancel() // cancelled during the reads: nothing was written, so there is nothing to leave
            advanceUntilIdle()

            coVerify(exactly = 0) { settings.unaccept(any()) }
            assertEquals(emptySet<String>(), removals.pending.value)
        }

    @Test
    fun aRemovalOnceWritingRunsToTheEndWhenItsCallerIsCancelled() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            coEvery { mesh.cancelIntro(RIVER) } coAnswers { gate.await() }

            val job = launch { remover().remove(RIVER) }
            runCurrent()
            job.cancel() // the screen left mid-removal
            gate.complete(Unit)
            advanceUntilIdle()

            coVerify { messages.deleteByConversation(RIVER, remember = false) }
            coVerify { messages.forgetDeletedFrom(RIVER) }
            coVerify { settings.unaccept(RIVER) }
            assertEquals(setOf(RIVER), removals.pending.value)
        }

    private companion object {
        const val ME = "me"
        const val RIVER = "river"
    }
}
