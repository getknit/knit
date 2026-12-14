package app.getknit.knit.mesh.bluetooth.ptt

import app.getknit.knit.ptt.PttButtonEvent
import app.getknit.knit.ptt.PttDeviceRef
import app.getknit.knit.ptt.PttLinkState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PttLinkSession] against a scripted dialer on virtual time (GitHub #71): who dials and how, what a failure costs, what
 * an adapter bounce and a disarm leave behind, and the order events reach the controller in. The GATT half is
 * device-verified; this pins the decisions it is driven by.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PttLinkSessionTest {
    private class Dial(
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
            val d = Dial(request, inbox, onConnected, CompletableDeferred())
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
    }

    private class FakeLink : PttOpenLink {
        var closes = 0
        var lowPowers = 0

        override fun lowPower(): Boolean {
            lowPowers++
            return true
        }

        override fun close() {
            closes++
        }
    }

    private val dialer = FakeDialer()
    private val puck = PttDeviceRef("F4:84:4C:41:19:D9", PttLinkPolicy.ADDRESS_TYPE_PUBLIC, "hm10")

    private fun TestScope.session(sdk: Int = 37): Pair<PttLinkSession, MutableList<PttButtonEvent>> {
        dialer.now = { testScheduler.currentTime }
        val s = PttLinkSession(dialer, backgroundScope, { testScheduler.currentTime }, sdk) { }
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
    private fun TestScope.open(vararg items: PttLinkItem): FakeLink {
        val d = dialer.dials.last()
        d.onConnected()
        val link = FakeLink()
        items.forEach { d.inbox.trySend(it) }
        d.answer.complete(PttDialEnd.Opened(link, "hm10", battery = 53))
        runCurrent()
        return link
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
