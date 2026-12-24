package app.getknit.knit.mesh.bluetooth

import app.getknit.knit.location.ScanLocationGate
import app.getknit.knit.mesh.TransportHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android 10/11's location gate on Bluetooth scans (GitHub #72): [ScanAccessPolicy]'s table and [ScanAccess]'s reads,
 * published through [ListenerHealth] as the transport wires them. The interleavings a second thread could produce are
 * driven on one thread from inside the gate's read, which [ScanAccess] makes outside its lock, as a binder call would be.
 */
class ScanAccessTest {
    /** A gate whose answers the test sets, counting what it was asked, with a hook run inside a switch read. */
    private class FakeGate : ScanLocationGate {
        var on = true
        var allowed = true
        var switchReads = 0
        var opReads = 0
        var watches = 0
        var failSwitch = false
        var failOp = false
        var duringRead: (() -> Unit)? = null

        override fun locationOn(): Boolean {
            switchReads++
            duringRead?.let {
                duringRead = null
                it()
            }
            if (failSwitch) throw SecurityException("no location service")
            return on
        }

        override fun fineLocationAllowed(): Boolean {
            opReads++
            if (failOp) throw SecurityException("no app-ops")
            return allowed
        }

        override fun watchSwitch(onChange: () -> Unit): AutoCloseable {
            watches++
            return AutoCloseable { }
        }
    }

    private val gate = FakeGate()
    private val changes = mutableListOf<Pair<ScanBlock?, String>>()
    private val told = mutableListOf<TransportHealth>()
    private val health = ListenerHealth({ true }) { told += it }

    private fun access(sdk: Int = 30) =
        ScanAccess(sdk, gate) { block, why ->
            changes += block to why
            health.scanBlock(block)
        }.also { it.open() }

    @Test
    fun theTableBlocksOnlyApi29And30AndTheSwitchWins() {
        for (sdk in listOf(29, 30)) {
            assertEquals(ScanBlock.LOCATION_OFF, ScanAccessPolicy.block(sdk, locationOn = false, fineLocationAllowed = true))
            assertEquals(ScanBlock.LOCATION_OFF, ScanAccessPolicy.block(sdk, locationOn = false, fineLocationAllowed = false))
            assertEquals(ScanBlock.OFF_SCREEN, ScanAccessPolicy.block(sdk, locationOn = true, fineLocationAllowed = false))
            assertNull(ScanAccessPolicy.block(sdk, locationOn = true, fineLocationAllowed = true))
        }
        for (sdk in listOf(31, 33, 36)) {
            assertNull(ScanAccessPolicy.block(sdk, locationOn = false, fineLocationAllowed = false))
            assertFalse(ScanAccessPolicy.gated(sdk))
        }
    }

    @Test
    fun aWindowIsBlockedByEitherReadAndTheSwitchWins() {
        assertNull(ScanAccessPolicy.windowBlock(null, null))
        assertEquals(ScanBlock.OFF_SCREEN, ScanAccessPolicy.windowBlock(ScanBlock.OFF_SCREEN, null))
        assertEquals(ScanBlock.OFF_SCREEN, ScanAccessPolicy.windowBlock(ScanBlock.OFF_SCREEN, ScanBlock.OFF_SCREEN))
        assertEquals(ScanBlock.LOCATION_OFF, ScanAccessPolicy.windowBlock(ScanBlock.LOCATION_OFF, null))
        assertEquals(ScanBlock.LOCATION_OFF, ScanAccessPolicy.windowBlock(null, ScanBlock.LOCATION_OFF))
        assertEquals(ScanBlock.LOCATION_OFF, ScanAccessPolicy.windowBlock(ScanBlock.OFF_SCREEN, ScanBlock.LOCATION_OFF))
        assertEquals(ScanBlock.LOCATION_OFF, ScanAccessPolicy.windowBlock(ScanBlock.LOCATION_OFF, ScanBlock.OFF_SCREEN))
        // The op is fixed at startScan: refused only at the end, the window heard (the end read is the next window's).
        assertNull(ScanAccessPolicy.windowBlock(null, ScanBlock.OFF_SCREEN))
    }

    @Test
    fun aBlockedWindowIsNotCleanCountsNoMissAndNoQuietTime() {
        for (block in ScanBlock.entries) {
            val v = ScanAccessPolicy.verdict(ranClean = true, block = block, full = true, phys = ScanPhys.ONE_M)
            assertFalse("a $block window never watches for newcomers", v.clean)
            assertFalse("a $block window is no Aware miss", v.countsAsMiss)
            assertFalse("a $block window is no GATT quiet time", v.quietTime)
            assertEquals("scan blocked $block", v.why)
        }
        val clean = ScanAccessPolicy.verdict(ranClean = true, block = null, full = true, phys = ScanPhys.ALL)
        assertTrue(clean.clean && clean.countsAsMiss && clean.quietTime)
        val failed = ScanAccessPolicy.verdict(ranClean = false, block = null, full = true, phys = ScanPhys.ONE_M)
        assertFalse(failed.clean || failed.countsAsMiss)
        assertTrue("an unblocked failed scan still counts its quiet time, as before #72", failed.quietTime)
        assertEquals(NewcomerWatch.NOT_REGISTERED, failed.why)
        val coded = ScanAccessPolicy.verdict(ranClean = true, block = null, full = true, phys = ScanPhys.CODED)
        assertTrue(coded.clean)
        assertFalse(coded.countsAsMiss || coded.quietTime)
        assertFalse("a cut window is no miss", ScanAccessPolicy.verdict(true, null, full = false, ScanPhys.ONE_M).countsAsMiss)
    }

    @Test
    fun aBlockedWindowRunsNoCodedOnlyWindowAndTakesOneRereadThenTheFloor() {
        assertEquals(ScanPhys.ALL, ScanAccessPolicy.phys(ScanPhys.CODED, blocked = true))
        assertEquals(ScanPhys.ALL, ScanAccessPolicy.phys(ScanPhys.ALL, blocked = true))
        assertEquals(ScanPhys.ONE_M, ScanAccessPolicy.phys(ScanPhys.ONE_M, blocked = true))
        assertEquals(ScanPhys.CODED, ScanAccessPolicy.phys(ScanPhys.CODED, blocked = false))
        assertNull(ScanAccessPolicy.gap(null, rereadOwed = true))
        assertEquals(ScanPlan.BlockedGap.REREAD, ScanAccessPolicy.gap(ScanBlock.OFF_SCREEN, rereadOwed = true))
        assertEquals(ScanPlan.BlockedGap.FLOOR, ScanAccessPolicy.gap(ScanBlock.OFF_SCREEN, rereadOwed = false))
    }

    @Test
    fun api31AndLaterNeverCallTheGate() {
        gate.on = false
        gate.allowed = false
        val access = access(sdk = 31)
        assertFalse(access.gated)
        assertNull(access.read("window"))
        assertNull(access.watch { })
        assertEquals(0, gate.switchReads + gate.opReads + gate.watches)
        assertTrue(changes.isEmpty())
    }

    @Test
    fun theOpIsNotAskedWithTheSwitchOffAndAFailedReadIsNotBlocked() {
        val access = access()
        gate.on = false
        assertEquals(ScanBlock.LOCATION_OFF, access.read("window"))
        assertEquals(0, gate.opReads)
        gate.on = true
        gate.allowed = false
        gate.failOp = true
        assertNull("an op read that throws is allowed", access.read("window"))
        gate.failSwitch = true
        assertNull("a switch read that throws is on", access.read("window"))
        assertEquals(listOf(ScanBlock.LOCATION_OFF to "window", null to "window"), changes)
    }

    @Test
    fun healthFollowsTheOrderRadioThenSwitchThenOpThenListener() {
        var listening = true
        val order = mutableListOf<TransportHealth>()
        val h = ListenerHealth({ listening }) { order += it }
        h.radio(on = true)
        h.scanBlock(ScanBlock.OFF_SCREEN)
        h.scanBlock(ScanBlock.LOCATION_OFF)
        listening = false
        h.refresh()
        h.scanBlock(ScanBlock.OFF_SCREEN)
        h.scanBlock(null)
        h.scanBlock(ScanBlock.LOCATION_OFF)
        h.radio(on = false)
        h.radio(on = true)
        assertEquals(
            listOf(
                TransportHealth.Healthy,
                TransportHealth.ForegroundOnly,
                TransportHealth.LocationOff,
                TransportHealth.LocationOff, // no listener too: the switch still outranks it
                TransportHealth.ForegroundOnly, // the op refused outranks no listener
                TransportHealth.Degraded,
                TransportHealth.LocationOff,
                TransportHealth.Unavailable, // the radio off outranks everything, and forgets the block
                TransportHealth.Healthy, // a bring-up assumes a listener; its own read says the block again
            ),
            order,
        )
    }

    @Test
    fun aReadOvertakenByANewerReadNeverPublishes() {
        val access = access()
        health.radio(on = true)
        gate.on = false
        // Read A asks the switch; before it answers, read B begins and finishes, with the switch back on.
        gate.duringRead = {
            gate.on = true
            assertNull(access.read("location mode"))
            gate.on = false // what A's own (older) reading sees
        }
        assertEquals("A answers its own reading", ScanBlock.LOCATION_OFF, access.read("window"))
        assertNull("but B, the newer, is what stands", access.current)
        assertTrue("nothing changed: B found what stood", changes.isEmpty())
        assertEquals(TransportHealth.Healthy, told.last())
    }

    @Test
    fun aReadOvertakenByAnOffEdgeNeverPublishes() {
        val access = access()
        health.radio(on = true)
        gate.on = false
        gate.duringRead = {
            health.radio(on = false)
            access.clear("adapter off")
        }
        assertEquals(ScanBlock.LOCATION_OFF, access.read("window"))
        assertNull(access.current)
        assertEquals(TransportHealth.Unavailable, told.last())
        assertTrue(changes.isEmpty())
        // A read begun after the off edge publishes again: the radio stays the stronger word while off.
        assertEquals(ScanBlock.LOCATION_OFF, access.read("location mode"))
        assertEquals(ScanBlock.LOCATION_OFF, access.current)
        assertEquals(TransportHealth.Unavailable, told.last())
        health.radio(on = true)
        assertEquals(TransportHealth.LocationOff, told.last())
    }

    @Test
    fun stopClearsTheBlockAndNoReadPublishesUntilTheNextSession() {
        val access = access()
        health.radio(on = true)
        gate.allowed = false
        assertEquals(ScanBlock.OFF_SCREEN, access.read("bring-up"))
        assertEquals(TransportHealth.ForegroundOnly, told.last())
        access.close("stop")
        assertNull(access.current)
        assertEquals(TransportHealth.Healthy, told.last())
        assertEquals("a late window's read still answers", ScanBlock.OFF_SCREEN, access.read("window end"))
        assertNull("but publishes nothing after stop()", access.current)
        access.open()
        assertEquals(ScanBlock.OFF_SCREEN, access.read("bring-up"))
        assertEquals(ScanBlock.OFF_SCREEN, access.current)
        assertEquals(
            listOf(ScanBlock.OFF_SCREEN to "bring-up", null to "stop", ScanBlock.OFF_SCREEN to "bring-up"),
            changes,
        )
    }

    @Test
    fun anEndReadThatFindsTheOpRefusedStillPublishesIt() {
        val access = access()
        health.radio(on = true)
        gate.allowed = false
        val end = access.read("window end")
        assertNull("the window it ends heard", ScanAccessPolicy.windowBlock(null, end))
        assertEquals(ScanBlock.OFF_SCREEN, access.current)
        assertEquals(TransportHealth.ForegroundOnly, told.last())
    }

    @Test
    fun aLateReadLaunchedBeforeStopAsksNothingAndPublishesNothing() {
        val access = access()
        health.radio(on = true)
        val session = access.session()!!
        access.close("stop")
        assertNull("stopped: no session to launch under", access.session())
        gate.on = false
        val asked = gate.switchReads
        assertNull(access.read("location mode", session))
        assertEquals("it never reached the gate", asked, gate.switchReads)
        assertNull(access.current)
        // Nor after a later start(): the launch's session is gone.
        access.open()
        assertNull(access.read("heal", session))
        assertEquals(asked, gate.switchReads)
        assertNull(access.current)
        assertTrue(changes.none { it.first != null })
        // The new session's own read publishes.
        assertEquals(ScanBlock.LOCATION_OFF, access.read("heal", access.session()))
        assertEquals(ScanBlock.LOCATION_OFF, access.current)
    }

    @Test
    fun aLateReadCaughtMidAskByStopAndAStartNeverPublishes() {
        val access = access()
        health.radio(on = true)
        val session = access.session()
        gate.on = false
        gate.duringRead = {
            access.close("stop")
            access.open()
        }
        assertEquals(ScanBlock.LOCATION_OFF, access.read("location mode", session))
        assertNull(access.current)
        assertEquals(TransportHealth.Healthy, told.last())
    }

    @Test
    fun aLateReadRunAfterTheAdapterWentOffIsFreshAndTheRadioStillWins() {
        val access = access()
        health.radio(on = true)
        val session = access.session()
        health.radio(on = false)
        access.clear("adapter off")
        gate.on = false
        assertEquals(ScanBlock.LOCATION_OFF, access.read("location mode", session))
        assertEquals("a reading taken after the off edge stands", ScanBlock.LOCATION_OFF, access.current)
        assertEquals(TransportHealth.Unavailable, told.last())
    }

    @Test
    fun aChangeIsReportedUnderTheLockAndOnlyOnce() {
        lateinit var access: ScanAccess
        var held = false
        access = ScanAccess(30, gate) { _, _ -> held = Thread.holdsLock(access.lock) }
        access.open()
        gate.on = false
        access.read("window")
        assertTrue(held)
        held = false
        access.read("window end")
        assertFalse("an unchanged read reports nothing", held)
    }
}
