package app.getknit.knit.mesh.bluetooth

import app.getknit.knit.legal.repoFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How `BluetoothMeshTransport` wires its one listener (ADR 2026-12.7fay), pinned on the source: it has no JVM rig, and
 * [KeptListenerTest] makes the same calls for itself, so a call dropped or moved in the transport compiles and leaves
 * every other test green. Comments and whitespace are stripped first; only the calls and their order are pinned.
 */
class ListenerWiringTest {
    private val transport =
        repoFile("app/src/main/java/app/getknit/knit/mesh/bluetooth/BluetoothMeshTransport.kt")
            .readText()
            .lineSequence()
            .map { it.substringBefore("//") }
            .joinToString("\n")

    private fun stripped(source: String) = source.filterNot(Char::isWhitespace)

    /** The transport's private function [name], up to the next member. */
    private fun inside(name: String): String {
        val from = transport.substringAfter("private fun $name(", "")
        assertTrue("no function $name", from.isNotEmpty())
        return stripped(from.split(Regex("\n\n    (?=\\S)")).first())
    }

    /** Each of [calls] is in [body], each after the one before it. */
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
    fun theListenersAreBuiltOnThePhonesOwnPolicyWithTheirLoopAndItsDoors() {
        val source = stripped(transport)
        assertInOrder(
            source,
            "val listenerPolicy = ListenerPolicy(Build.VERSION.SDK_INT)",
            "policy = listenerPolicy,",
            "start = { scope.launch(Dispatchers.IO) { acceptLoop.run(it) } },",
            "AcceptLoop<BluetoothServerSocket, BluetoothSocket>(",
            "refuse = ::refuseParked,",
            "serve = ::serveAccepted,",
            "ended = ::onAcceptLoopEnded,",
        )
        assertEquals("one launch of a loop", 1, source.split("acceptLoop.run(").size - 1)
    }

    @Test
    fun aParkedClientIsClosedUnreadBeforeItsAclIsArmed() {
        val body = inside("refuseParked")
        assertInOrder(body, "socket.close()", "!servers.armsParked(listener, device.address)) return", "armAcl(", "AclArm.STOP")
        assertTrue("nothing reads or answers it", "superviseAccepted" !in body && "Stream" !in body)
    }

    @Test
    fun theClearBringUpTakesItsListenerThenAirsItAndChecksThatItLived() {
        assertInOrder(
            inside("upClear"),
            "servers.release()",
            "servers.rotate(",
            "listenerHealth.refresh()",
            "if (server == null) {",
            "writer.up(pendingTag = false, clear = null,",
            "advertWake.trySend(Unit)",
            "return",
            "writer.up(pendingTag = false, clear = aired,",
            "goDark()",
        )
    }

    @Test
    fun aBringUpSaysItIsHealthyBeforeAnythingCanFail() {
        // The rotation may fail on the worker before bringUp returns: a word after it would overwrite Degraded.
        val body = inside("bringUp")
        assertInOrder(body, "listenerKeeper.start()", "listenerHealth.radio(on = true)", "writer.up(", "upClear()")
        assertEquals("it speaks once", 1, body.split("listenerHealth").size - 1)
    }

    @Test
    fun onlyListenerHealthWritesTheHealth() {
        val source = stripped(transport)
        assertTrue("ListenerHealth({ servers.listening }) { _health.value = it }".let(::stripped) in source)
        // The flow, its read-only face and that lambda.
        assertEquals("another use of _health", 3, Regex("""\b_health\b""").findAll(transport).count())
        assertInOrder(source, "BluetoothAdapter.STATE_OFF -> {", "listenerHealth.radio(on = false)", "newcomersOff(")
    }

    @Test
    fun anEndedLoopDarkensTheAdvertAndAsksForAnotherListener() {
        assertInOrder(
            inside("onAcceptLoopEnded"),
            "if (!servers.onEnded(listener, elapsed())) return",
            "closeServerSocket(listener.server)",
            "if (listener.parked) return",
            "goDark()",
            "listenerKeeper.onLost(elapsed())",
            "listenerHealth.refresh()",
            "advertWake.trySend(Unit)",
        )
        assertInOrder(inside("goDark"), "if (!writer.silence { !servers.listening }) return", "rotation.onStopped()")
    }

    @Test
    fun aRotationThatDidNotInstallGivesItsTagBackAndSaysWhetherAListenerIsThere() {
        assertInOrder(
            inside("rotate"),
            "if (!installed) {",
            "choice?.takeIf { it.resolvable }?.let { tagSchedule?.giveBack(",
            "return false",
            "finally {",
            "if (!installed) writer.abandon(token)",
            "if (writer.isUp() && !writer.pending()) listenerHealth.refresh()",
            "advertWake.trySend(Unit)",
        )
    }

    @Test
    fun theAdvertLoopOpensTheListenerTheKeeperAsksFor() {
        assertInOrder(
            inside("listenerWaitMs"),
            "listenerKeeper.poll(now, writer.isUp(), writer.pending(), servers.listening, servers.opensAt())",
            "if (open) scope.launch(worker) { reopenListener() }",
        )
        assertInOrder(
            inside("reopenListener"),
            "if (!writer.isUp() || writer.pending() || servers.listening) return",
            "runRotation(AdvertRotation.Cause.BRINGUP, announced = false, token = writer.begin(), throwaways = 0)",
        )
    }

    @Test
    fun teardownReleasesTheListenerAndTheAdapterComingOnForgivesItsBudgetFirst() {
        assertInOrder(inside("tearDownRadio"), "writer.down()", "servers.release()")
        val on = stripped(transport).substringAfter("BluetoothAdapter.STATE_ON->{").substringBefore("BluetoothAdapter.STATE_TURNING_OFF")
        assertInOrder(on, "servers.onAdapterOn()", "tearDownRadio()", "bringUp()")
    }
}
