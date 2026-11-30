@file:OptIn(ExperimentalCoroutinesApi::class) // UnconfinedTestDispatcher / setMain are experimental kotlinx APIs

package app.getknit.knit.ui.update

import androidx.lifecycle.viewModelScope
import app.getknit.knit.R
import app.getknit.knit.data.message.AppUpdateRecord
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.mesh.protocol.AppUpdatePayload
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.transfer.OfferOutcome
import app.getknit.knit.transfer.TransferManager
import app.getknit.knit.transfer.TransferRefusal
import app.getknit.knit.transfer.TransferState
import app.getknit.knit.update.AppBuild
import app.getknit.knit.update.AskOutcome
import app.getknit.knit.update.InstallState
import app.getknit.knit.update.PeerUpdates
import app.getknit.knit.update.UpdateHint
import app.getknit.knit.update.UpdateInstaller
import app.getknit.knit.update.UpdateRequest
import app.getknit.knit.update.UpdateStaging
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

/**
 * A DM's half of a peer update (ADR 2026-11.29m7): the hint's Ask, the band's Send and a staged update's Install.
 * Nothing leaves this phone before the direct-transfer disclosure was read; no ask goes out while this phone could not
 * install what it asks for (no "Install unknown apps" grant, no room); and a send the transfer refuses tells the asker
 * this phone is busy rather than leaving it waiting. The coordinator, installer and transfers are mocks; the staging
 * is real.
 */
class PeerUpdateViewModelTest {
    private val root = Files.createTempDirectory("peer-update-vm").toFile()
    private val staging = UpdateStaging(root)

    private val consented = MutableStateFlow(true)
    private val dismissed = MutableStateFlow(0L)
    private val settings =
        mockk<SettingsStore>(relaxed = true).also { s ->
            every { s.directTransferConsented } returns consented
            every { s.peerUpdateDismissedVersion } returns dismissed
            coEvery { s.acceptDirectTransferConsent() } answers {
                consented.value = true
                mockk()
            }
            coEvery { s.dismissPeerUpdate(any()) } answers {
                dismissed.value = firstArg()
                mockk()
            }
        }

    private val hint = MutableStateFlow<UpdateHint?>(UpdateHint(PEER, NEWER, ask = null))
    private val request = UpdateRequest(PEER, requestId = FrameId.new(), versionCode = NEWER.versionCode, at = 0L)
    private val updates =
        mockk<PeerUpdates>(relaxed = true).also { u ->
            every { u.hintFor(PEER) } returns hint
            every { u.requests } returns MutableStateFlow(mapOf(PEER to request))
            coEvery { u.ask(PEER) } returns AskOutcome.Sent
            coEvery { u.claim(PEER) } returns request
        }

    private val installs = MutableStateFlow<Map<String, InstallState>>(emptyMap())
    private val installer =
        mockk<UpdateInstaller>(relaxed = true).also { i ->
            every { i.states } returns installs
            every { i.mayInstall() } returns true
            every { i.freeBytes() } returns NEWER.size * 4
        }

    private val transfers =
        mockk<TransferManager>(relaxed = true).also { t ->
            every { t.states } returns MutableStateFlow<Map<String, TransferState>>(emptyMap())
            coEvery { t.offerApp(PEER, any(), any()) } returns OfferOutcome.Started("t1")
        }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    /** Every view model a test made, so [tearDown] can end its scope before Main goes away. */
    private val made = mutableListOf<PeerUpdateViewModel>()

    /**
     * Each view model's scope is cancelled and joined while Main is still the test's. `staged` collects on
     * Dispatchers.IO, outside virtual time: left running, its producer ends on an IO thread after [resetMain] and resumes
     * the view model's Main coroutines with no Main to dispatch to, an exception the next `runTest` class in the JVM
     * reports as `UncaughtExceptionsBeforeTest` (CI job 15256).
     */
    @After
    fun tearDown() {
        runBlocking {
            withTimeout(AWAIT_MS) {
                made.forEach {
                    it.viewModelScope.coroutineContext.job
                        .cancelAndJoin()
                }
            }
        }
        Dispatchers.resetMain()
        root.deleteRecursively()
    }

    private fun viewModel() = PeerUpdateViewModel(PEER, updates, installer, build = null, staging, transfers, settings).also { made += it }

    /** The view model with the hint collected (it is read as the chat screen reads it) and every event recorded. */
    private fun TestScope.shown(): Pair<PeerUpdateViewModel, List<UpdateEvent>> {
        val vm = viewModel()
        val events = mutableListOf<UpdateEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.hint.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.toList(events) }
        return vm to events
    }

    @Test
    fun anAskBeforeTheDisclosureOnlyRaisesTheDisclosure() =
        runTest {
            consented.value = false
            val (vm, events) = shown()

            vm.ask()
            advanceUntilIdle()

            assertEquals(UpdateConsent.Ask, vm.consent.value)
            assertEquals("nothing is said or opened before the disclosure is read", emptyList<UpdateEvent>(), events)
            coVerify(exactly = 0) { updates.ask(any()) }
            verify(exactly = 0) { installer.mayInstall() }
        }

    @Test
    fun readingTheDisclosureRecordsItAndCarriesOnWithTheAsk() =
        runTest {
            consented.value = false
            val (vm, _) = shown()
            vm.ask()
            advanceUntilIdle()

            vm.acceptConsent()
            advanceUntilIdle()

            assertNull(vm.consent.value)
            coVerify(exactly = 1) { settings.acceptDirectTransferConsent() }
            coVerify(exactly = 1) { updates.ask(PEER) }
        }

    @Test
    fun aDisclosureClosedUnreadAsksNothing() =
        runTest {
            consented.value = false
            val (vm, _) = shown()
            vm.ask()
            advanceUntilIdle()

            vm.dismissConsent()
            vm.acceptConsent() // a stray tap after the close carries nothing on
            advanceUntilIdle()

            assertNull(vm.consent.value)
            coVerify(exactly = 0) { settings.acceptDirectTransferConsent() }
            coVerify(exactly = 0) { updates.ask(any()) }
        }

    @Test
    fun withoutTheInstallGrantTheAskOpensTheGrantScreenAndAsksNobody() =
        runTest {
            every { installer.mayInstall() } returns false
            val (vm, events) = shown()

            vm.ask()
            advanceUntilIdle()

            assertEquals(listOf(UpdateEvent.OpenInstallGrant), events)
            coVerify(exactly = 0) { updates.ask(any()) }
        }

    @Test
    fun withTooLittleRoomForTheBuildTheAskSaysSoAndAsksNobody() =
        runTest {
            every { installer.freeBytes() } returns NEWER.size - 1
            val (vm, events) = shown()

            vm.ask()
            advanceUntilIdle()

            assertEquals(listOf(UpdateEvent.Message(R.string.chat_transfer_no_space)), events)
            coVerify(exactly = 0) { updates.ask(any()) }
        }

    /** Room for exactly the build is room enough: the edge's neighbour of the case above. */
    @Test
    fun roomForExactlyTheBuildAsksAndASentAskSaysNothing() =
        runTest {
            every { installer.freeBytes() } returns NEWER.size
            val (vm, events) = shown()

            vm.ask()
            advanceUntilIdle()

            coVerify(exactly = 1) { updates.ask(PEER) }
            assertEquals(emptyList<UpdateEvent>(), events)
        }

    @Test
    fun anAskThatCannotReachTheContactSaysWhy() =
        runTest {
            coEvery { updates.ask(PEER) } returns AskOutcome.NotNearby
            val (vm, events) = shown()

            vm.ask()
            advanceUntilIdle()

            assertEquals(listOf(UpdateEvent.Message(R.string.chat_transfer_peer_not_nearby)), events)
        }

    @Test
    fun aSendBeforeTheDisclosureOnlyRaisesTheDisclosure() =
        runTest {
            consented.value = false
            val (vm, events) = shown()

            vm.send()
            advanceUntilIdle()

            assertEquals(UpdateConsent.Send, vm.consent.value)
            assertEquals(emptyList<UpdateEvent>(), events)
            coVerify(exactly = 0) { updates.claim(any()) }
            coVerify(exactly = 0) { transfers.offerApp(any(), any(), any()) }
        }

    @Test
    fun aSendOffersThisPhonesBuildForTheRequestItAnswers() =
        runTest {
            val (vm, events) = shown()

            vm.send()
            advanceUntilIdle()

            coVerify(exactly = 1) { transfers.offerApp(PEER, request.requestId, request.versionCode) }
            coVerify(exactly = 0) { updates.decline(any(), any(), any()) }
            assertEquals(emptyList<UpdateEvent>(), events)
        }

    /** A send the transfer refuses tells the asker this phone is busy, so it is not left waiting on a transfer. */
    @Test
    fun aRefusedSendDeclinesTheRequestAsBusyAndSaysWhy() =
        runTest {
            coEvery { transfers.offerApp(PEER, any(), any()) } returns OfferOutcome.Refused(TransferRefusal.WifiOff)
            val (vm, events) = shown()

            vm.send()
            advanceUntilIdle()

            coVerify(exactly = 1) { updates.decline(PEER, AppUpdatePayload.REASON_BUSY, request) }
            assertEquals(listOf(UpdateEvent.Message(R.string.chat_transfer_wifi_off)), events)
        }

    @Test
    fun aSendWithNoRequestLeftOffersNothingAndSaysSo() =
        runTest {
            coEvery { updates.claim(PEER) } returns null
            val (vm, events) = shown()

            vm.send()
            advanceUntilIdle()

            assertEquals(listOf(UpdateEvent.Message(R.string.update_request_gone)), events)
            coVerify(exactly = 0) { transfers.offerApp(any(), any(), any()) }
        }

    @Test
    fun aClosedHintStaysClosedForThatVersionAndReturnsForANewerOne() =
        runTest {
            val (vm, _) = shown()
            assertEquals(NEWER, vm.hint.value?.build)

            vm.dismiss()
            advanceUntilIdle()

            assertNull("the version closed is not hinted again", vm.hint.value)
            val newer = NEWER.copy(versionCode = NEWER.versionCode + 1)
            hint.value = UpdateHint(PEER, newer, ask = null)
            assertEquals("a newer build than the one closed is hinted", newer, vm.hint.value?.build)
        }

    @Test
    fun theInstallOutcomesTheCardActsOn() =
        runTest {
            val (vm, events) = shown()
            val record = AppUpdateRecord(versionCode = NEWER.versionCode, sha256 = "00", requestId = request.requestId)

            coEvery { installer.install("a", record) } returns InstallState.NeedsGrant
            vm.install("a", record)
            coEvery { installer.install("b", record) } returns InstallState.Failed
            vm.install("b", record)
            coEvery { installer.install("c", record) } returns InstallState.Gone
            vm.install("c", record)
            coEvery { installer.install("d", record) } returns InstallState.Installing
            vm.install("d", record)
            advanceUntilIdle()

            assertEquals(
                listOf(
                    UpdateEvent.OpenInstallGrant,
                    UpdateEvent.Message(R.string.update_install_failed),
                    UpdateEvent.Message(R.string.update_install_gone),
                ),
                events,
            )
        }

    /**
     * The card offers Install only for a committed update whose install is not under way; one waiting on the grant is
     * offered again, since the grant is what it waits on.
     */
    @Test
    fun theStagedSetLeavesOutInstallsUnderWayButNotOnesWaitingOnTheGrant() =
        runTest {
            val (underWay, waiting, idle) = List(3) { FrameId.new() }
            for (id in listOf(underWay, waiting, idle)) {
                checkNotNull(staging.incomingApk(id)).apply { parentFile!!.mkdirs() }.writeBytes(byteArrayOf(1))
                check(staging.markCommitted(id))
            }
            installs.value = mapOf(underWay to InstallState.Installing, waiting to InstallState.NeedsGrant)
            val vm = viewModel()

            // `staged` reads the staging on Dispatchers.IO, outside virtual time: a bounded real-time wait on the value.
            val expected = setOf(waiting, idle)
            val seen =
                withContext(Dispatchers.Default) { withTimeoutOrNull(AWAIT_MS) { vm.staged.first { it == expected } } }
            if (seen == null) fail("staged never became $expected; last ${vm.staged.value}")
        }

    private companion object {
        const val PEER = "peer-a"
        const val AWAIT_MS = 10_000L
        val NEWER = AppBuild(versionCode = 21_400_000L, versionName = "2.14.0", certPin = 1L, size = 40_000_000L, minSdk = 29, slim = false)
    }
}
