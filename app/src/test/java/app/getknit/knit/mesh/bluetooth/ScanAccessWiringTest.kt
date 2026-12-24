package app.getknit.knit.mesh.bluetooth

import app.getknit.knit.legal.repoFile
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How `BluetoothMeshTransport` wires [ScanAccess] (GitHub #72), pinned on the source as [ListenerWiringTest] pins the
 * listener: the transport has no JVM rig, and [ScanAccessTest] drives the class itself. Comments and whitespace are
 * stripped first; only the calls and their order are pinned.
 */
class ScanAccessWiringTest {
    private val transport = code("mesh/bluetooth/BluetoothMeshTransport.kt")

    private fun code(path: String) =
        repoFile("app/src/main/java/app/getknit/knit/$path")
            .readText()
            .lineSequence()
            .map { it.substringBefore("//") }
            .joinToString("\n")

    private fun stripped(source: String) = source.filterNot(Char::isWhitespace)

    private fun inside(signature: String): String {
        val from = transport.substringAfter(signature, "")
        assertTrue("no $signature", from.isNotEmpty())
        return stripped(from.split(Regex("\n\n    (?=\\S)")).first())
    }

    private fun assertInOrder(
        body: String,
        vararg calls: String,
    ) {
        var from = 0
        for (call in calls) {
            val at = body.indexOf(stripped(call), from)
            assertTrue("`$call` missing, or out of order, in $body", at >= 0)
            from = at + 1
        }
    }

    @Test
    fun theAppGivesTheTransportThePhonesOwnGate() {
        // The parameter defaults to a gate that never blocks: without this argument every scan reads unblocked again (#72).
        assertTrue("MeshModule wires no gate", stripped("scanLocation = AndroidScanLocationGate(") in stripped(code("di/MeshModule.kt")))
    }

    @Test
    fun aBringUpReadsTheBlockBeforeTheHealthGoesUp() {
        assertInOrder(
            inside("private fun bringUp("),
            "listenerKeeper.start()",
            "rereadOwed.set(true)",
            "scanAccess.read(\"bring-up\")",
            "listenerHealth.radio(on = true)",
        )
        assertInOrder(inside("private fun raise("), "registerScanAccess()", "bringUp()")
        assertInOrder(inside("private fun registerScanAccess("), "scanAccess.open()", "scanAccess.watch(::onLocationSwitch)")
    }

    @Test
    fun theOffEdgesForgetTheBlock() {
        // The off branch up to its launch: what happens at once, on the edge.
        val off = stripped(transport).substringAfter("BluetoothAdapter.STATE_OFF->{", "").substringBefore("scope.launch{")
        assertInOrder(off, "listenerHealth.radio(on = false)", "scanAccess.clear(\"adapter off\")")
        assertInOrder(inside("override fun stop("), "closeFence()", "unregisterScanAccess()")
        assertInOrder(inside("private fun unregisterScanAccess("), "scanAccessWatch?.close()", "scanAccess.close(\"stop\")")
    }

    @Test
    fun aLateReadTakesNoFenceMonitorOnItsCallersThreadNorAcrossItsRead() {
        // Its callers run on the main thread (heal(), the switch's receiver), and a raise holds the fence's monitor through
        // its binder calls: "stopped" is the volatile `admits`, and the session the read carries is ScanAccess's own.
        val body = inside("private fun rereadScanAccess(")
        assertInOrder(
            body,
            "if (!fence.admits) return false",
            "val session = scanAccess.session() ?: return false",
            "scope.launch { scanAccess.read(why, session) }",
        )
        for (path in listOf(body, inside("private fun onLocationSwitch("), inside("override fun heal("))) {
            for (monitor in listOf("liveToken", "ifLive", "isLive", "isCurrent")) {
                assertTrue("`$monitor` on a main-thread path: $path", "fence.$monitor" !in path)
            }
        }
        assertTrue(stripped("rereadScanAccess(\"location mode\")") in inside("private fun onLocationSwitch("))
        assertTrue(stripped("rereadScanAccess(\"heal\")") in inside("override fun heal("))
        assertInOrder(inside("private fun raise("), "appVisible.drop(1)", "rereadScanAccess(\"visible\")", "capJob =")
    }

    @Test
    fun aChangeMovesTheHealthTheSideScanAndNewcomersAndALiftWakesTheScan() {
        assertInOrder(
            inside("private fun onScanAccessChanged("),
            "listenerHealth.scanBlock(block)",
            "sideChannel?.setScanBlocked(block != null)",
            "if (block != null) newcomersOff(ScanAccessPolicy.blockedWhy(block)) else wakeScan()",
        )
    }
}
