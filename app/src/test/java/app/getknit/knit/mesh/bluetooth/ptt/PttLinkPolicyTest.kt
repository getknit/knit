package app.getknit.knit.mesh.bluetooth.ptt

import app.getknit.knit.mesh.bluetooth.BleSlotReserve.Room
import app.getknit.knit.mesh.bluetooth.LinkParams
import app.getknit.knit.mesh.bluetooth.ptt.PttLinkPolicy.Step
import app.getknit.knit.ptt.PttButtonEvent
import app.getknit.knit.ptt.PttDeviceRef
import app.getknit.knit.ptt.PttLinkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The PTT button link's dial rules (GitHub #71, after ADR 2026-09.hp88) and the order its events leave in. A refusal at
 * once backs off and never loops; only a window that ran out goes straight to a background registration; pairing and
 * an unknown puck are terminal.
 */
class PttLinkPolicyTest {
    private fun after(
        end: PttDialEnd,
        mode: PttDialMode = PttDialMode.BACKGROUND,
        elapsedMs: Long = 0L,
        failures: Int = 0,
        absent: Int = 0,
        fast: Int = 0,
        drops: Int = 0,
    ) = PttLinkPolicy.after(end, mode, elapsedMs, failures, absent, fast, drops)

    @Test
    fun sparseParametersAreJudgedOnListensPerTimeoutNotOneLatency() {
        fun sparse(
            intervalUs: Int,
            latency: Int,
            timeoutMs: Int,
        ) = PttLinkPolicy.paramsTooSparse(LinkParams(intervalUs, latency, timeoutMs))
        // The BS-PTT's own requests on the P9, which dropped idle links (2026-12-15 17:06, 2026-12-22 02:30).
        assertTrue(sparse(90_000, 19, 6_000))
        assertTrue(sparse(97_500, 19, 6_000))
        // LOW_POWER as the P9 (Android 17) reads it, across its 100–125 ms range, and with an older stack's latency 2.
        assertFalse(sparse(120_000, 7, 5_000))
        assertFalse(sparse(123_750, 7, 5_000))
        assertFalse(sparse(125_000, 7, 5_000))
        assertFalse(sparse(125_000, 2, 5_000))
        // The same latency 19 with room under its timeout is kept; latency 0 with too little is not.
        assertFalse(sparse(30_000, 19, 6_000))
        assertTrue(sparse(1_000_000, 0, 3_000))
        // The edge: exactly PARAMS_MIN_LISTENS listens in a timeout is enough.
        assertFalse(sparse(125_000, 9, 5_000))
        assertTrue(sparse(125_000, 9, 4_990))
        // Numbers a stack should never report are not a reason to ask.
        assertFalse(sparse(0, 0, 5_000))
        assertFalse(sparse(120_000, 7, 0))
    }

    @Test
    fun aDropMovesNoOtherStreakAndWaitsLongerPerDropInItsRun() {
        assertEquals(
            Step.Retry(PttDialMode.BACKGROUND, 1_000L, failures = 3, serviceAbsent = 1, fastRefusals = 1),
            after(PttDialEnd.DroppedByStack, PttDialMode.DIRECT, failures = 3, absent = 1, fast = 1, drops = 1),
        )
        val waits = (1..7).map { PttLinkPolicy.dropWaitMs(it) }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), waits)
    }

    @Test
    fun aRunOfDropsEndsAfterAMinuteWithoutOne() {
        val run = PttDropRun()
        assertEquals(1, run.onDrop(5_000))
        assertEquals(2, run.onDrop(64_999))
        assertEquals("a minute since the last one", 1, run.onDrop(124_999))
        run.reset()
        assertEquals(1, run.onDrop(125_000))
    }

    @Test
    fun theWakeLockIsTakenOncePerRun() {
        val wake = PttWakeOnce()
        assertEquals(listOf(true, false, false), listOf(100_000L, 103_000L, 150_000L).map(wake::take))
        wake.over()
        assertEquals("the run ended in a link or a freed slot", listOf(true, false), listOf(151_000L, 152_000L).map(wake::take))
        assertEquals("or with a minute of quiet", true, wake.take(212_000L))
    }

    @Test
    fun aWindowThatRanOutRegistersInTheBackgroundAtOnce() {
        assertEquals(Step.Retry(PttDialMode.BACKGROUND, 0L, 2, 0), after(PttDialEnd.TimedOut, PttDialMode.DIRECT, 10_000L, failures = 2))
        assertEquals(Step.Retry(PttDialMode.BACKGROUND, 0L, 0, 0), after(PttDialEnd.TimedOut, PttDialMode.BACKGROUND, 1_800_000L))
    }

    @Test
    fun aRefusalAtOnceIsAFailureAndBacksOff() {
        // The P9's 147, or a 133 for an address the stack can't place, arriving inside the instant window.
        assertEquals(Step.Retry(PttDialMode.BACKGROUND, 5_000L, 1, 0), after(PttDialEnd.Refused(133), PttDialMode.DIRECT, 40L))
        assertEquals(
            "a background refusal at once starts a run",
            Step.Retry(PttDialMode.BACKGROUND, 10_000L, 2, 0, fastRefusals = 1),
            after(PttDialEnd.Refused(147), PttDialMode.BACKGROUND, 40L, failures = 1),
        )
    }

    @Test
    fun aRunOfBackgroundRefusalsAtOnceWaitsForASighting() {
        // An uncached address (hp88's 133): the second in a row stops registering and asks for a sighting.
        assertEquals(
            Step.AwaitSighting(failures = 2, serviceAbsent = 0),
            after(PttDialEnd.Refused(133), PttDialMode.BACKGROUND, 40L, failures = 1, fast = 1),
        )
        // Its neighbours: a late refusal, or anything else in between, breaks the run.
        assertEquals(
            Step.Retry(PttDialMode.BACKGROUND, 10_000L, 2, 0),
            after(PttDialEnd.Refused(133), PttDialMode.BACKGROUND, 5_000L, failures = 1, fast = 1),
        )
        assertEquals(Step.Retry(PttDialMode.BACKGROUND, 0L, 1, 0), after(PttDialEnd.TimedOut, failures = 1, fast = 1))
        assertEquals(
            "a direct dial refused at once is a plain failure",
            Step.Retry(PttDialMode.BACKGROUND, 10_000L, 2, 0),
            after(PttDialEnd.Refused(133), PttDialMode.DIRECT, 40L, failures = 1, fast = 1),
        )
    }

    @Test
    fun aSightingDialThatRanOutIsAFailureForTheBackoff() {
        assertTrue(PttLinkPolicy.sightingDialFailed(PttDialEnd.TimedOut, 10_000L))
        assertTrue("the stack's own window", PttLinkPolicy.sightingDialFailed(PttDialEnd.Refused(147), 30_000L))
        assertFalse("an instant refusal is counted by after() already", PttLinkPolicy.sightingDialFailed(PttDialEnd.Refused(133), 40L))
        assertFalse(PttLinkPolicy.sightingDialFailed(PttDialEnd.SetupFailed("subscribe", 133), 4_000L))
        // And the backoff gates both the dial and the scan that would earn it.
        assertFalse(PttLinkPolicy.sightingDial(now = 50_000L, lastDirectAt = 0L, notBefore = 50_001L))
        assertTrue(PttLinkPolicy.sightingDial(now = 50_001L, lastDirectAt = 0L, notBefore = 50_001L))
        assertEquals(80_000L, PttLinkPolicy.scanWaitMs(now = 0L, lastStartAt = 0L, notBefore = 80_000L))
        assertEquals(PttLinkPolicy.SCAN_START_GAP_MS, PttLinkPolicy.scanWaitMs(now = 0L, lastStartAt = 0L, notBefore = 5_000L))
    }

    @Test
    fun sightingScansStartAtMostOncePerGap() {
        assertEquals(0L, PttLinkPolicy.scanWaitMs(now = 5L, lastStartAt = null))
        assertEquals(PttLinkPolicy.SCAN_START_GAP_MS - 1_000L, PttLinkPolicy.scanWaitMs(now = 1_000L, lastStartAt = 0L))
        assertEquals(0L, PttLinkPolicy.scanWaitMs(now = PttLinkPolicy.SCAN_START_GAP_MS, lastStartAt = 0L))
        assertTrue("one start a minute leaves the mesh its budget", PttLinkPolicy.SCAN_START_GAP_MS >= 30_000L)
        assertTrue("short of the 30-minute opportunistic demotion", PttLinkPolicy.SCAN_WINDOW_MS < 30 * 60_000L)
    }

    @Test
    fun aDirectDialTheStackEndedAfterItsOwnWindowRanOutLikeATimeout() {
        // The neighbour of the instant refusal: same status, but at the stack's 30 s.
        assertEquals(Step.Retry(PttDialMode.BACKGROUND, 0L, 0, 0), after(PttDialEnd.Refused(147), PttDialMode.DIRECT, 30_000L))
        assertEquals(
            "a background refusal is the stack saying no however late",
            Step.Retry(PttDialMode.BACKGROUND, 5_000L, 1, 0),
            after(PttDialEnd.Refused(133), PttDialMode.BACKGROUND, 600_000L),
        )
    }

    @Test
    fun setupFailuresAndAnAdapterOffDialBackOff() {
        listOf(PttDialEnd.NotStarted, PttDialEnd.AdapterOff, PttDialEnd.SetupFailed("subscribe", 133)).forEach {
            assertEquals("$it", Step.Retry(PttDialMode.BACKGROUND, 5_000L, 1, 0), after(it))
        }
    }

    @Test
    fun pairingIsTerminal() {
        PttLinkPolicy.AUTH_STATUSES.forEach {
            assertEquals(Step.Terminal(PttLinkState.NEEDS_PAIRING), after(PttDialEnd.NeedsPairing(it)))
            assertTrue(PttLinkPolicy.needsPairing(it))
        }
        assertFalse(PttLinkPolicy.needsPairing(133))
        assertEquals(setOf(5, 15, 137), PttLinkPolicy.AUTH_STATUSES)
    }

    @Test
    fun aPuckWithNoButtonServiceTwiceInARowIsNotFollowed() {
        assertEquals(Step.Retry(PttDialMode.BACKGROUND, 5_000L, 1, 1), after(PttDialEnd.ServiceAbsent))
        assertEquals(Step.Terminal(PttLinkState.FAILED), after(PttDialEnd.ServiceAbsent, failures = 1, absent = 1))
        assertEquals(Step.Terminal(PttLinkState.FAILED), after(PttDialEnd.NoHardware))
        assertEquals(Step.Terminal(PttLinkState.FAILED), after(PttDialEnd.Unsupported))
    }

    @Test
    fun theBackoffDoublesToItsCap() {
        assertEquals(0L, PttLinkPolicy.backoffMs(0))
        assertEquals(
            listOf(5_000L, 10_000L, 20_000L, 40_000L, 80_000L, 160_000L, 300_000L, 300_000L),
            (1..8).map { PttLinkPolicy.backoffMs(it) },
        )
        assertEquals(300_000L, PttLinkPolicy.backoffMs(1_000))
    }

    @Test
    fun aSightingEarnsADirectDialAtMostOncePerGap() {
        assertTrue(PttLinkPolicy.sightingDial(now = 1_000L, lastDirectAt = null))
        assertFalse(PttLinkPolicy.sightingDial(now = 29_999L, lastDirectAt = 0L))
        assertTrue(PttLinkPolicy.sightingDial(now = 30_000L, lastDirectAt = 0L))
    }

    @Test
    fun theAddressTypeIsNamedOnApi33AndUp() {
        assertEquals(PttLinkPolicy.ADDRESS_TYPE_PUBLIC, PttLinkPolicy.leAddressType(33, PttLinkPolicy.ADDRESS_TYPE_PUBLIC))
        assertEquals(PttLinkPolicy.ADDRESS_TYPE_RANDOM, PttLinkPolicy.leAddressType(37, PttLinkPolicy.ADDRESS_TYPE_RANDOM))
        assertNull(PttLinkPolicy.leAddressType(32, PttLinkPolicy.ADDRESS_TYPE_PUBLIC))
        assertNull(PttLinkPolicy.leAddressType(37, null))
        assertNull("anonymous / unknown types are the stack's to look up", PttLinkPolicy.leAddressType(37, 0xFFFF))
    }

    @Test
    fun aRandomAddressBefore33WaitsForASighting() {
        val random = PttLinkPolicy.ADDRESS_TYPE_RANDOM
        assertTrue(PttLinkPolicy.needsSighting(32, random, bonded = false))
        assertFalse(PttLinkPolicy.needsSighting(33, random, bonded = false))
        assertFalse(PttLinkPolicy.needsSighting(29, PttLinkPolicy.ADDRESS_TYPE_PUBLIC, bonded = false))
        assertFalse("a bond record carries the type", PttLinkPolicy.needsSighting(32, random, bonded = true))
    }

    @Test
    fun anUnknownAddressTypeWaitsForASightingOnEveryApi() {
        listOf(29, 32, 33, 37).forEach { sdk ->
            assertTrue("$sdk", PttLinkPolicy.needsSighting(sdk, null, bonded = false))
            assertFalse("$sdk bonded", PttLinkPolicy.needsSighting(sdk, null, bonded = true))
        }
    }

    @Test
    fun onlyAStaticOrBondedAddressIsFollowed() {
        val random = PttLinkPolicy.ADDRESS_TYPE_RANDOM
        assertTrue("the BS-PTT's public address", PttLinkPolicy.addressUsable("F4:84:4C:41:19:D9", 0, bonded = false))
        assertTrue("static random: top bits 11", PttLinkPolicy.addressUsable("C4:00:00:00:00:01", random, bonded = false))
        assertFalse("resolvable private: top bits 01", PttLinkPolicy.addressUsable("44:00:00:00:00:01", random, bonded = false))
        assertTrue("a bonded RPA is the stack's to resolve", PttLinkPolicy.addressUsable("44:00:00:00:00:01", random, bonded = true))
        assertFalse("non-resolvable: top bits 00", PttLinkPolicy.addressUsable("04:00:00:00:00:01", random, bonded = false))
        assertTrue("type unknown: the stack's call", PttLinkPolicy.addressUsable("44:00:00:00:00:01", null, bonded = false))
        assertFalse(PttLinkPolicy.addressUsable("F4:84:4C:41:19", 0, bonded = false))
        assertFalse(PttLinkPolicy.addressUsable("F4:84:4C:41:19:ZZ", 0, bonded = false))
        assertFalse(PttLinkPolicy.addressUsable("", null, bonded = false))
    }

    @Test
    fun aLogLineCarriesTheLastTwoOctetsAtMost() {
        assertEquals("…19:D9", PttLinkPolicy.tail("F4:84:4C:41:19:D9"))
    }

    // PttEventOrder

    @Test
    fun thePressThatWokeThePuckLeavesAfterLinkUp() {
        val order = PttEventOrder()
        // The state notify beat the CCCD write's own callback onto the binder thread.
        assertEquals(emptyList<PttButtonEvent>(), order.take(PttLinkItem.Notified(PttPress.Down, 10L)))
        assertEquals(listOf(PttButtonEvent.LinkUp(11L), PttButtonEvent.Down(10L)), order.take(PttLinkItem.Subscribed(11L)))
        assertEquals(
            "the read says what the notify said",
            emptyList<PttButtonEvent>(),
            order.take(PttLinkItem.StateRead(PttPress.Down, 12L)),
        )
        assertEquals(listOf(PttButtonEvent.Up(13L)), order.take(PttLinkItem.Notified(PttPress.Up, 13L)))
        assertEquals(listOf(PttButtonEvent.LinkLost(14L)), order.take(PttLinkItem.Disconnected(8, 14L)))
        assertTrue(order.ended)
        assertEquals(emptyList<PttButtonEvent>(), order.take(PttLinkItem.Notified(PttPress.Down, 15L)))
    }

    @Test
    fun aStateReadSaysDownOnlyWhenNothingElseHas() {
        val order = PttEventOrder()
        order.take(PttLinkItem.Subscribed(1L))
        assertEquals(listOf(PttButtonEvent.Down(2L)), order.take(PttLinkItem.StateRead(PttPress.Down, 2L)))
        // An up the read saw is notified; the read never sends one, nor anything it can't decode.
        val idle = PttEventOrder().also { it.take(PttLinkItem.Subscribed(1L)) }
        assertEquals(emptyList<PttButtonEvent>(), idle.take(PttLinkItem.StateRead(PttPress.Up, 2L)))
        assertEquals(emptyList<PttButtonEvent>(), idle.take(PttLinkItem.StateRead(PttPress.Other("02"), 2L)))
    }

    @Test
    fun batchedTapsKeepTheirOrderAndAnUnlistedValueIsOther() {
        val order = PttEventOrder()
        order.take(PttLinkItem.Subscribed(0L))
        // Two quick taps in one connection event on the BS-PTT: down/up/down at once, then up.
        val got =
            listOf(
                PttLinkItem.Notified(PttPress.Down, 1L),
                PttLinkItem.Notified(PttPress.Up, 1L),
                PttLinkItem.Notified(PttPress.Other("02"), 1L),
                PttLinkItem.Notified(PttPress.Down, 1L),
                PttLinkItem.Notified(PttPress.Up, 195L),
            ).flatMap { order.take(it) }
        assertEquals(
            listOf(
                PttButtonEvent.Down(1L),
                PttButtonEvent.Up(1L),
                PttButtonEvent.Other(1L, "02"),
                PttButtonEvent.Down(1L),
                PttButtonEvent.Up(195L),
            ),
            got,
        )
    }

    @Test
    fun aDialThatNeverSubscribedEndsWithoutLinkLost() {
        val order = PttEventOrder()
        order.take(PttLinkItem.Notified(PttPress.Down, 1L))
        assertEquals(emptyList<PttButtonEvent>(), order.take(PttLinkItem.Disconnected(133, 2L)))
        assertEquals("nothing held survives the end", emptyList<PttButtonEvent>(), order.take(PttLinkItem.Subscribed(3L)))
    }

    @Test
    fun whatTheLinkSaysWithNoLinkStanding() {
        fun state(
            noSlot: Boolean = false,
            freed: Boolean = false,
            room: Room = Room.NONE,
            direct: Boolean = false,
        ) = PttLinkPolicy.stateFor(noSlot, freed, room, direct)
        assertEquals(PttLinkState.WAITING, state())
        assertEquals(PttLinkState.DIALING, state(direct = true))
        assertEquals("a drop while room is made", PttLinkState.NO_SLOT, state(noSlot = true, room = Room.MAKING))
        assertEquals("over a direct dial too", PttLinkState.NO_SLOT, state(noSlot = true, room = Room.MAKING, direct = true))
        assertEquals("once the link given up freed its entry", PttLinkState.SLOT_FREED, state(noSlot = true, room = Room.KEPT))
        assertEquals(PttLinkState.SLOT_FREED, state(noSlot = true, freed = true, room = Room.KEPT, direct = true))
        assertEquals("an ask that lapsed", PttLinkState.WAITING, state(noSlot = true))
        assertEquals(PttLinkState.DIALING, state(noSlot = true, direct = true))
        assertEquals("a freed slot", PttLinkState.SLOT_FREED, state(freed = true))
        assertEquals("never DIALING over it", PttLinkState.SLOT_FREED, state(freed = true, direct = true))
        assertEquals(PttLinkState.SLOT_FREED, state(freed = true, room = Room.KEPT))
        assertEquals(
            "a drop after a slot of the mesh's own was freed asks again",
            PttLinkState.NO_SLOT,
            state(noSlot = true, freed = true, room = Room.MAKING),
        )
        assertEquals("and that ask lapsing", PttLinkState.WAITING, state(noSlot = true, freed = true))
    }

    @Test
    fun aPublicPuckIsSightedByItsAddressAlone() {
        val plan = PttLinkPolicy.sightPlan(PttDeviceRef("F4:84:4C:41:19:D9", PttLinkPolicy.ADDRESS_TYPE_PUBLIC, "hm10"))
        assertEquals(PttLinkPolicy.SightPlan(byAddress = true, services = emptyList()), plan)
        assertEquals("address", plan.label)
    }

    @Test
    fun aRandomPuckIsSightedByItsFamilysServiceNeverAPublicAddressFilter() {
        val plan = PttLinkPolicy.sightPlan(PttDeviceRef("C4:00:00:00:00:01", PttLinkPolicy.ADDRESS_TYPE_RANDOM, "hm10"))
        assertEquals(PttLinkPolicy.SightPlan(byAddress = false, services = listOf(PttProfiles.HM10.service)), plan)
        assertEquals("service", plan.label)
    }

    @Test
    fun anUnknownTypeIsSightedByAddressAndService() {
        // Every chooser result below API 35: a public puck advertising no known service is still heard.
        val plan = PttLinkPolicy.sightPlan(PttDeviceRef("F4:84:4C:41:19:D9", null, "hm10"))
        assertEquals(PttLinkPolicy.SightPlan(byAddress = true, services = listOf(PttProfiles.HM10.service)), plan)
        assertEquals("address+service", plan.label)
    }

    @Test
    fun anUnknownFamilyIsSightedByEveryFamilysService() {
        val all = PttProfiles.ALL.map { it.service }
        assertEquals(
            all,
            PttLinkPolicy.sightPlan(PttDeviceRef("C4:00:00:00:00:01", PttLinkPolicy.ADDRESS_TYPE_RANDOM, PttProfiles.AUTO)).services,
        )
        assertEquals(all, PttLinkPolicy.sightPlan(PttDeviceRef("F4:84:4C:41:19:D9", null, "gone")).services)
    }

    @Test
    fun normalizedUpperCasesTheAddressOnly() {
        assertEquals(
            PttDeviceRef("F4:84:4C:41:19:D9", 0, "hm10"),
            PttLinkPolicy.normalized(PttDeviceRef("f4:84:4c:41:19:d9", 0, "hm10")),
        )
    }
}
