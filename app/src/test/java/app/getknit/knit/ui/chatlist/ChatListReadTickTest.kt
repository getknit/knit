@file:OptIn(ExperimentalCoroutinesApi::class) // UnconfinedTestDispatcher / setMain / advanceUntilIdle are experimental kotlinx APIs

package app.getknit.knit.ui.chatlist

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.MessageReceiptRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.draft.DraftRepository
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.message.DeliveryPlane
import app.getknit.knit.data.relay.RelayFacts
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.identity.Identity
import app.getknit.knit.mesh.FakeMeshController
import app.getknit.knit.mesh.lora.LoraFacts
import app.getknit.knit.transfer.TransferManager
import app.getknit.knit.ui.InMemoryMessages
import app.getknit.knit.ui.chat.DeliveryStatus
import app.getknit.knit.ui.directoryOf
import app.getknit.knit.ui.group
import app.getknit.knit.ui.msg
import app.getknit.knit.ui.peer
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The read tick on a chat list row (ADR 2026-11.z6jw): our newest message there reads [DeliveryStatus.Read] once the DM's
 * peer, or every other current member of the group, has read it, and only while Settings › Chats › Read receipts is on.
 * Over a real in-memory database, so a receipt re-folds the list as it does on a phone; its own class rather than more of
 * [ChatListViewModelTest], which is at detekt's size ceiling.
 */
@RunWith(AndroidJUnit4::class)
class ChatListReadTickTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var store: InMemoryMessages
    private lateinit var receipts: MessageReceiptRepository
    private val peers = mockk<PeerRepository>(relaxed = true)
    private val settings = mockk<SettingsStore>(relaxed = true)
    private val identity = mockk<Identity>(relaxed = true)
    private val groups = mockk<GroupRepository>(relaxed = true)
    private val drafts = mockk<DraftRepository>(relaxed = true)
    private val transfers = mockk<TransferManager>(relaxed = true)

    private val groupsFlow = MutableStateFlow(emptyList<GroupEntity>())
    private val readReceiptsFlow = MutableStateFlow(true)

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        store = InMemoryMessages(mainDispatcher)
        receipts = MessageReceiptRepository(store.db.messageReceiptDao(), store.repo, store.db)
        coEvery { identity.nodeId() } returns ME
        every { settings.readReceiptsEnabled } returns readReceiptsFlow
        every { groups.observeGroups() } returns groupsFlow
        every { peers.observeDirectory() } returns flowOf(directoryOf(listOf(peer("bob", "Bob", verified = true))))
        // A relaxed mock's Flow never emits, and one silent arm stalls the whole combine.
        every { settings.blockedNodeIds } returns MutableStateFlow(emptySet())
        every { settings.lastReadAll } returns MutableStateFlow(emptyMap())
        every { settings.acceptedConversations } returns MutableStateFlow(setOf(GROUP))
        every { settings.contentFilteringEnabled } returns MutableStateFlow(true)
        every { settings.translationEnabled } returns MutableStateFlow(true)
        every { settings.cloneSeenAt } returns MutableStateFlow(0L)
        every { settings.cloneDismissedAt } returns MutableStateFlow(0L)
        every { settings.meshPausedUntil } returns MutableStateFlow(null)
        every { settings.meshEnabled } returns MutableStateFlow(true)
        every { drafts.all } returns MutableStateFlow(emptyMap())
        every { transfers.states } returns MutableStateFlow(emptyMap())
    }

    @After
    fun tearDown() {
        store.close()
        Dispatchers.resetMain()
    }

    private fun TestScope.started(): ChatListViewModel {
        val vm =
            ChatListViewModel(
                store.repo,
                peers,
                settings,
                identity,
                FakeMeshController(),
                groups,
                drafts,
                transfers,
                MutableStateFlow(RelayFacts()),
                MutableStateFlow(LoraFacts()),
                context,
                receipts = receipts,
            )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        return vm
    }

    private fun ChatListViewModel.tick(id: String) =
        state.value.conversations
            .single { it.id == id }
            .lastStatus

    private suspend fun receipt(
        from: String,
        read: Boolean,
        messageId: String = OURS,
    ) = receipts.record(messageId, acker = from, via = DeliveryPlane.Nearby, at = 200L, read = read)

    private suspend fun seedDm() = store.set(msg(senderId = ME, sentAt = 100, conversationId = "bob", recipientId = "bob", id = OURS))

    private suspend fun seedGroup(vararg members: String) {
        groupsFlow.value = listOf(group(GROUP, members = members.toList(), name = "Trip", createdBy = ME))
        store.set(msg(senderId = ME, sentAt = 100, conversationId = GROUP, id = OURS))
    }

    @Test
    fun aDmReadsReadOnceItsPeerHasReadIt() =
        runTest {
            val vm = started()
            seedDm()
            receipt("bob", read = false)
            advanceUntilIdle()
            assertEquals("delivered is not read", DeliveryStatus.Delivered, vm.tick("bob"))

            receipt("bob", read = true)
            advanceUntilIdle()
            assertEquals(DeliveryStatus.Read, vm.tick("bob"))
        }

    @Test
    fun aNewerMessageOfOursStartsAgainFromItsOwnReceipts() =
        runTest {
            val vm = started()
            seedDm()
            receipt("bob", read = true)
            store.add(msg(senderId = ME, sentAt = 300, conversationId = "bob", recipientId = "bob", id = "newer"))
            advanceUntilIdle()
            assertEquals(DeliveryStatus.Sent, vm.tick("bob"))

            receipt("bob", read = false, messageId = "newer")
            advanceUntilIdle()
            assertEquals("the read was of the message before", DeliveryStatus.Delivered, vm.tick("bob"))
        }

    @Test
    fun aGroupReadsReadOnlyOnceEveryOtherMemberHasReadIt() =
        runTest {
            val vm = started()
            seedGroup(ME, "bob", "carol")
            receipt("bob", read = true)
            receipt("carol", read = false)
            advanceUntilIdle()
            assertEquals("carol has it and has not read it", DeliveryStatus.Delivered, vm.tick(GROUP))

            receipt("carol", read = true)
            advanceUntilIdle()
            assertEquals(DeliveryStatus.Read, vm.tick(GROUP))
        }

    @Test
    fun aMemberWhoLeftIsNoLongerWaitedFor() =
        runTest {
            val vm = started()
            seedGroup(ME, "bob", "carol")
            receipt("bob", read = true)
            advanceUntilIdle()
            assertEquals(DeliveryStatus.Delivered, vm.tick(GROUP))

            groupsFlow.value = listOf(group(GROUP, members = listOf(ME, "bob"), name = "Trip", createdBy = ME))
            advanceUntilIdle()
            assertEquals(DeliveryStatus.Read, vm.tick(GROUP))
        }

    @Test
    fun aGroupWithNobodyElseLeftStaysAtDelivered() =
        runTest {
            val vm = started()
            seedGroup(ME)
            receipt("bob", read = false)
            advanceUntilIdle()
            assertEquals("nobody to have read it is not everybody", DeliveryStatus.Delivered, vm.tick(GROUP))
        }

    @Test
    fun withReadReceiptsOffNoRowShowsARead() =
        runTest {
            readReceiptsFlow.value = false
            val vm = started()
            seedDm()
            receipt("bob", read = true)
            advanceUntilIdle()
            assertEquals(DeliveryStatus.Delivered, vm.tick("bob"))

            readReceiptsFlow.value = true
            advanceUntilIdle()
            assertEquals("turned on, the read already here shows", DeliveryStatus.Read, vm.tick("bob"))
        }

    private companion object {
        const val ME = "me"
        const val GROUP = "g-trip"
        const val OURS = "ours"
    }
}
