package app.getknit.knit.mesh.bluetooth.ptt

import app.getknit.knit.mesh.bluetooth.BleSlotReserve
import app.getknit.knit.mesh.bluetooth.LinkParams
import app.getknit.knit.ptt.PttButtonEvent
import app.getknit.knit.ptt.PttDeviceRef
import app.getknit.knit.ptt.PttLinkState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PttLinkSession] against a scripted dialer on virtual time (GitHub #71): who dials and how, what a failure costs, what
 * an adapter bounce and a disarm leave behind, and the order events reach the controller in. The GATT half is
 * device-verified; this pins the decisions it is driven by.
 */
@Suppress("LargeClass") // one session's rules, each over the same scripted dialer
@OptIn(ExperimentalCoroutinesApi::class)
class PttLinkSessionTest {
    private class Dial(
        val device: PttDeviceRef,
        val request: PttDialRequest,
        val inbox: SendChannel<PttLinkItem>,
        val onConnected: () -> Unit,
        val answer: CompletableDeferred<PttDialEnd>,
    )

    private class FakeDialer : PttDialer {
        override val adapterOn = MutableStateFlow(true)
        override val adapterOnEdges = MutableStateFlow(0L)
        override val connectBusy = MutableStateFlow(false)

        /** When set, every dial waits this long on virtual time, then ends with this answer (a puck that won't link). */
        var autoDial: Pair<Long, PttDialEnd>? = null

        /** When set, every sighting scan ends at once with this. */
        var autoSight: PttSight? = null
        val dialTimes = mutableListOf<Long>()
        var scansRunning = 0
        var bondedNow = false
        val dials = mutableListOf<Dial>()
        var closeAlls = 0

        /** Every sighting scan started, with the virtual time it started at; each waits until the test answers it. */
        val scans = mutableListOf<Pair<Long, CompletableDeferred<PttSight>>>()
        var now: () -> Long = { 0L }

        override fun bonded(address: String) = bondedNow

        override suspend fun sight(
            device: PttDeviceRef,
            windowMs: Long,
        ): PttSight {
            val d = CompletableDeferred<PttSight>()
            scans += now() to d
            autoSight?.let { return it }
            scansRunning++
            try {
                return d.await()
            } finally {
                scansRunning--
            }
        }

        override suspend fun dial(
            device: PttDeviceRef,
            request: PttDialRequest,
            inbox: SendChannel<PttLinkItem>,
            onConnected: () -> Unit,
        ): PttDialEnd {
            val d = Dial(device, request, inbox, onConnected, CompletableDeferred())
            dials += d
            dialTimes += now()
            autoDial?.let { (ms, end) ->
                delay(ms)
                return end
            }
            return d.answer.await()
        }

        override fun closeAll() {
            closeAlls++
        }

        var watched: String? = null

        /** How many dials had been made at each release of the drop's wake lock. */
        val releases = mutableListOf<Int>()
        val runsOver: Int get() = releases.size

        override fun watch(address: String?) {
            watched = address
        }

        override fun dropRunOver() {
            releases += dials.size
        }
    }

    private class FakeLink : PttOpenLink {
        var closes = 0
        var lowPowers = 0

        /** What [lowPower] answers: false is the stack refusing the ask. */
        var accepts = true

        /** The times each low-power ask was made at. */
        val asksAt = mutableListOf<Long>()
        var now: () -> Long = { 0L }
        private val settled = Channel<LinkParams>(Channel.CONFLATED)

        override val linkParams: Flow<LinkParams> = settled.receiveAsFlow()

        /** The stack reports the link settled on [params] (the binder thread's `onConnectionUpdated`). */
        fun settle(params: LinkParams) {
            settled.trySend(params)
        }

        override fun lowPower(): Boolean {
            lowPowers++
            asksAt += now()
            return accepts
        }

        override fun close() {
            closes++
        }
    }

    private val dialer = FakeDialer()
    private lateinit var slots: BleSlotReserve
    private val puck = PttDeviceRef("F4:84:4C:41:19:D9", PttLinkPolicy.ADDRESS_TYPE_PUBLIC, "hm10")

    private fun TestScope.session(sdk: Int = 37): Pair<PttLinkSession, MutableList<PttButtonEvent>> {
        dialer.now = { testScheduler.currentTime }
        slots = BleSlotReserve { testScheduler.currentTime }
        val s = PttLinkSession(dialer, backgroundScope, { testScheduler.currentTime }, sdk, slots) { }
        val got = mutableListOf<PttButtonEvent>()
        backgroundScope.launch { s.events.collect { got += it } }
        return s to got
    }

    private fun answer(end: PttDialEnd) {
        val d = dialer.dials.last()
        d.answer.complete(end)
    }

    private fun scanned(sight: PttSight) {
        val (_, d) = dialer.scans.last()
        d.complete(sight)
    }

    private fun answerDisconnect() {
        val d = dialer.dials.last()
        d.inbox.trySend(PttLinkItem.Disconnected(8, 0L))
    }

    private fun lastScanAt(): Long = dialer.scans.last().first

    private fun lastRequest(): PttDialRequest = dialer.dials.last().request

    private fun onlyRequest(): PttDialRequest = dialer.dials.single().request

    /** Answers the newest dial as a subscribed link, the puck's own items first. */
    private fun TestScope.open(vararg items: PttLinkItem): FakeLink = open(FakeLink(), *items)

    /** As [open], over a [link] the test made first (to settle parameters on it before the session reads them). */
    private fun TestScope.open(
        link: FakeLink,
        vararg items: PttLinkItem,
    ): FakeLink {
        val d = dialer.dials.last()
        d.onConnected()
        link.now = { testScheduler.currentTime }
        items.forEach { d.inbox.trySend(it) }
        d.answer.complete(PttDialEnd.Opened(link, "hm10", battery = 53))
        runCurrent()
        return link
    }

    @Test
    fun armUpperCasesTheAddressTheStackWillBeGiven() =
        runTest {
            val (s, _) = session()
            // Android 13's association prints its address in lower case; getRemoteDevice refuses that.
            s.arm(PttDeviceRef("f4:84:4c:41:19:d9", PttLinkPolicy.ADDRESS_TYPE_PUBLIC, "hm10"))
            runCurrent()
            assertEquals("F4:84:4C:41:19:D9", dialer.watched)
            assertEquals(
                "F4:84:4C:41:19:D9",
                dialer.dials
                    .single()
                    .device.address,
            )
            assertEquals(
                PttDialMode.DIRECT,
                dialer.dials
                    .single()
                    .request.mode,
            )
            s.disarm()
        }

    @Test
    fun armDialsDirectThenAWindowThatRanOutRegistersInTheBackground() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            val first = dialer.dials.single().request
            assertEquals(PttDialMode.DIRECT, first.mode)
            assertTrue("a direct window is short", first.windowMs <= 10_000L)
            assertEquals(PttLinkState.DIALING, s.state.value)
            dialer.dials
                .last()
                .answer
                .complete(PttDialEnd.TimedOut)
            runCurrent()
            assertEquals(2, dialer.dials.size)
            assertEquals(
                PttDialMode.BACKGROUND,
                dialer.dials
                    .last()
                    .request.mode,
            )
            assertEquals("registered at once, no wait", 0L, testScheduler.currentTime)
            assertEquals(PttLinkState.WAITING, s.state.value)
        }

    @Test
    fun theWakingPressLeavesAfterLinkUpAndTheStateReadAddsNoSecondDown() =
        runTest {
            val (s, got) = session()
            s.arm(puck)
            runCurrent()
            val link =
                open(
                    PttLinkItem.Notified(PttPress.Down, 1L),
                    PttLinkItem.Subscribed(2L),
                    PttLinkItem.StateRead(PttPress.Down, 3L),
                )
            assertEquals(listOf(PttButtonEvent.LinkUp(2L), PttButtonEvent.Down(1L)), got)
            assertEquals(PttLinkState.CONNECTED, s.state.value)
            assertEquals(53, s.battery.value)
            // The second low-power ask, a few seconds on.
            advanceTimeBy(PttLinkPolicy.PRIORITY_REASK_MS + 1)
            runCurrent()
            assertEquals(1, link.lowPowers)
        }

    // The BS-PTT's own request on the P9, and LOW_POWER as the P9 (Android 17) reads it (2026-12-22).
    private val puckParams = LinkParams(intervalUs = 90_000, latency = 19, timeoutMs = 6_000)
    private val lowPowerParams = LinkParams(intervalUs = 120_000, latency = 7, timeoutMs = 5_000)

    /** Opens a link and runs it past the timed re-ask, so every later ask is the sparse-parameter one. */
    private fun TestScope.openPastTimedReask(link: FakeLink = FakeLink()): FakeLink {
        open(link, PttLinkItem.Subscribed(1L))
        link.settle(lowPowerParams)
        advanceTimeBy(PttLinkPolicy.PRIORITY_REASK_MS + 1)
        runCurrent()
        assertEquals("the timed re-ask", 1, link.lowPowers)
        return link
    }

    @Test
    fun theLinkSettlingOnThePucksSparseParametersAsksForLowPowerAgainOnceTheyStand() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            val link = openPastTimedReask()
            // The puck's request lands after ours (link A, 2026-12-22 02:30:36): today nothing asks again.
            link.settle(puckParams)
            val landedAt = testScheduler.currentTime
            advanceTimeBy(PttLinkPolicy.PARAMS_SETTLE_MS - 100)
            runCurrent()
            assertEquals("not before the parameters have stood", 1, link.lowPowers)
            advanceTimeBy(PttLinkPolicy.PARAMS_SETTLE_MS)
            runCurrent()
            assertEquals(2, link.lowPowers)
            assertTrue(link.asksAt.last() >= landedAt + PttLinkPolicy.PARAMS_SETTLE_MS)
            // Ours lands: nothing more, however long the link lives.
            link.settle(lowPowerParams)
            advanceTimeBy(30 * 60_000L)
            runCurrent()
            assertEquals(2, link.lowPowers)
        }

    @Test
    fun aFitUpdateInsideTheSettleCancelsTheAsk() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            val link = openPastTimedReask()
            // Link B: the puck's landed first, and the ask queued behind it landed 5 s later.
            link.settle(puckParams)
            advanceTimeBy(5_000L)
            link.settle(lowPowerParams)
            advanceTimeBy(30 * 60_000L)
            runCurrent()
            assertEquals(1, link.lowPowers)
        }

    @Test
    fun aPuckThatRequestsItsOwnAfterEveryAskIsAskedABoundedNumberOfTimes() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            val link = openPastTimedReask()
            link.settle(puckParams)
            repeat(10) {
                advanceTimeBy(PttLinkPolicy.PARAMS_SETTLE_MS + 1)
                runCurrent()
                // Each ask lands, and the puck's own request follows it at once.
                link.settle(lowPowerParams)
                runCurrent()
                link.settle(puckParams)
                runCurrent()
            }
            advanceTimeBy(30 * 60_000L)
            runCurrent()
            assertEquals(1 + PttLinkPolicy.PARAMS_MAX_ASKS, link.lowPowers)
            assertEquals(PttLinkState.CONNECTED, s.state.value)
        }

    @Test
    fun anAskTheStackRefusesOrNeverAnswersIsMadeAgainWithinTheBound() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            val link = openPastTimedReask()
            link.accepts = false
            link.settle(puckParams)
            advanceTimeBy(30 * 60_000L)
            runCurrent()
            assertEquals(1 + PttLinkPolicy.PARAMS_MAX_ASKS, link.lowPowers)
            val gaps = link.asksAt.drop(1).zipWithNext { a, b -> b - a }
            assertTrue("each a settle apart: $gaps", gaps.all { it >= PttLinkPolicy.PARAMS_SETTLE_MS })
        }

    @Test
    fun parametersSettledBeforeTheLinkWasUpAreActedOn() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            val link = FakeLink()
            link.settle(puckParams) // during the setup, before the session reads the link
            open(link, PttLinkItem.Subscribed(1L))
            advanceTimeBy(PttLinkPolicy.PARAMS_SETTLE_MS + 1)
            runCurrent()
            assertEquals("the timed re-ask, and one against the sparse parameters", 2, link.lowPowers)
        }

    @Test
    fun aStackThatNeverReportsParametersKeepsTheTimedReaskAlone() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            val link = open(PttLinkItem.Subscribed(1L))
            advanceTimeBy(30 * 60_000L)
            runCurrent()
            assertEquals(1, link.lowPowers)
        }

    @Test
    fun noAskOnALinkThatEnded() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            val link = openPastTimedReask()
            link.settle(puckParams)
            advanceTimeBy(1_000L)
            answerDisconnect()
            runCurrent()
            link.settle(puckParams) // a late callback from the client the session let go
            advanceTimeBy(30 * 60_000L)
            runCurrent()
            assertEquals(1, link.lowPowers)
            assertEquals(1, link.closes)
        }

    @Test
    fun aLinkThatDropsReportsLinkLostAndReRegistersInTheBackgroundAtOnce() =
        runTest {
            val (s, got) = session()
            s.arm(puck)
            runCurrent()
            val link = open(PttLinkItem.Subscribed(1L))
            dialer.dials
                .last()
                .inbox
                .trySend(PttLinkItem.Notified(PttPress.Down, 5L))
            dialer.dials
                .last()
                .inbox
                .trySend(PttLinkItem.Disconnected(8, 6L))
            runCurrent()
            assertEquals(listOf(PttButtonEvent.LinkUp(1L), PttButtonEvent.Down(5L), PttButtonEvent.LinkLost(6L)), got)
            assertEquals("the session closes the link it was handed", 1, link.closes)
            assertEquals(2, dialer.dials.size)
            assertEquals(
                PttDialMode.BACKGROUND,
                dialer.dials
                    .last()
                    .request.mode,
            )
            assertEquals(0L, testScheduler.currentTime)
            assertEquals(PttLinkState.WAITING, s.state.value)
        }

    @Test
    fun anUncachedAddressRefusedAtOnceWaitsForASightingRatherThanLooping() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            answer(PttDialEnd.TimedOut) // the direct dial; now background
            runCurrent()
            answer(PttDialEnd.Refused(133))
            runCurrent()
            assertEquals("no redial inside the backoff", 2, dialer.dials.size)
            advanceTimeBy(PttLinkPolicy.FAILURE_BASE_MS)
            runCurrent()
            assertEquals(3, dialer.dials.size)
            assertEquals(PttDialMode.BACKGROUND, lastRequest().mode)
            answer(PttDialEnd.Refused(133))
            runCurrent()
            // The second refusal at once in a row: no more registrations, a scan for the puck, WAITING.
            advanceTimeBy(PttLinkPolicy.FAILURE_CAP_MS * 4)
            runCurrent()
            assertEquals("no endless background loop", 3, dialer.dials.size)
            assertEquals(PttLinkState.WAITING, s.state.value)
            assertTrue("a sighting scan runs", dialer.scans.isNotEmpty())
            // The press's advert is heard: a direct dial, through advertising()'s path.
            scanned(PttSight.HIT)
            runCurrent()
            assertEquals(4, dialer.dials.size)
            assertEquals(PttDialMode.DIRECT, lastRequest().mode)
            // The scan put the address back in the stack's table: a window that runs out registers in the background.
            answer(PttDialEnd.TimedOut)
            runCurrent()
            assertEquals(PttDialMode.BACKGROUND, lastRequest().mode)
        }

    @Test
    fun aPuckSeenEveryScanThatNeverLinksIsDialledLessAndLessOften() =
        runTest {
            // Edge of range, or held by another central: every scan hears it, every direct dial runs its window out.
            dialer.autoSight = PttSight.HIT
            dialer.autoDial = PttLinkPolicy.DIRECT_WINDOW_MS to PttDialEnd.TimedOut
            val (s, _) = session()
            s.arm(PttDeviceRef("F4:84:4C:41:19:D9", null, "hm10"))
            advanceTimeBy(60 * 60_000L)
            runCurrent()
            val times = dialer.dialTimes
            val gaps = times.zipWithNext { a, b -> b - a }
            assertTrue("dialled at all: $times", times.size >= 3)
            assertTrue("never a dial a scan gap for ever: $gaps", gaps.zipWithNext().all { (a, b) -> b >= a })
            assertTrue("the gaps widen to the backoff's cap: $gaps", gaps.last() >= PttLinkPolicy.FAILURE_CAP_MS)
            assertTrue("bounded in an hour: ${times.size}", times.size <= 20)
            assertTrue("every dial direct", dialer.dials.all { it.request.mode == PttDialMode.DIRECT })
            s.disarm()
        }

    @Test
    fun aLinkResetsTheSightingBackoff() =
        runTest {
            val (s, _) = session()
            s.arm(PttDeviceRef("F4:84:4C:41:19:D9", null, "hm10"))
            runCurrent()
            // Five sighting dials that run their window out: the streak climbs to a long backoff.
            repeat(5) {
                advanceTimeBy(PttLinkPolicy.FAILURE_CAP_MS)
                s.advertising()
                runCurrent()
                answer(PttDialEnd.TimedOut)
                runCurrent()
            }
            assertEquals(5, dialer.dials.size)
            advanceTimeBy(PttLinkPolicy.FAILURE_CAP_MS)
            s.advertising()
            runCurrent()
            open(PttLinkItem.Subscribed(1L))
            answerDisconnect()
            runCurrent()
            // After the link one failed sighting dial costs the first backoff again, not the sixth.
            advanceTimeBy(PttLinkPolicy.SIGHTING_DIAL_GAP_MS)
            s.advertising()
            runCurrent()
            answer(PttDialEnd.TimedOut)
            runCurrent()
            advanceTimeBy(PttLinkPolicy.SIGHTING_DIAL_GAP_MS)
            s.advertising()
            runCurrent()
            assertEquals(8, dialer.dials.size)
        }

    @Test
    fun theSightingScanWaitsForAndYieldsToAnotherComponentsConnect() =
        runTest {
            dialer.connectBusy.value = true // a mesh dial or a board connect holds the radio
            val (s, _) = session()
            s.arm(PttDeviceRef("F4:84:4C:41:19:D9", null, "hm10"))
            runCurrent()
            assertEquals("held off", 0, dialer.scans.size)
            dialer.connectBusy.value = false
            runCurrent()
            assertEquals(1, dialer.scansRunning)
            dialer.connectBusy.value = true
            runCurrent()
            assertEquals("stopped for the connect", 0, dialer.scansRunning)
            dialer.connectBusy.value = false
            advanceTimeBy(PttLinkPolicy.SCAN_START_GAP_MS)
            runCurrent()
            assertEquals("back once the radio is free, after the start gap", 1, dialer.scansRunning)
            assertEquals(2, dialer.scans.size)
            assertEquals(PttLinkState.WAITING, s.state.value)
        }

    @Test
    fun sightingScansAreWindowedAndPaced() =
        runTest {
            val (s, _) = session()
            s.arm(PttDeviceRef("F4:84:4C:41:19:D9", null, "hm10"))
            runCurrent()
            assertEquals(0, dialer.dials.size)
            assertEquals(1, dialer.scans.size)
            scanned(PttSight.REFUSED) // too frequent: the mesh spent the budget
            runCurrent()
            assertEquals("no start inside the gap", 1, dialer.scans.size)
            advanceTimeBy(PttLinkPolicy.SCAN_START_GAP_MS)
            runCurrent()
            assertEquals(2, dialer.scans.size)
            assertEquals(PttLinkPolicy.SCAN_START_GAP_MS, lastScanAt())
            advanceTimeBy(PttLinkPolicy.SCAN_WINDOW_MS) // the window runs its length with nothing heard
            scanned(PttSight.MISSED)
            runCurrent()
            assertEquals("the next window follows at once, the gap long passed", 3, dialer.scans.size)
            assertEquals(PttLinkState.WAITING, s.state.value)
        }

    @Test
    fun anUnknownAddressTypeIsNeverDialledAsPublicWithoutASighting() =
        runTest {
            val (s, _) = session(sdk = 37)
            s.arm(PttDeviceRef("F4:84:4C:41:19:D9", null, "hm10"))
            runCurrent()
            advanceTimeBy(PttLinkPolicy.BACKGROUND_WINDOW_MS)
            runCurrent()
            assertEquals("not even on arm", 0, dialer.dials.size)
            assertEquals(PttLinkState.WAITING, s.state.value)
            scanned(PttSight.HIT)
            runCurrent()
            assertEquals(PttDialMode.DIRECT, onlyRequest().mode)
            assertEquals(null, onlyRequest().leAddressType)
            answer(PttDialEnd.TimedOut)
            runCurrent()
            advanceTimeBy(PttLinkPolicy.BACKGROUND_WINDOW_MS)
            runCurrent()
            assertEquals("no background registration under a guessed type", 1, dialer.dials.size)
        }

    @Test
    fun anUnbondedPuckWaitsForASightingAfterAStackRestart() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            answer(PttDialEnd.TimedOut)
            runCurrent()
            dialer.adapterOnEdges.value = 1L // the restart took the stack's cache of the address with it
            runCurrent()
            assertEquals(2, dialer.dials.size)
            assertEquals(PttLinkState.WAITING, s.state.value)
            assertTrue(dialer.scans.isNotEmpty())
        }

    @Test
    fun aBackgroundRegistrationIsMadeAfreshOnTheElapsedClock() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            answer(PttDialEnd.TimedOut)
            runCurrent()
            val closes = dialer.closeAlls
            // The fake's own wait never answers: only the session's elapsed-clock window can end it.
            advanceTimeBy(PttLinkPolicy.BACKGROUND_WINDOW_MS + 1)
            runCurrent()
            assertEquals(3, dialer.dials.size)
            assertEquals(PttDialMode.BACKGROUND, lastRequest().mode)
            assertTrue("the old registration was closed", dialer.closeAlls > closes)
            assertEquals(PttLinkState.WAITING, s.state.value)
        }

    @Test
    fun theBondIsReadOnlyOnceTheAdapterIsOn() =
        runTest {
            dialer.adapterOn.value = false
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            assertEquals(0, dialer.dials.size)
            dialer.bondedNow = true // what a stack that is up reports
            dialer.adapterOn.value = true
            runCurrent()
            assertTrue(onlyRequest().requireBond)
        }

    @Test
    fun aSubscribeThatNeedsPairingIsTerminal() =
        runTest {
            val (s, got) = session()
            s.arm(puck)
            runCurrent()
            dialer.dials
                .last()
                .answer
                .complete(PttDialEnd.NeedsPairing(5))
            runCurrent()
            advanceTimeBy(PttLinkPolicy.FAILURE_CAP_MS * 4)
            runCurrent()
            assertEquals(PttLinkState.NEEDS_PAIRING, s.state.value)
            assertEquals("no retry in the background", 1, dialer.dials.size)
            assertEquals(emptyList<PttButtonEvent>(), got)
        }

    @Test
    fun aPuckServingNoButtonTwiceIsFailed() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            dialer.dials
                .last()
                .answer
                .complete(PttDialEnd.ServiceAbsent)
            runCurrent()
            advanceTimeBy(PttLinkPolicy.FAILURE_BASE_MS)
            runCurrent()
            dialer.dials
                .last()
                .answer
                .complete(PttDialEnd.ServiceAbsent)
            runCurrent()
            assertEquals(PttLinkState.FAILED, s.state.value)
            advanceTimeBy(PttLinkPolicy.FAILURE_CAP_MS * 4)
            runCurrent()
            assertEquals(2, dialer.dials.size)
        }

    @Test
    fun anAdapterBounceUnderALiveLinkEndsItAndReRegisters() =
        runTest {
            dialer.bondedNow = true // its bond record survives the restart, so it re-registers at once
            val (session, events) = session()
            session.arm(puck)
            runCurrent()
            val link = open(PttLinkItem.Subscribed(1L), PttLinkItem.Notified(PttPress.Down, 2L))
            // A fast off→on: the level never reads false, only the STATE_ON count moves, and the stack says nothing.
            dialer.adapterOnEdges.value = 1L
            runCurrent()
            assertEquals(listOf(PttButtonEvent.LinkUp(1L), PttButtonEvent.Down(2L), PttButtonEvent.LinkLost(0L)), events)
            assertEquals(1, link.closes)
            assertEquals(
                PttDialMode.BACKGROUND,
                dialer.dials
                    .last()
                    .request.mode,
            )
            assertEquals(2, dialer.dials.size)
        }

    @Test
    fun anAdapterBounceUnderABackgroundWaitReRegisters() =
        runTest {
            dialer.bondedNow = true // its bond record survives the restart, so it re-registers at once
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            dialer.dials
                .last()
                .answer
                .complete(PttDialEnd.TimedOut)
            runCurrent()
            val closes = dialer.closeAlls
            dialer.adapterOnEdges.value = 1L
            runCurrent()
            assertEquals(3, dialer.dials.size)
            assertEquals(
                PttDialMode.BACKGROUND,
                dialer.dials
                    .last()
                    .request.mode,
            )
            assertTrue("the stale registration was closed", dialer.closeAlls > closes)
        }

    @Test
    fun theAdapterGoingOffParksUntilItIsBack() =
        runTest {
            dialer.bondedNow = true // its bond record survives the restart, so it re-registers at once
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            dialer.dials
                .last()
                .answer
                .complete(PttDialEnd.TimedOut)
            runCurrent()
            dialer.adapterOn.value = false
            runCurrent()
            advanceTimeBy(PttLinkPolicy.FAILURE_CAP_MS)
            runCurrent()
            assertEquals("no dial while off", 2, dialer.dials.size)
            assertEquals(PttLinkState.WAITING, s.state.value)
            dialer.adapterOn.value = true
            dialer.adapterOnEdges.value = 1L
            runCurrent()
            assertEquals(3, dialer.dials.size)
            assertEquals(
                PttDialMode.BACKGROUND,
                dialer.dials
                    .last()
                    .request.mode,
            )
        }

    @Test
    fun aSightingCutsABackgroundWaitShortForOneDirectDial() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            advanceTimeBy(PttLinkPolicy.SIGHTING_DIAL_GAP_MS)
            dialer.dials
                .last()
                .answer
                .complete(PttDialEnd.TimedOut)
            runCurrent()
            s.advertising()
            runCurrent()
            assertEquals(3, dialer.dials.size)
            assertEquals(
                PttDialMode.DIRECT,
                dialer.dials
                    .last()
                    .request.mode,
            )
            dialer.dials
                .last()
                .answer
                .complete(PttDialEnd.TimedOut)
            runCurrent()
            // A second sighting inside the gap earns nothing.
            s.advertising()
            runCurrent()
            assertEquals(4, dialer.dials.size)
            assertEquals(
                PttDialMode.BACKGROUND,
                dialer.dials
                    .last()
                    .request.mode,
            )
        }

    @Test
    fun aSightingOnceThePuckHasConnectedLeavesTheSetupAlone() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            advanceTimeBy(PttLinkPolicy.SIGHTING_DIAL_GAP_MS)
            dialer.dials
                .last()
                .answer
                .complete(PttDialEnd.TimedOut)
            runCurrent()
            dialer.dials.last().onConnected() // autoConnect linked; the setup runs
            s.advertising()
            runCurrent()
            assertEquals(2, dialer.dials.size)
        }

    @Test
    fun aRandomAddressBeforeApi33WaitsForASightingAndNeverRegisters() =
        runTest {
            val (s, _) = session(sdk = 31)
            s.arm(PttDeviceRef("C4:00:00:00:00:01", PttLinkPolicy.ADDRESS_TYPE_RANDOM, "hm10"))
            runCurrent()
            assertEquals(0, dialer.dials.size)
            assertEquals(PttLinkState.WAITING, s.state.value)
            s.advertising()
            runCurrent()
            assertEquals(
                PttDialMode.DIRECT,
                dialer.dials
                    .single()
                    .request.mode,
            )
            assertEquals(
                "the stack looks the type up itself",
                null,
                dialer.dials
                    .single()
                    .request.leAddressType,
            )
            dialer.dials
                .last()
                .answer
                .complete(PttDialEnd.TimedOut)
            runCurrent()
            advanceTimeBy(PttLinkPolicy.BACKGROUND_WINDOW_MS)
            runCurrent()
            assertEquals("no background registration under a guessed type", 1, dialer.dials.size)
        }

    @Test
    fun onApi33TheAddressTypeIsDialled() =
        runTest {
            val (s, _) = session(sdk = 33)
            s.arm(puck)
            runCurrent()
            assertEquals(
                PttLinkPolicy.ADDRESS_TYPE_PUBLIC,
                dialer.dials
                    .single()
                    .request.leAddressType,
            )
        }

    @Test
    fun aPuckBondedAtArmMustStayBonded() =
        runTest {
            dialer.bondedNow = true
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            assertTrue(
                dialer.dials
                    .single()
                    .request.requireBond,
            )
        }

    @Test
    fun anUnfollowableAddressFailsWithoutADial() =
        runTest {
            val (s, _) = session()
            s.arm(PttDeviceRef("44:00:00:00:00:01", PttLinkPolicy.ADDRESS_TYPE_RANDOM, "hm10"))
            runCurrent()
            assertEquals(PttLinkState.FAILED, s.state.value)
            assertEquals(0, dialer.dials.size)
        }

    /** Arms [device] and takes it to a background registration. */
    private fun TestScope.registered(device: PttDeviceRef = puck): PttLinkSession {
        val (s, _) = session()
        s.arm(device)
        runCurrent()
        answer(PttDialEnd.TimedOut)
        runCurrent()
        assertEquals(PttDialMode.BACKGROUND, lastRequest().mode)
        return s
    }

    private fun TestScope.drop() {
        answer(PttDialEnd.DroppedByStack)
        runCurrent()
    }

    @Test
    fun aDroppedRegistrationIsMadeAfreshWithinSecondsAndSaysNoSlot() =
        runTest {
            val s = registered()
            assertEquals("only the armed puck's edges are followed", puck.address, dialer.watched)
            drop()
            assertEquals(PttLinkState.NO_SLOT, s.state.value)
            assertTrue("new mesh dials wait", slots.hushed())
            assertTrue("the first drop asks for a slot", slots.pendingAsk() != null)
            assertEquals(2, dialer.dials.size)
            advanceTimeBy(PttLinkPolicy.DROP_BASE_MS)
            runCurrent()
            assertEquals(3, dialer.dials.size)
            assertEquals(PttDialMode.BACKGROUND, lastRequest().mode)
            assertEquals("the new registration does not say otherwise", PttLinkState.NO_SLOT, s.state.value)
            drop()
            // Drop after drop it never becomes an address the stack can't place: no sighting scan, and it keeps trying.
            repeat(6) {
                advanceTimeBy(PttLinkPolicy.DROP_CAP_MS)
                runCurrent()
                drop()
            }
            assertEquals(9, dialer.dials.size)
            assertTrue(dialer.scans.isEmpty())
        }

    @Test
    fun aFreedSlotRegistersAtOnceAndEndsTheRun() =
        runTest {
            val s = registered()
            repeat(3) {
                drop()
                advanceTimeBy(PttLinkPolicy.dropWaitMs(it + 1))
                runCurrent()
            }
            drop()
            val dials = dialer.dials.size
            checkNotNull(slots.onShed("6A:00:00:00:00:01", 6))
            runCurrent()
            assertEquals("the fourth drop waits 8 s", dials, dialer.dials.size)
            assertEquals(PttLinkState.NO_SLOT, s.state.value)
            val runs = dialer.runsOver
            slots.onAclDown("6A:00:00:00:00:01")
            runCurrent()
            assertEquals("registered on the signal", dials + 1, dialer.dials.size)
            assertEquals("that press was lost: hold it again", PttLinkState.SLOT_FREED, s.state.value)
            assertEquals("the wake lock goes with that registration", runs + 1, dialer.runsOver)
            assertEquals("and only once it is made", dials + 1, dialer.releases.last())
            // Another app took the slot: the run starts over, and no second link is asked for.
            drop()
            advanceTimeBy(PttLinkPolicy.DROP_BASE_MS)
            runCurrent()
            assertEquals("a first drop's wait again", dials + 2, dialer.dials.size)
            drop()
            assertEquals(null, slots.pendingAsk())
            assertEquals(5, slots.cap(null))
            assertEquals("nothing more is freed, so the next press is the advice", PttLinkState.SLOT_FREED, s.state.value)
        }

    @Test
    fun aSlotFreedUnderAStandingRegistrationLeavesItStanding() =
        runTest {
            val s = registered()
            drop()
            advanceTimeBy(PttLinkPolicy.DROP_BASE_MS)
            runCurrent()
            drop()
            checkNotNull(slots.onShed(null, 6))
            advanceTimeBy(2 * PttLinkPolicy.DROP_BASE_MS)
            runCurrent()
            val dials = dialer.dials.size
            assertEquals(PttLinkState.NO_SLOT, s.state.value)
            slots.onOverdue(1L)
            runCurrent()
            assertEquals(PttLinkState.SLOT_FREED, s.state.value)
            assertEquals(dials, dialer.dials.size)
            open(PttLinkItem.Subscribed(1L))
            assertEquals(PttLinkState.CONNECTED, s.state.value)
            assertEquals("the mesh stays a link smaller", 5, slots.cap(null))
        }

    @Test
    fun aDropWhoseVerdictTrailsTheFreedSlotRegistersAtOnce() =
        runTest {
            val s = registered()
            drop()
            advanceTimeBy(PttLinkPolicy.DROP_BASE_MS)
            runCurrent()
            drop()
            checkNotNull(slots.onShed(null, 6))
            advanceTimeBy(2 * PttLinkPolicy.DROP_BASE_MS)
            runCurrent()
            val dials = dialer.dials.size
            // The stack dropped this registration too; its two seconds end just after the slot is freed.
            slots.onOverdue(1L)
            runCurrent()
            val runs = dialer.runsOver
            advanceTimeBy(PttLinkPolicy.FREED_EXCUSE_MS)
            drop()
            assertEquals("registered with no wait", dials + 1, dialer.dials.size)
            assertEquals("the wake lock goes with it", runs + 1, dialer.runsOver)
            assertEquals("and only once it is made", dials + 1, dialer.releases.last())
            assertEquals("the press it was is lost all the same", PttLinkState.SLOT_FREED, s.state.value)
            drop()
            assertEquals("the next one meets the link already given up", PttLinkState.SLOT_FREED, s.state.value)
            assertEquals(dials + 1, dialer.dials.size)
        }

    @Test
    fun aDropWellAfterTheFreedSlotIsADropLikeAnyOther() =
        runTest {
            // A read of the mesh's own gave its entry back, so no link went and no budget is held: the table may fill again.
            val s = registered()
            drop()
            checkNotNull(slots.awaitDown(setOf("6A:00:00:00:00:01")))
            advanceTimeBy(PttLinkPolicy.DROP_BASE_MS)
            runCurrent()
            slots.onAclDown("6A:00:00:00:00:01")
            runCurrent()
            assertEquals(PttLinkState.SLOT_FREED, s.state.value)
            assertEquals(null, slots.pendingAsk())
            val dials = dialer.dials.size
            advanceTimeBy(PttLinkPolicy.FREED_EXCUSE_MS + 1)
            drop()
            assertEquals(PttLinkState.NO_SLOT, s.state.value)
            assertTrue("this press asks, not the one after it", slots.pendingAsk() != null)
            assertEquals("and waits like a first drop", dials, dialer.dials.size)
        }

    @Test
    fun aDropOnceTheLinkIsGivenUpSaysHoldAgainNotNoSlot() =
        runTest {
            // Trial 2026-12-25: the shed peer re-dials, is refused at the cap, and its ACL holds the freed entry ~7 s, so the
            // second press can meet a full table too. The mesh gives nothing more, so no freed slot comes to clear NO_SLOT.
            val s = registered()
            drop()
            val overdue = checkNotNull(slots.onShed(null, 6))
            runCurrent()
            assertEquals("the budget is taken before the entry is free", PttLinkState.NO_SLOT, s.state.value)
            advanceTimeBy(PttLinkPolicy.DROP_BASE_MS)
            runCurrent()
            assertEquals("a registration in that gap still says room is being made", PttLinkState.NO_SLOT, s.state.value)
            slots.onOverdue(overdue)
            runCurrent()
            assertEquals(PttLinkState.SLOT_FREED, s.state.value)
            advanceTimeBy(PttLinkPolicy.FREED_EXCUSE_MS + 1)
            drop()
            assertEquals(PttLinkState.SLOT_FREED, s.state.value)
            assertEquals("nothing more is asked", null, slots.pendingAsk())
            advanceTimeBy(PttLinkPolicy.DROP_BASE_MS + BleSlotReserve.ASK_MS)
            runCurrent()
            assertEquals("over the next registration, and past an ask's time", PttLinkState.SLOT_FREED, s.state.value)
            open(PttLinkItem.Subscribed(1L))
            assertEquals(PttLinkState.CONNECTED, s.state.value)
            answerDisconnect()
            runCurrent()
            assertEquals("a link clears it", PttLinkState.WAITING, s.state.value)
        }

    @Test
    fun aFreedSlotHoldsOverADirectDialUntilTheStackRestarts() =
        runTest {
            val s = registered()
            drop()
            slots.onOverdue(checkNotNull(slots.onShed(null, 6)))
            runCurrent()
            assertEquals(PttLinkState.SLOT_FREED, s.state.value)
            advanceTimeBy(PttLinkPolicy.SIGHTING_DIAL_GAP_MS)
            s.advertising()
            runCurrent()
            assertEquals(PttDialMode.DIRECT, lastRequest().mode)
            assertEquals("a direct dial never says DIALING over it", PttLinkState.SLOT_FREED, s.state.value)
            answer(PttDialEnd.TimedOut)
            runCurrent()
            assertEquals("nor does the wait after it", PttLinkState.SLOT_FREED, s.state.value)
            dialer.adapterOnEdges.value = 1L
            runCurrent()
            assertEquals("the stack's table went with the restart", PttLinkState.WAITING, s.state.value)
        }

    @Test
    fun theAdapterGoingOffClearsAFreedSlot() =
        runTest {
            val s = registered()
            drop()
            slots.onOverdue(checkNotNull(slots.onShed(null, 6)))
            runCurrent()
            assertEquals(PttLinkState.SLOT_FREED, s.state.value)
            dialer.adapterOn.value = false
            runCurrent()
            assertEquals(PttLinkState.WAITING, s.state.value)
            dialer.adapterOn.value = true
            runCurrent()
            assertEquals(PttLinkState.WAITING, s.state.value)
        }

    @Test
    fun anAskThatLapsedNoLongerSaysRoomIsBeingMade() =
        runTest {
            // No link could go (the last one, or all spared): nothing is freed, and the next press asks again.
            val s = registered()
            drop()
            assertEquals(PttLinkState.NO_SLOT, s.state.value)
            advanceTimeBy(BleSlotReserve.ASK_MS - 1)
            runCurrent()
            assertEquals(PttLinkState.NO_SLOT, s.state.value)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(PttLinkState.WAITING, s.state.value)
            drop()
            assertEquals(PttLinkState.NO_SLOT, s.state.value)
            assertTrue(slots.pendingAsk() != null)
        }

    @Test
    fun aShedWhoseFreedSignalNeverCameStopsSayingNoSlot() =
        runTest {
            // The transport stopped inside the shed's 8 s: its overdue check never ran, and the reserve outlives it.
            val s = registered()
            drop()
            checkNotNull(slots.onShed(null, 6))
            advanceTimeBy(BleSlotReserve.FREED_OVERDUE_MS - 1)
            runCurrent()
            assertEquals(PttLinkState.NO_SLOT, s.state.value)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(PttLinkState.SLOT_FREED, s.state.value)
        }

    @Test
    fun aLinkEndsTheRunOfDrops() =
        runTest {
            val s = registered()
            drop()
            advanceTimeBy(PttLinkPolicy.DROP_BASE_MS)
            runCurrent()
            val runs = dialer.runsOver
            open(PttLinkItem.Subscribed(1L))
            assertEquals(PttLinkState.CONNECTED, s.state.value)
            assertEquals(runs + 1, dialer.runsOver)
            answerDisconnect()
            runCurrent()
            assertEquals(PttLinkState.WAITING, s.state.value)
            drop()
            advanceTimeBy(PttLinkPolicy.DROP_BASE_MS)
            runCurrent()
            assertEquals("a first drop's wait again", 5, dialer.dials.size)
        }

    @Test
    fun aBounceDuringTheGraceStaysABounce() =
        runTest {
            dialer.bondedNow = true
            val s = registered()
            // The stack restarted inside the two seconds: its count and the dial's verdict are read in one step.
            dialer.adapterOnEdges.value = 1L
            answer(PttDialEnd.DroppedByStack)
            runCurrent()
            assertEquals(PttLinkState.WAITING, s.state.value)
            assertFalse("nothing is asked of the mesh", slots.hushed())
            assertEquals("registered again at once", 3, dialer.dials.size)
        }

    @Test
    fun aPuckThatNeedsASightingIsDialledDirectAgainAfterADrop() =
        runTest {
            val (s, _) = session()
            s.arm(PttDeviceRef("F4:84:4C:41:19:D9", null, "hm10"))
            runCurrent()
            scanned(PttSight.HIT)
            runCurrent()
            val scans = dialer.scans.size
            drop()
            advanceTimeBy(PttLinkPolicy.DROP_BASE_MS)
            runCurrent()
            assertEquals(2, dialer.dials.size)
            assertEquals(PttDialMode.DIRECT, lastRequest().mode)
            assertEquals("no scan in between", scans, dialer.scans.size)
            assertEquals(PttLinkState.NO_SLOT, s.state.value)
        }

    @Test
    fun aDisarmAReArmAndATerminalEndGiveTheSlotBack() =
        runTest {
            val s = registered()

            fun shed() {
                slots.onDrop()
                checkNotNull(slots.onShed(null, 6))
                assertEquals(5, slots.cap(null))
            }
            shed()
            s.disarm()
            assertEquals(null, slots.cap(null))
            assertEquals(null, dialer.watched)
            s.arm(puck)
            runCurrent()
            shed()
            s.arm(puck)
            runCurrent()
            assertEquals("a re-arm starts with the whole budget", null, slots.cap(null))
            assertEquals(puck.address, dialer.watched)
            shed()
            answer(PttDialEnd.NeedsPairing(5))
            runCurrent()
            assertEquals(PttLinkState.NEEDS_PAIRING, s.state.value)
            assertEquals(null, slots.cap(null))
            s.arm(puck)
            runCurrent()
            shed()
            answer(PttDialEnd.Unsupported)
            runCurrent()
            assertEquals(PttLinkState.FAILED, s.state.value)
            assertEquals(null, slots.cap(null))
        }

    @Test
    fun anArmedPuckWithAFreeSlotAsksNothingOfTheMesh() =
        runTest {
            val before = BleSlotReserve { 0L }.hold.value
            val s = registered()
            open(PttLinkItem.Subscribed(1L))
            answerDisconnect()
            runCurrent()
            answer(PttDialEnd.Refused(133)) // a refusal is not a drop
            runCurrent()
            assertEquals(before, slots.hold.value)
            s.disarm()
            assertEquals(before, slots.hold.value)
        }

    @Test
    fun disarmClosesTheClientAndDropsWhatTheOldArmQueued() =
        runTest {
            val (s, got) = session()
            s.arm(puck)
            runCurrent()
            open(PttLinkItem.Subscribed(1L))
            val d = dialer.dials.last()
            val closes = dialer.closeAlls
            // A press queued in the same instant as the disarm, before the collector ran.
            d.inbox.trySend(PttLinkItem.Notified(PttPress.Down, 9L))
            s.disarm()
            runCurrent()
            assertEquals(closes + 1, dialer.closeAlls)
            assertEquals(PttLinkState.IDLE, s.state.value)
            assertEquals(null, s.battery.value)
            assertTrue("nothing after the disarm: $got", got.none { it is PttButtonEvent.Down })
            advanceTimeBy(PttLinkPolicy.BACKGROUND_WINDOW_MS * 2)
            runCurrent()
            assertEquals("no dial after a disarm", 1, dialer.dials.size)
        }

    @Test
    fun aDisarmedSessionNeverDialsAgainButAReArmDoes() =
        runTest {
            val (s, _) = session()
            s.arm(puck)
            runCurrent()
            s.disarm()
            runCurrent()
            s.arm(puck)
            runCurrent()
            assertEquals(2, dialer.dials.size)
            assertEquals(
                PttDialMode.DIRECT,
                dialer.dials
                    .last()
                    .request.mode,
            )
            dialer.dials
                .first()
                .answer
                .complete(PttDialEnd.TimedOut) // the old generation's late answer
            runCurrent()
            assertEquals(2, dialer.dials.size)
            assertEquals(PttLinkState.DIALING, s.state.value)
        }
}
