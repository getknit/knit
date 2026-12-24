package app.getknit.knit

import app.getknit.knit.legal.repoFile
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Bluetooth transport's wiring for Wi-Fi Aware's dormancy (GitHub #44) that no JVM fake of the radio reaches, pinned
 * on the source as [BluetoothWaitClockTest] pins the waits:
 * - every presence window ends in a publish, so a peer that left drops out of `reachable`, `near` and the Aware
 *   candidate sets with no sighting to republish them (without it the sets froze until the next sighting of anyone, and
 *   a dormant-able Aware plane stayed up for a phone long gone, or a wake fired for one);
 * - the window's end counts the miss before that publish reads it;
 * - `seesNewcomers` goes false at once on the adapter's off edge and at `stop()`, not at a window's end, through
 *   [app.getknit.knit.mesh.bluetooth.NewcomerWatch] (whose guard [NewcomerWatchTest] pins).
 */
class BleEndOfWindowTest {
    private val source = repoFile("app/src/main/java/app/getknit/knit/mesh/bluetooth/BluetoothMeshTransport.kt").readText()

    private fun body(signature: String): String {
        val start = source.indexOf(signature)
        assertTrue("no `$signature` in BluetoothMeshTransport", start >= 0)
        val open = source.indexOf('{', start)
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return source.substring(open, i + 1)
            }
        }
        error("unbalanced braces after `$signature`")
    }

    @Test
    fun everyPresenceWindowEndsInAPublishAfterTheScanStops() {
        val window = body("private suspend fun scanWindow(")
        val stop = window.indexOf("scanner.stop()")
        val end = window.indexOf("endWindow(")
        assertTrue("scanWindow must end in endWindow, after scanner.stop()", stop >= 0 && end > stop)
        val endWindow = body("private fun endWindow(")
        val miss = endWindow.indexOf("awareCandidates.onWindow(")
        val publish = endWindow.indexOf("publishReachable()")
        assertTrue("endWindow must count the miss, then publish", miss >= 0 && publish > miss)
    }

    @Test
    fun aWindowAndroidGaveNoResultIsJudgedBlockedFromBothReads() {
        // GitHub #72: the read before the window, and one at its end, both reach the verdict; ScanAccessTest pins the table.
        val loop = body("private suspend fun scanLoop(")
        val read = loop.indexOf("scanAccess.read(\"window\")")
        assertTrue("the start read comes before the hunt and the window", read >= 0 && read < loop.indexOf("scanWindow("))
        val window = body("private suspend fun scanWindow(")
        val end = window.indexOf("scanAccess.read(\"window end\")")
        val verdict = window.indexOf("ScanAccessPolicy.verdict(ranClean, block, full, phys)")
        assertTrue("the end read comes after the wait and feeds the verdict", end > window.indexOf("elapsedWait.") && verdict > end)
        assertTrue("the verdict ends the window", window.indexOf("endWindow(windowStart, verdict, window)") > verdict)
        assertTrue("quiet time is the verdict's", "noteQuietScan(elapsed() - windowStart, verdict.quietTime)" in window)
        assertTrue(
            "the Aware miss is the verdict's",
            "awareCandidates.onWindow(startedAt, countsAsMiss = verdict.countsAsMiss)" in body("private fun endWindow("),
        )
    }

    @Test
    fun aBlockedWindowStillScansButHuntsNothingAndTakesTheBlockedGap() {
        // GitHub #72: withholding the scan on our own reading would cost a phone whose stack hears anyway its discovery.
        val loop = body("private suspend fun scanLoop(")
        assertTrue("a blocked window hunts nothing", "if (startBlock != null) noHunt() else huntNow(power)" in loop)
        assertTrue("the gap is the block's", "val blocked = ScanAccessPolicy.gap(block," in loop)
        assertTrue("the gap reaches the plan", "aloneFor, held, blocked)" in loop.substringAfter("ScanPlan.gapAfterWindow("))
        val window = body("private suspend fun scanWindow(")
        val lines = window.lines().map { it.substringBefore("//").trim() }.filter(String::isNotEmpty)
        assertTrue("a blocked window never runs Coded alone", lines[1] == "val phys = nextScanPhys(hunt, blocked = startBlock != null)")
        assertTrue("the scan starts whatever the block", lines[2] == "scanner.phys = phys" && lines[3].startsWith("scanner.start("))
    }

    @Test
    fun seesNewcomersFallsAtOnceOnTheOffEdges() {
        val stop = body("override fun stop()")
        // Only the start fence's close (#292), which waits at most for a start body's raise in progress, and the scanner's
        // stop (ADR 2026-11.tmkt: no scan result lands during the rest of the stop), neither of which suspends, come first.
        val statements =
            stop
                .trimStart('{')
                .lines()
                .map { it.substringBefore("//").trim() }
                .filter(String::isNotEmpty)
        assertTrue("stop() closes the start fence first", statements[0] == "closeFence()")
        assertTrue("stop() stops the scanner right after the fence", statements[1] == "scanner.stop()")
        assertTrue("stop() takes the off edge next", statements[2].startsWith("newcomersOff("))
        val off = source.substringAfter("BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF ->")
        val inline = off.substringBefore("scope.launch")
        assertTrue("the off edge clears it inline, before the teardown launches", "newcomersOff(" in inline)
        // The generation guard itself is NewcomerWatchTest's; here, only that the transport goes through it.
        assertTrue("an off edge goes through the watch", "newcomers.off(" in body("private fun newcomersOff("))
        val window = body("private suspend fun scanWindow(")
        val begin = window.indexOf("newcomers.begin()")
        assertTrue("a window takes its token as it starts, before it waits", begin >= 0 && begin < window.indexOf("elapsedWait."))
        val endWindow = body("private fun endWindow(")
        assertTrue("a window's end hands its own token back", "newcomers.end(window, verdict.clean, verdict.why)" in endWindow)
        assertTrue("an adapter found off before a window says so", "newcomersOff(" in body("private suspend fun waitedBeforeWindow("))
    }
}
