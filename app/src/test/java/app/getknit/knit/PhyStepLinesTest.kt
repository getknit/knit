package app.getknit.knit

import app.getknit.knit.mesh.bluetooth.CodedPhyMode
import app.getknit.knit.mesh.bluetooth.CodedPhyPolicy
import app.getknit.knit.mesh.bluetooth.LinkPhy
import app.getknit.knit.mesh.bluetooth.PhyStepper
import app.getknit.knit.mesh.bluetooth.PhyStepper.Action
import app.getknit.knit.mesh.bluetooth.PhyTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The step lines of ADR 2026-10.yvn6's 2026-12-26 amendment: [PhyStepper] steps a 1M link down after five smoothed reads
 * at −88 or weaker, or two once it is past −92, and a Coded link up after 30 s at −78; a drop at range keeps its own −82
 * ([PhyTuning.rangeDropDbm]) rather than the step-down's. The rest of the step rules are [CodedPhyPolicyTest]'s.
 */
class PhyStepLinesTest {
    private val tuning = PhyTuning()

    private fun stepper(
        phy: LinkPhy,
        vararg reads: Int,
    ): PhyStepper =
        PhyStepper { tuning }.also { s ->
            s.onPhy(phy, succeeded = true, now = 0)
            reads.forEachIndexed { i, r -> s.onRssi(r, now = i * 1_000L) }
        }

    @Test
    fun aOneMDropBetweenTheOldAndNewStepDownLinesIsStillAtRangeOnBothSides() {
        // The 2026-12-26 amendment moved the step-down to −88 and left the drop rule at −82: a 1M link lost at −85 never
        // reached the step-down, and its peer is still just out of reach.
        assertEquals(-82, tuning.rangeDropDbm)
        assertTrue(tuning.stepDownDbm < -85)
        assertTrue("the dialed side advertises fast", CodedPhyPolicy.fastAdvertAfterDrop("a", "b", LinkPhy.ONE_M, -85, tuning))
        assertTrue("the dialing side hunts", CodedPhyPolicy.huntAfterDrop("b", "a", LinkPhy.ONE_M, -85, tuning))
        assertTrue(CodedPhyPolicy.huntAfterDrop("b", "a", LinkPhy.TWO_M, -88, tuning))
        assertFalse(CodedPhyPolicy.fastAdvertAfterDrop("a", "b", LinkPhy.ONE_M, -81, tuning))
        assertFalse(CodedPhyPolicy.huntAfterDrop("b", "a", LinkPhy.ONE_M, -81, tuning))
        // Whatever the step-down is tuned to, the drop rule reads its own line.
        listOf(-70, -100).forEach { stepDown ->
            val moved = tuning.copy(stepDownDbm = stepDown)
            assertTrue(CodedPhyPolicy.fastAdvertAfterDrop("a", "b", LinkPhy.ONE_M, -85, moved))
            assertTrue(CodedPhyPolicy.huntAfterDrop("b", "a", LinkPhy.ONE_M, -85, moved))
            assertFalse(CodedPhyPolicy.fastAdvertAfterDrop("a", "b", LinkPhy.ONE_M, -81, moved))
            assertFalse(CodedPhyPolicy.huntAfterDrop("b", "a", LinkPhy.ONE_M, -81, moved))
        }
        // …and only that line moves it (`…debug.PHY --ei rangeDrop`).
        val deeper = tuning.copy(rangeDropDbm = -90)
        assertFalse(CodedPhyPolicy.fastAdvertAfterDrop("a", "b", LinkPhy.ONE_M, -85, deeper))
        assertFalse(CodedPhyPolicy.huntAfterDrop("b", "a", LinkPhy.ONE_M, -85, deeper))
        assertTrue("a Coded drop is at range whatever the line", CodedPhyPolicy.huntAfterDrop("b", "a", LinkPhy.CODED, -60, deeper))
    }

    @Test
    fun aSmoothedReadAtTheStepDownLineIsWeak() {
        assertEquals(Action.STAY, stepper(LinkPhy.ONE_M, -88, -88, -88, -88).decide(CodedPhyMode.AUTO, now = 10_000))
        assertEquals(Action.REQUEST_CODED, stepper(LinkPhy.ONE_M, -88, -88, -88, -88, -88).decide(CodedPhyMode.AUTO, now = 10_000))
        assertEquals(Action.STAY, stepper(LinkPhy.ONE_M, -87, -87, -87, -87, -87, -87, -87).decide(CodedPhyMode.AUTO, now = 10_000))
    }

    @Test
    fun aOneMLinkHeldAroundMinus85StaysOnOneM() {
        // The band the 2026-12-26 amendment gave back to 1M: a phone across a room, a hand in the way. Read at the
        // edge's 2 s cadence for two minutes, wobbling −83..−87.
        val s = stepper(LinkPhy.ONE_M)
        val wobble = listOf(-85, -83, -87, -84, -86)
        (0 until 60).forEach { i ->
            s.onRssi(wobble[i % wobble.size], now = i * 2_000L)
            assertEquals(Action.STAY, s.decide(CodedPhyMode.AUTO, now = i * 2_000L))
        }
        assertEquals(tuning.edgeReadMs, s.nextReadMs())
        // The lines before the amendment (−82, three reads) stepped this link down within seconds.
        val before = tuning.copy(stepDownDbm = -82, stepDownReads = 3, stepUpDbm = -72)
        val old = PhyStepper { before }.also { it.onPhy(LinkPhy.ONE_M, succeeded = true, now = 0) }
        (0 until 3).forEach { old.onRssi(wobble[it], now = it * 2_000L) }
        assertEquals(Action.REQUEST_CODED, old.decide(CodedPhyMode.AUTO, now = 4_000))
    }

    @Test
    fun aLinkHoveringBetweenTheLinesStepsNeitherWay() {
        // Between −88 and −78 a 1M link has no weak read and a Coded link no hold: the 10 dB of hysteresis.
        val hover = listOf(-87, -79)
        for (phy in listOf(LinkPhy.ONE_M, LinkPhy.CODED)) {
            val s = stepper(phy)
            (0 until 90).forEach { i ->
                s.onRssi(hover[i % 2], now = i * 2_000L)
                assertEquals(phy.name, Action.STAY, s.decide(CodedPhyMode.AUTO, now = i * 2_000L))
            }
            assertEquals(phy, s.phy)
        }
    }

    @Test
    fun aCodedLinkJustUnderTheStepUpLineNeverStepsUp() {
        val s = stepper(LinkPhy.CODED, -79)
        (1..30).forEach { s.onRssi(-79, now = it * 5_000L) }
        assertEquals(Action.STAY, s.decide(CodedPhyMode.AUTO, now = 150_000))
    }

    @Test
    fun aFastFallStepsOnTheSecondWeakReadPastTheFastLine() {
        // −58 to −95 at once, read at the edge's 2 s: smoothed −76.5, −85.75, −90.4 (weak), −92.7 (weak, past −92).
        val s = stepper(LinkPhy.ONE_M, -58)
        val five = PhyStepper { tuning.copy(stepDownFastDbm = -200) }.also { it.onPhy(LinkPhy.ONE_M, succeeded = true, now = 0) }
        five.onRssi(-58, now = 0)
        val steps = mutableListOf<Int>()
        val fiveSteps = mutableListOf<Int>()
        (1..7).forEach { i ->
            val now = i * 2_000L
            s.onRssi(-95, now)
            five.onRssi(-95, now)
            if (s.decide(CodedPhyMode.AUTO, now) == Action.REQUEST_CODED) steps += i
            if (five.decide(CodedPhyMode.AUTO, now) == Action.REQUEST_CODED) fiveSteps += i
        }
        assertEquals(listOf(4), steps)
        assertEquals("five weak reads alone take three reads (6 s) longer", listOf(7), fiveSteps)
    }

    @Test
    fun aSingleFreakReadFromAHoverDoesNotStep() {
        // A link hovering at −87 reads −105 once: smoothed −96, then −91.5, −89.25, … — one weak read past −92, never two.
        val s = stepper(LinkPhy.ONE_M, -87)
        (1..30).forEach { i ->
            s.onRssi(if (i == 5) -105 else -87, now = i * 2_000L)
            assertEquals(Action.STAY, s.decide(CodedPhyMode.AUTO, now = i * 2_000L))
        }
    }

    @Test
    fun aLinkBetweenTheStepDownAndTheFastLineWaitsForFive() {
        for (rssi in listOf(-88, -91)) {
            val s = stepper(LinkPhy.ONE_M)
            (0 until 4).forEach { s.onRssi(rssi, now = it * 2_000L) }
            assertEquals("$rssi", Action.STAY, s.decide(CodedPhyMode.AUTO, now = 6_000))
            s.onRssi(rssi, now = 8_000)
            assertEquals("$rssi", Action.REQUEST_CODED, s.decide(CodedPhyMode.AUTO, now = 8_000))
        }
    }

    @Test
    fun aSmoothedReadAtTheFastLineStepsOnTheSecond() {
        assertEquals(Action.STAY, stepper(LinkPhy.ONE_M, -92).decide(CodedPhyMode.AUTO, now = 10_000))
        assertEquals(Action.REQUEST_CODED, stepper(LinkPhy.ONE_M, -92, -92).decide(CodedPhyMode.AUTO, now = 10_000))
    }
}
