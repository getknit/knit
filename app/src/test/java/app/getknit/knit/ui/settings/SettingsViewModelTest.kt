@file:OptIn(ExperimentalCoroutinesApi::class) // UnconfinedTestDispatcher / setMain / advanceUntilIdle are experimental kotlinx APIs

package app.getknit.knit.ui.settings

import app.getknit.knit.call.OwnIceServers
import app.getknit.knit.data.relay.RelayFacts
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.identity.Alias
import app.getknit.knit.identity.Identity
import app.getknit.knit.mesh.lora.BoardKind
import app.getknit.knit.mesh.lora.LoraFacts
import app.getknit.knit.mesh.lora.LoraPlane
import app.getknit.knit.mesh.power.LowPowerPosture
import app.getknit.knit.ui.theme.ThemeMode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The app-settings half of what used to be one ViewModel: the switches, the plane summaries, and the header row
 * that stands in for the profile editor behind it. Settings › Chats' switches are [ChatSettingsViewModelTest]'s.
 */
class SettingsViewModelTest {
    private val settings = mockk<SettingsStore>(relaxed = true)
    private val identity = mockk<Identity>(relaxed = true)

    private val nameFlow = MutableStateFlow("Alice")
    private val avatarHashFlow = MutableStateFlow<String?>(null)
    private val relayAllCallsFlow = MutableStateFlow(false)
    private val ownIceFlow = MutableStateFlow(OwnIceServers())
    private val dynamicColorFlow = MutableStateFlow(false)
    private val themeModeFlow = MutableStateFlow(ThemeMode.System)
    private val loraEnabledFlow = MutableStateFlow(false)
    private val loraDeviceNameFlow = MutableStateFlow<String?>(null)
    private val boundBoardKindFlow = MutableStateFlow<BoardKind?>(null)
    private val directLinksFlow = MutableStateFlow(false)

    private val relayFacts = MutableStateFlow(RelayFacts())
    private val loraFacts = MutableStateFlow(LoraFacts())

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        coEvery { identity.nodeId() } returns NODE_ID
        every { settings.displayName } returns nameFlow
        every { settings.ownAvatarHash } returns avatarHashFlow
        every { settings.callsRelayAll } returns relayAllCallsFlow
        every { settings.dynamicColor } returns dynamicColorFlow
        every { settings.themeMode } returns themeModeFlow
        every { settings.loraEnabled } returns loraEnabledFlow
        every { settings.loraDeviceName } returns loraDeviceNameFlow
        every { settings.boundBoardKind } returns boundBoardKindFlow
        every { settings.directLinksEnabled } returns directLinksFlow
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun vm(directLinksWired: Boolean = false) =
        SettingsViewModel(
            settings,
            identity,
            relayFacts,
            loraFacts,
            ownIceFlow,
            mockk(relaxed = true),
            flowOf(LowPowerPosture.OFF),
            directLinksWired = directLinksWired,
        )

    /**
     * The load-bearing one. This ViewModel outlives a trip to the profile editor — Save there pops straight
     * back onto this row — so the header must track the store rather than read it once the way the editor's
     * own fields deliberately do. A one-shot read would leave the old name sitting here forever, and nothing
     * else in the build would notice.
     */
    @Test
    fun theHeaderFollowsALaterNameChange() =
        runTest {
            val vm = vm()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.header.collect {} }
            advanceUntilIdle()
            assertEquals("Alice", vm.header.value.name)

            nameFlow.value = "Bob"
            advanceUntilIdle()
            assertEquals("Bob", vm.header.value.name)
        }

    /** With a name set, the alias sits under it — it is what tells two same-named people apart (ADR 058). */
    @Test
    fun theHeaderCarriesTheAliasBesideAStoredName() =
        runTest {
            val vm = vm()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.header.collect {} }
            advanceUntilIdle()
            assertEquals(Alias.aliasFor(NODE_ID), vm.header.value.alias)
        }

    /** With no name stored the name *is* the alias, so the separate alias line drops rather than repeat it. */
    @Test
    fun theHeaderFallsBackToTheAliasAndDropsTheAliasLine() =
        runTest {
            nameFlow.value = ""
            val vm = vm()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.header.collect {} }
            advanceUntilIdle()
            assertEquals(Alias.aliasFor(NODE_ID), vm.header.value.name)
            assertNull(vm.header.value.alias)
        }

    /** The Calls row's summary (§3.14): relay-all, and only the own servers a call would use — on and valid. */
    @Test
    fun theCallsSummaryFollowsTheStore() =
        runTest {
            val vm = vm()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.callsSummary.collect {} }
            advanceUntilIdle()
            assertEquals(CallsSummary(), vm.callsSummary.value)

            relayAllCallsFlow.value = true
            // On but unsaved: a call still uses the relays' TURN, so the row must not claim an own one.
            ownIceFlow.value = OwnIceServers(stunOn = true, stunUrls = listOf("stun:stun.example.org"), turnOn = true)
            advanceUntilIdle()
            assertEquals(CallsSummary(relayAll = true, ownStun = true, ownTurn = false), vm.callsSummary.value)
        }

    @Test
    fun dynamicColorMirrorsTheStoreAndPersistsOnToggle() =
        runTest {
            val vm = vm()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.dynamicColor.collect {} }
            advanceUntilIdle()
            assertFalse(vm.dynamicColor.value)
            dynamicColorFlow.value = true
            advanceUntilIdle()
            assertTrue(vm.dynamicColor.value)

            vm.setDynamicColor(false)
            advanceUntilIdle()
            coVerify { settings.setDynamicColor(false) }
        }

    @Test
    fun themeModeMirrorsTheStoreAndPersistsOnSelect() =
        runTest {
            val vm = vm()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.themeMode.collect {} }
            advanceUntilIdle()
            assertEquals(ThemeMode.System, vm.themeMode.value)
            themeModeFlow.value = ThemeMode.Dark
            advanceUntilIdle()
            assertEquals(ThemeMode.Dark, vm.themeMode.value)

            vm.setThemeMode(ThemeMode.Light)
            advanceUntilIdle()
            coVerify { settings.setThemeMode(ThemeMode.Light) }
        }

    /**
     * Settings › Connections' direct links switch (ADR 2026-10.a5yj): in a build with links it follows the stored choice
     * both ways, and the relays being off changes nothing, since a link's offer also rides the radios (GitLab #237).
     */
    @Test
    fun aBuildWithLinksFollowsTheStoredChoiceWithTheRelaysOff() =
        runTest {
            relayFacts.value = RelayFacts(enabled = false)
            directLinksFlow.value = true
            val vm = vm(directLinksWired = true)
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.directLinks.collect {} }
            // The state starts off, so only the store's answer reads on.
            assertEquals(true, vm.directLinks.first { it != false })

            directLinksFlow.value = false
            assertEquals(false, vm.directLinks.first { it != true })
        }

    @Test
    fun aBuildWithoutLinksDrawsNoSwitchWhateverIsStored() =
        runTest {
            directLinksFlow.value = true
            val vm = vm(directLinksWired = false)
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.directLinks.collect {} }
            advanceUntilIdle()
            assertNull(vm.directLinks.value)
            // Not read and hidden, but never read: the state's source is picked when the ViewModel is built.
            verify(exactly = 0) { settings.directLinksEnabled }
        }

    /** No sheet, unlike the relays' own switch: the row's line is the disclosure. */
    @Test
    fun theDirectLinksSwitchWritesStraightThroughEitherWay() =
        runTest {
            val vm = vm(directLinksWired = true)

            vm.setDirectLinks(true)
            advanceUntilIdle()
            coVerify { settings.setDirectLinksEnabled(true) }

            vm.setDirectLinks(false)
            advanceUntilIdle()
            coVerify { settings.setDirectLinksEnabled(false) }
        }

    /** The relay row's subtitle is driven straight off the plane's facts. */
    @Test
    fun theRelaySummaryMapsTheFacts() =
        runTest {
            val vm = vm()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.relaySummary.collect {} }
            relayFacts.value = RelayFacts(enabled = true, configured = 3, active = 2, connected = 1)
            advanceUntilIdle()

            assertEquals(RelaySummary(enabled = true, configured = 3, active = 2, connected = 1), vm.relaySummary.value)
        }

    /** The LoRa row needs both halves: the stored settings and the live link the board is actually on. */
    @Test
    fun theLoraSummaryCombinesTheStoredSettingsWithTheLivePlane() =
        runTest {
            val vm = vm()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.loraSummary.collect {} }
            loraEnabledFlow.value = true
            loraDeviceNameFlow.value = "Meshtastic_1a2b"
            loraFacts.value = LoraFacts(plane = LoraPlane.Live)
            advanceUntilIdle()

            assertEquals(true, vm.loraSummary.value.enabled)
            assertEquals("Meshtastic_1a2b", vm.loraSummary.value.boardName)
            assertEquals(LoraPlane.Live, vm.loraSummary.value.plane)
        }

    /**
     * A MeshCore board's name is never kept, so the summary carries the bound kind for the row to name it by. Without it
     * the row read a live MeshCore board as "On · connecting…".
     */
    @Test
    fun aLiveMeshcoreBoardWithNoKeptNameStillReachesTheRowAsBound() =
        runTest {
            val vm = vm()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.loraSummary.collect {} }
            loraEnabledFlow.value = true
            boundBoardKindFlow.value = BoardKind.MESHCORE
            loraFacts.value = LoraFacts(plane = LoraPlane.Live, board = BoardKind.MESHCORE)
            advanceUntilIdle()

            assertEquals(
                LoraSummary(enabled = true, boardName = null, boundKind = BoardKind.MESHCORE, plane = LoraPlane.Live),
                vm.loraSummary.value,
            )
            assertEquals(LoraRowLine.Connected, vm.loraSummary.value.line)
        }

    /** The row names a bound board by its kept name or else its kind; only with neither is it still connecting. */
    @Test
    fun theRowLineTreatsABoundKindAsABoardToName() {
        val meshcore = LoraSummary(enabled = true, boundKind = BoardKind.MESHCORE)
        assertEquals(LoraRowLine.Connected, meshcore.copy(plane = LoraPlane.Live).line)
        assertEquals(LoraRowLine.NotConnected, meshcore.copy(plane = LoraPlane.Down).line)
        assertEquals(LoraRowLine.Off, meshcore.copy(enabled = false, plane = LoraPlane.Live).line)

        val named = LoraSummary(enabled = true, boardName = "Meshtastic_1a2b", boundKind = BoardKind.MESHTASTIC)
        assertEquals(LoraRowLine.Connected, named.copy(plane = LoraPlane.Live).line)
        assertEquals(LoraRowLine.NotConnected, named.copy(plane = LoraPlane.Down).line)

        assertEquals(LoraRowLine.Connecting, LoraSummary(enabled = true, plane = LoraPlane.Down).line)
    }

    private companion object {
        const val NODE_ID = "node-abc"
    }
}
