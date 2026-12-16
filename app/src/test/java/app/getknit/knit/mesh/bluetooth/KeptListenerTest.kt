package app.getknit.knit.mesh.bluetooth

import app.getknit.knit.identity.NodeId
import app.getknit.knit.mesh.TransportHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android 10's one listener (ADR 2026-12.7fay, GitHub #70) through the plane's life: [PsmRotation] under a keeping
 * [ListenerPolicy] with the real [AcceptLoop], [AdvertWriter], [StartFence], [ListenerKeeper] and [ListenerHealth]. The
 * transport has no JVM rig, so this one repeats its calls by hand, in its order: the raise under the fence, then the
 * worker's rotation outside it; `stop`; the adapter's off and on. It proves the classes together, not that the transport
 * makes those calls: [ListenerWiringTest] pins that. An accept loop is run on the test's thread, over a script of what each
 * `accept()` does; only the monitor's test starts another.
 */
class KeptListenerTest {
    /** One `accept()`: runs, then returns a client or throws. An empty script throws, as a dead or closed server does. */
    private class Server(
        val psm: Int,
    ) {
        val script = ArrayDeque<() -> String>()
        var accepts = 0

        fun accept(): String {
            accepts++
            return (script.removeFirstOrNull() ?: error("read failed, socket might closed")).invoke()
        }
    }

    private class Sink : AdvertWriter.Sink {
        override fun update(serviceData: ByteArray) = Unit

        override fun stop() = Unit

        override fun retire() = Unit
    }

    private val localId = NodeId.fromBytes(ByteArray(NodeId.BYTES) { (it * 7).toByte() })
    private var now = 0L
    private var opens = 0
    private var refuseOpens = false
    private val closed = ArrayList<Server>()
    private val loops = ArrayList<HeldListener<Server>>()
    private val served = ArrayList<String>()
    private val refused = ArrayList<String>()
    private var health = TransportHealth.Healthy
    private var tags = 0

    private val servers =
        PsmRotation(
            open = {
                opens++
                if (refuseOpens) null else Server(0x80 + opens)
            },
            close = { closed += it },
            policy = ListenerPolicy(29),
            start = { loops += it },
        )
    private val writer = AdvertWriter<Sink> { localId }
    private val fence = StartFence()
    private val keeper = ListenerKeeper()
    private val listenerHealth = ListenerHealth({ servers.listening }) { health = it }
    private val loop =
        AcceptLoop<Server, String>(
            accept = { it.accept() },
            refuse = { _, client -> refused += client },
            serve = { served += it },
            ended = ::onLoopEnded,
        )

    private fun onLoopEnded(listener: HeldListener<Server>) {
        if (!servers.onEnded(listener, now)) return
        closed += listener.server
        if (listener.parked) return
        goDark()
        keeper.onLost(now)
        listenerHealth.refresh()
    }

    private fun goDark() = writer.silence { !servers.listening }

    private fun encode(
        form: AdvertOrder.Form,
        psm: Int,
    ) = BleAdvertPayload.advert(form.advertised, 0L, 0L, psm, sideLive = false, gattPeers = false, aware = false, blinded = form.blinded)

    private fun nextTag(): AdvertOrder.Form {
        val tag = NodeId.toBytes(localId).also { it[0] = (++tags).toByte() }
        return AdvertOrder.Form(NodeId.fromBytes(tag), blinded = true)
    }

    private fun rotate(
        token: Int = writer.begin(),
        throwaways: Int = 7,
    ): Boolean {
        val installed =
            writer.install(token, prepare = {
                servers.rotate(now, throwaways).server?.let { AdvertWriter.Aired(Sink(), null, nextTag(), it.psm) }
            }, ::encode, { _, _ -> })
        if (!installed) writer.abandon(token)
        if (writer.isUp() && !writer.pending()) listenerHealth.refresh()
        return installed
    }

    /** Radio up: returns the token the bring-up's rotation carries, not yet run (the worker's). */
    private fun bringUp(): Int {
        keeper.start()
        listenerHealth.radio(on = true)
        return writer.up(pendingTag = true, clear = null, ::encode, { _, _ -> })
    }

    private fun bringUpClear(taken: () -> Unit = {}) {
        keeper.start()
        listenerHealth.radio(on = true)
        servers.release()
        val server = servers.rotate(now, 0).server
        taken()
        listenerHealth.refresh()
        if (server == null) {
            writer.up(pendingTag = false, clear = null, ::encode, { _, _ -> })
            return
        }
        val aired = AdvertWriter.Aired(Sink(), null, AdvertOrder.Form.clear(localId), server.psm)
        writer.up(pendingTag = false, clear = aired, ::encode, { _, _ -> })
        goDark()
    }

    private fun tearDown() {
        writer.down()
        servers.release()
    }

    private fun start() = assertTrue(rotate(raise(fence.open())))

    /** The fenced raise of [session]: returns its bring-up's token for the worker's rotation, which runs after it. */
    private fun raise(session: Long): Int {
        var token = 0
        assertTrue(fence.ifLive(session) { token = bringUp() })
        return token
    }

    private fun stop() {
        fence.close()
        tearDown()
    }

    private fun polls(): Boolean = keeper.poll(now, writer.isUp(), writer.pending(), servers.listening, servers.opensAt())

    @Test
    fun oneListenerOutlivesEveryRotationStopAndAdapterCycle() {
        start()
        val psm = writer.psm()
        repeat(40) {
            now += 900_000
            val before = writer.form()
            assertTrue(rotate())
            assertNotEquals("a new tag", before, writer.form())
            assertEquals("at the same PSM", psm, writer.psm())
            stop()
            start()
            listenerHealth.radio(on = false)
            tearDown() // the adapter's off
            servers.onAdapterOn()
            tearDown() // its on: the stale handles
            rotate(bringUp())
            bringUpClear() // and with blinding off
        }
        assertEquals("opened once", 1, opens)
        assertTrue("a live listener is never closed", closed.isEmpty())
        assertEquals("one loop", 1, loops.size)
        assertNull("nothing in a grace", servers.nextDueAt())
        assertEquals(TransportHealth.Healthy, health)
    }

    @Test
    fun aKeptListenerIsNotCountedAsTheStacksRefusal() {
        assertEquals(PsmRotation.Outcome.OPENED, servers.rotate(0, 15).outcome)
        assertEquals("no throwaways", 1, opens)
        assertEquals(PsmRotation.Outcome.KEPT, servers.rotate(1, 15).outcome)
    }

    @Test
    fun aClientOfAStoppedPlaneIsRefusedUntilTheRaiseTakesTheListenerBack() {
        start()
        val script = loops.single().server.script
        script += { "before" }
        script += {
            stop()
            "paused"
        }
        var session = 0L
        var token = 0
        script += {
            session = fence.open() // the next session is live, its raise has not run
            "before the raise"
        }
        script += {
            token = raise(session)
            "raised, the worker's rotation to come"
        }
        script += {
            assertTrue(rotate(token))
            "after"
        }
        loop.run(loops.single())
        assertEquals(listOf("paused", "before the raise", "raised, the worker's rotation to come"), refused)
        assertEquals(listOf("before", "after"), served)
    }

    @Test
    fun aStaleRotationNeverTakesTheListenerBackAfterAStop() {
        start()
        val begun = writer.begin()
        stop()
        assertFalse(rotate(begun))
        assertFalse("nor one begun on the stopped plane", rotate())
        assertTrue(loops.single().parked)
        assertFalse(servers.listening)
    }

    @Test
    fun aListenerThatDiedParkedIsReplacedByTheTakeBack() {
        start()
        stop()
        loop.run(loops.single())
        assertEquals("the dead socket object alone", listOf(loops.single().server), closed)
        start()
        assertEquals(2, opens)
        assertEquals("one loop each", 2, loops.map { it.server }.toSet().size)
        assertEquals(TransportHealth.Healthy, health)
    }

    @Test
    fun aListenerThatDiesInsideTheTakeBackLeavesNoAdvertAndIsReplaced() {
        start()
        stop()
        fence.open()
        val token = bringUp()
        val installed =
            writer.install(token, prepare = {
                val server = servers.rotate(now, 0).server!!
                loop.run(loops.single()) // its end comes between the take-back and the advert's start
                AdvertWriter.Aired(Sink(), null, nextTag(), server.psm)
            }, ::encode, { _, _ -> })
        // In the app the loop's thread waits for the writer's lock, so its silence comes after the install; here, again.
        assertTrue(installed)
        goDark()
        assertFalse(writer.airing())
        assertFalse("a PSM nobody answers is not aired", writer.push(::encode) { _, _ -> })
        assertEquals(TransportHealth.Degraded, health)
        assertEquals(1, loops.size)
        now += ReopenBudget.GAP_MS
        assertTrue(polls())
        assertTrue(rotate(throwaways = 0))
        assertEquals(2, loops.size)
    }

    @Test
    fun aListenerThatDiesInsideAClearTakeBackLeavesNoAdvertAndIsReplaced() {
        bringUpClear()
        stop()
        bringUpClear(taken = { loop.run(loops.single()) })
        assertTrue(writer.isUp())
        assertFalse(writer.airing())
        assertFalse("a PSM nobody answers is not aired", writer.push(::encode) { _, _ -> })
        assertEquals(TransportHealth.Degraded, health)
        now += ReopenBudget.GAP_MS
        assertTrue(polls())
        assertTrue(rotate(throwaways = 0))
        assertTrue(writer.airing())
        assertEquals(2, loops.size)
    }

    @Test
    fun aListenerThatDiesOnTheAirGoesDarkAndComesBackWithinTheBudget() {
        start()
        val reopened = ArrayList<Long>()
        repeat(3_600) {
            if (servers.listening) loop.run(loops.last()) // the stack kills every one at once
            assertFalse(writer.push(::encode) { _, _ -> })
            assertEquals(TransportHealth.Degraded, health)
            now += 1_000
            if (polls() && rotate(throwaways = 0)) reopened += now
        }
        assertEquals("a doubling minute apart, four in all", listOf(60_000L, 180_000L, 420_000L, 900_000L), reopened)
        assertEquals(5, opens)
        loop.run(loops.last())
        servers.onAdapterOn()
        tearDown()
        assertTrue("a fresh stack owes nothing", rotate(bringUp()))
        assertEquals(TransportHealth.Healthy, health)
    }

    @Test
    fun oneBadClientDescriptorDoesNotEndTheListener() {
        start()
        val server = loops.single().server
        server.script += { error("bad descriptor") }
        server.script += { "next" }
        server.script += { error("bad descriptor") }
        server.script += { "last" }
        loop.run(loops.single())
        assertEquals(listOf("next", "last"), served)
        assertEquals("two throws in a row end it", 6, server.accepts)
        assertTrue(loops.single().ended)
    }

    @Test
    fun aFailedFirstOpenIsRetriedBlinded() = retried { rotate(bringUp()) }

    @Test
    fun aFailedFirstOpenIsRetriedClear() = retried { bringUpClear() }

    private fun retried(first: () -> Unit) {
        refuseOpens = true
        first()
        assertNull("nothing aired, and no PSM 0", writer.aired())
        assertTrue("but the radio is up", writer.isUp())
        assertEquals(TransportHealth.Degraded, health)
        assertFalse(polls())
        now += ListenerKeeper.BASE_MS
        assertTrue(polls())
        assertFalse(rotate(throwaways = 0))
        assertEquals(TransportHealth.Degraded, health)
        refuseOpens = false
        now += 2 * ListenerKeeper.BASE_MS
        assertTrue("a refused open costs no budget", polls())
        assertTrue(rotate(throwaways = 0))
        assertTrue(writer.psm() > 0)
        assertEquals(TransportHealth.Healthy, health)
        assertFalse(polls())
        assertNull(keeper.waitMs(now))
    }

    @Test
    fun aListenerThatLivedLongGivesASpentBudgetOneReopenBack() {
        start()
        repeat(ReopenBudget.MAX_REOPENS) {
            loop.run(loops.last())
            now = servers.opensAt()!!
            assertTrue(rotate(throwaways = 0))
        }
        now += ReopenBudget.LONG_LIFE_MS
        loop.run(loops.last())
        assertNotNull("the long life bought one", servers.opensAt())
        assertTrue(rotate(throwaways = 0))
        loop.run(loops.last())
        assertNull("and only one", servers.opensAt())
    }

    @Test
    fun whetherAListenerIsThereIsReadWhileAnOpenBlocks() {
        // ListenerHealth asks on the main thread, and a rotation holds the monitor through every blocking open.
        lateinit var opening: PsmRotation<Server>
        var answered = false
        opening =
            PsmRotation(
                open = {
                    val reader = Thread { opening.listening }.apply { isDaemon = true }
                    reader.start()
                    reader.join(READ_BOUND_MS)
                    answered = !reader.isAlive
                    Server(0x80)
                },
                close = {},
                policy = ListenerPolicy(29),
                start = {},
            )
        opening.rotate(0, 0)
        assertTrue("the read waited for the open", answered)
    }

    @Test
    fun aRotationThatThrewOverAParkedListenerIsStillMissingOne() {
        start()
        stop()
        fence.open()
        writer.abandon(bringUp()) // threw choosing its tag, before the take-back
        assertFalse(servers.listening)
        assertFalse(polls())
        now += ListenerKeeper.BASE_MS
        assertTrue(polls())
        assertTrue(rotate())
        assertEquals(1, opens)
    }

    @Test
    fun aParkedClientsAclIsArmedOncePerAddressAPauseAndBounded() {
        start()
        val listener = loops.single()
        stop()
        assertTrue(servers.armsParked(listener, "a"))
        assertFalse(servers.armsParked(listener, "a"))
        servers.release() // a second teardown in the same pause
        assertFalse(servers.armsParked(listener, "a"))
        val more = (1..50).count { servers.armsParked(listener, "x$it") }
        assertEquals(PsmRotation.MAX_PARKED_ARMS - 1, more)
        start()
        stop()
        assertTrue("a new pause", servers.armsParked(listener, "a"))
    }

    private companion object {
        /** How long a read that needs no monitor may take: never waited out unless it does need one. */
        const val READ_BOUND_MS = 10_000L
    }
}
