package app.getknit.knit.ptt

import app.getknit.knit.ptt.PttButtonEvent.Down
import app.getknit.knit.ptt.PttButtonEvent.LinkLost
import app.getknit.knit.ptt.PttButtonEvent.LinkUp
import app.getknit.knit.ptt.PttButtonEvent.Other
import app.getknit.knit.ptt.PttButtonEvent.Up
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a hardware PTT press does (GitHub #71): the precedence of its targets, and every way a capture ends, each driven
 * with the event or stop that ends it in the field. The effects are recorded in order, so a test reads as the log.
 */
class PttControllerTest {
    private class Fake : PttActions {
        var walkie = false
        var call = false
        var target = true
        var cueWorks = true
        var micOpens = true
        var noteResult = PttNoteResult.SENT
        val did = mutableListOf<String>()
        val disarmed = mutableListOf<PttDisarm>()

        override fun walkieServing() = walkie

        override fun callHoldsMic() = call

        override suspend fun targetValid() = target

        override fun cue(cue: PttCue): Boolean {
            did += "cue $cue"
            return cueWorks
        }

        override suspend fun walkiePress(): Boolean {
            did += "walkie press"
            return micOpens
        }

        override suspend fun walkieRelease() {
            did += "walkie release"
        }

        override suspend fun walkieCancel() {
            did += "walkie cancel"
        }

        override suspend fun noteStart(): Boolean {
            did += "note start"
            return micOpens
        }

        override suspend fun noteSend(): PttNoteResult {
            did += "note send"
            return noteResult
        }

        override suspend fun noteCancel() {
            did += "note cancel"
        }

        override fun disarm(why: PttDisarm) {
            disarmed += why
        }

        override fun log(line: String) = Unit
    }

    private val fake = Fake()
    private var mode = PttMode.HOLD
    private val limits = PttLimits()
    private val ptt = PttController(fake, mode = { mode }, limits = limits).apply { armed(0) }

    private fun effects(): List<String> = fake.did.toList().also { fake.did.clear() }

    @Test
    fun aHoldWithNoWalkieRecordsANoteAndSendsItOnTheRelease() =
        runTest {
            ptt.on(Down(1_000))
            assertTrue(ptt.capturing)
            ptt.on(Up(4_000))
            assertEquals(listOf("cue START", "note start", "note send", "cue SENT"), effects())
            assertFalse(ptt.capturing)
        }

    @Test
    fun aConnectedWalkieSessionTakesThePressInsteadOfANote() =
        runTest {
            fake.walkie = true
            ptt.on(Down(1_000))
            ptt.on(Up(3_000))
            // The walkie plays its own end tone: nothing of ours after the release.
            assertEquals(listOf("cue START", "walkie press", "walkie release"), effects())
        }

    @Test
    fun aLiveCallHoldingTheMicrophoneTakesNothing() =
        runTest {
            fake.call = true
            fake.walkie = true
            ptt.on(Down(1_000))
            assertEquals(listOf("cue NOTHING"), effects())
            assertFalse(ptt.capturing)
        }

    @Test
    fun noWalkieAndNoValidTargetCuesNothingAndRecordsNothing() =
        runTest {
            fake.target = false
            ptt.on(Down(1_000))
            ptt.on(Up(2_000))
            assertEquals(listOf("cue NOTHING"), effects())
        }

    @Test
    fun aCueThatCannotPlayRecordsNothing() =
        runTest {
            fake.cueWorks = false
            ptt.on(Down(1_000))
            assertEquals(listOf("cue START"), effects())
            assertFalse(ptt.capturing)
            fake.walkie = true
            ptt.on(Down(9_000))
            assertEquals(listOf("cue START"), effects())
            assertFalse(ptt.capturing)
        }

    @Test
    fun aMicrophoneThatWillNotOpenCuesFailedAndLeavesNoCapture() =
        runTest {
            fake.micOpens = false
            ptt.on(Down(1_000))
            assertEquals(listOf("cue START", "note start", "cue FAILED"), effects())
            assertFalse(ptt.capturing)
        }

    @Test
    fun aRepeatedDownWhileHeldIsIgnoredAndAnUpWithoutADownIsIgnored() =
        runTest {
            ptt.on(Up(500))
            ptt.on(Down(1_000))
            ptt.on(Down(1_200))
            ptt.on(Up(2_000))
            ptt.on(Up(2_100))
            assertEquals(listOf("cue START", "note start", "note send", "cue SENT"), effects())
        }

    @Test
    fun aLostLinkMidHoldSendsWhatWasSaidWithItsOwnCue() =
        runTest {
            ptt.on(Down(1_000))
            ptt.on(LinkLost(3_000))
            assertEquals(listOf("cue START", "note start", "note send", "cue LINK_LOST"), effects())
            fake.walkie = true
            ptt.on(Down(9_000))
            ptt.on(LinkLost(10_000))
            assertEquals(listOf("cue START", "walkie press", "walkie release", "cue LINK_LOST"), effects())
        }

    @Test
    fun aHeldNoteStopsAndSendsAtItsCapButAHeldBurstIsLeftToTheWalkie() =
        runTest {
            ptt.on(Down(1_000))
            ptt.tick(1_000 + limits.noteCapMs - 1)
            assertTrue(ptt.capturing)
            ptt.tick(1_000 + limits.noteCapMs)
            assertEquals(listOf("cue START", "note start", "note send", "cue CAPPED"), effects())
            fake.walkie = true
            ptt.on(Down(200_000))
            ptt.tick(200_000 + limits.toggleCapMs * 10)
            assertTrue(ptt.capturing)
        }

    @Test
    fun theExitsThatCancelDropTheNote() =
        runTest {
            listOf(PttStop.TARGET_INVALID, PttStop.CHAT_RECORDING, PttStop.MIC_REVOKED).forEachIndexed { i, why ->
                ptt.on(Down(i * 10_000L + 1_000))
                ptt.stop(why, i * 10_000L + 2_000)
                assertEquals("$why", listOf("cue START", "note start", "note cancel", "cue CANCELLED"), effects())
                assertFalse(ptt.capturing)
            }
        }

    @Test
    fun disarmingOrTheServiceStoppingCancelsAndLaterPressesDoNothing() =
        runTest {
            ptt.on(Down(1_000))
            ptt.stop(PttStop.SERVICE_STOPPED, 2_000)
            assertEquals(listOf("cue START", "note start", "note cancel", "cue CANCELLED"), effects())
            ptt.on(Down(9_000))
            assertEquals(emptyList<String>(), effects())
            ptt.armed(10_000)
            fake.walkie = true
            ptt.on(Down(11_000))
            ptt.stop(PttStop.DISARMED, 12_000)
            assertEquals(listOf("cue START", "walkie press", "walkie cancel", "cue CANCELLED"), effects())
        }

    @Test
    fun aCallStartingOrAWalkieConnectingMidNoteSendsIt() =
        runTest {
            ptt.on(Down(1_000))
            ptt.stop(PttStop.CALL_STARTING, 3_000)
            assertEquals(listOf("cue START", "note start", "note send", "cue SENT"), effects())
            ptt.on(Down(10_000))
            ptt.stop(PttStop.WALKIE_CONNECTED, 12_000)
            assertEquals(listOf("cue START", "note start", "note send", "cue SENT"), effects())
        }

    @Test
    fun aWalkieConnectingLeavesABurstAlone() =
        runTest {
            fake.walkie = true
            ptt.on(Down(1_000))
            ptt.stop(PttStop.WALKIE_CONNECTED, 2_000)
            assertTrue(ptt.capturing)
        }

    @Test
    fun aTooShortOrFailedNoteSaysSo() =
        runTest {
            fake.noteResult = PttNoteResult.TOO_SHORT
            ptt.on(Down(1_000))
            ptt.on(Up(1_200))
            assertEquals(listOf("cue START", "note start", "note send", "cue TOO_SHORT"), effects())
            fake.noteResult = PttNoteResult.FAILED
            ptt.on(Down(10_000))
            ptt.on(Up(12_000))
            assertEquals(listOf("cue START", "note start", "note send", "cue FAILED"), effects())
        }

    @Test
    fun toggleModeOpensOnOneDownAndSendsOnTheNextWithAShorterCap() =
        runTest {
            mode = PttMode.TOGGLE
            ptt.on(Down(1_000))
            ptt.on(Up(1_100))
            assertTrue(ptt.capturing)
            ptt.on(Down(5_000))
            assertEquals(listOf("cue START", "note start", "note send", "cue SENT"), effects())
            ptt.on(Down(20_000))
            ptt.tick(20_000 + limits.toggleCapMs)
            assertEquals(listOf("cue START", "note start", "note send", "cue CAPPED"), effects())
        }

    @Test
    fun aNoteInsideTheGapAfterTheLastOneIsRefused() =
        runTest {
            ptt.on(Down(1_000))
            ptt.on(Up(3_000))
            effects()
            ptt.on(Down(3_000 + limits.minGapMs - 1))
            assertEquals(listOf("cue NOTHING"), effects())
            ptt.on(Down(3_000 + limits.minGapMs))
            assertEquals(listOf("cue START", "note start"), effects())
        }

    @Test
    fun theNoteBudgetRefusesOneNotePastItsCountButStaysArmed() =
        runTest {
            var t = 0L
            repeat(limits.maxNotesPerWindow) {
                t += limits.minGapMs + 1_000
                ptt.on(Down(t))
                ptt.on(Up(t + 500))
            }
            effects()
            t += limits.minGapMs + 1_000
            ptt.on(Down(t))
            assertEquals(listOf("cue NOTHING"), effects())
            assertEquals(emptyList<PttDisarm>(), fake.disarmed)
            assertFalse(ptt.capturing)
            // The window slides: once the first note of it ages out, the next is taken.
            ptt.on(Down(limits.minGapMs + 1_000 + limits.windowMs))
            assertEquals(listOf("cue START", "note start"), effects())
        }

    @Test
    fun aPressStormDisarmsWhateverThePressesCameTo() =
        runTest {
            mode = PttMode.TOGGLE
            fake.target = false
            repeat(limits.maxPressesPerStorm) { ptt.on(Down(1_000L + it)) }
            assertEquals(emptyList<PttDisarm>(), fake.disarmed)
            fake.target = true
            effects()
            ptt.on(Down(1_000L + limits.maxPressesPerStorm))
            assertEquals(listOf("cue DISARMED"), effects())
            assertEquals(listOf(PttDisarm.STORM), fake.disarmed)
        }

    @Test
    fun armingLapsesAfterItsExpiryWithNoPress() =
        runTest {
            ptt.tick(limits.armExpiryMs - 1)
            assertEquals(emptyList<PttDisarm>(), fake.disarmed)
            ptt.on(Down(1_000))
            ptt.on(Up(2_000))
            // From the last press, not the release.
            ptt.tick(1_000 + limits.armExpiryMs - 1)
            assertEquals(emptyList<PttDisarm>(), fake.disarmed)
            ptt.tick(1_000 + limits.armExpiryMs)
            assertEquals(listOf(PttDisarm.EXPIRED), fake.disarmed)
        }

    @Test
    fun aClonedButtonHoldingJustUnderTheWalkieCapIsDisarmedOnItsThirdRun() =
        runTest {
            // The clone's own sequence: down, wait the cap less a second, up, down again. Each press alone is legal.
            fake.walkie = true
            var t = 1_000L
            repeat(limits.maxCappedRun - 1) {
                ptt.on(Down(t))
                ptt.on(Up(t + limits.walkieCapMs - 1_000))
                t += limits.walkieCapMs + 1_000
            }
            assertEquals(emptyList<PttDisarm>(), fake.disarmed)
            ptt.on(Down(t))
            ptt.on(Up(t + limits.walkieCapMs - 1_000))
            assertEquals(listOf(PttDisarm.CAPPED), fake.disarmed)
            effects()
            ptt.on(Down(t + 60_000))
            assertEquals(emptyList<String>(), effects())
        }

    @Test
    fun aShortReleaseBetweenLongHoldsResetsTheCappedRun() =
        runTest {
            fake.walkie = true
            ptt.on(Down(1_000))
            ptt.on(Up(1_000 + limits.walkieCapMs))
            ptt.on(Down(40_000))
            ptt.on(Up(40_000 + limits.walkieCapMs))
            ptt.on(Down(80_000))
            ptt.on(Up(83_000))
            ptt.on(Down(90_000))
            ptt.on(Up(90_000 + limits.walkieCapMs))
            assertEquals(emptyList<PttDisarm>(), fake.disarmed)
        }

    @Test
    fun theOpenMicrophoneBudgetRefusesPastItsTotalButStaysArmed() =
        runTest {
            // Holds well short of any cap, so no run disarms: only the total can stop them.
            val hold = limits.noteCapMs / 2
            var t = 1_000L
            var held = 0L
            while (held < limits.maxOpenMsPerWindow) {
                ptt.on(Down(t))
                ptt.on(Up(t + hold))
                held += hold
                t += hold + limits.minGapMs
            }
            effects()
            ptt.on(Down(t))
            assertEquals(listOf("cue NOTHING"), effects())
            assertEquals(emptyList<PttDisarm>(), fake.disarmed)
            // Walkie bursts draw on the same budget.
            fake.walkie = true
            ptt.on(Down(t + 1_000))
            assertEquals(listOf("cue NOTHING"), effects())
            // Once the window slides past the first holds, a press is taken again.
            ptt.on(Down(1_000 + limits.windowMs + hold))
            assertEquals(listOf("cue START", "walkie press"), effects())
        }

    @Test
    fun aBurstTheWalkieSessionEndedUnderStopsHoldingTheExpiryOff() =
        runTest {
            fake.walkie = true
            ptt.on(Down(1_000))
            assertTrue(ptt.capturing)
            fake.walkie = false
            ptt.tick(2_000)
            assertFalse(ptt.capturing)
            ptt.tick(1_000 + limits.armExpiryMs)
            assertEquals(listOf(PttDisarm.EXPIRED), fake.disarmed)
        }

    @Test
    fun aCancelledCaptureCountsAgainstTheOpenBudgetForAsLongAsItHeld() =
        runTest {
            // Each held most of the budget's share before something local cancelled it.
            val held = limits.maxOpenMsPerWindow / 2
            ptt.on(Down(1_000))
            ptt.stop(PttStop.MIC_REVOKED, 1_000 + held)
            ptt.on(Down(2_000 + held))
            ptt.stop(PttStop.CHAT_RECORDING, 2_000 + 2 * held)
            effects()
            ptt.on(Down(3_000 + 2 * held))
            assertEquals(listOf("cue NOTHING"), effects())
        }

    @Test
    fun linkUpCuesAndAnUnlistedValueIsNeverAPress() =
        runTest {
            ptt.on(LinkUp(1_000))
            ptt.on(Other(1_100, "02 00"))
            assertEquals(listOf("cue CONNECTED"), effects())
            assertFalse(ptt.capturing)
        }
}
