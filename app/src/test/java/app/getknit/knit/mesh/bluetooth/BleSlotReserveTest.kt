package app.getknit.knit.mesh.bluetooth

import app.getknit.knit.legal.repoFile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BleSlotReserve]: what an armed push-to-talk button may hold back of the mesh, and that nothing is held back until the
 * stack drops its connection (ADR 2026-12.9f2t's 2026-12-15 amendment).
 */
class BleSlotReserveTest {
    private var now = 1_000_000L
    private val slots = BleSlotReserve { now }

    private val transport by lazy {
        repoFile("app/src/main/java/app/getknit/knit/mesh/bluetooth/BluetoothMeshTransport.kt").readLines()
    }

    /** What [line] says as code: trimmed, with no trailing comment, and empty for a comment line. */
    private fun code(line: String): String =
        line
            .substringBefore("//")
            .trim()
            .takeUnless { it.startsWith("*") || it.startsWith("/*") }
            .orEmpty()

    /** A drop and the mesh's answer: one of [links] goes. */
    private fun shed(
        links: Int = 6,
        address: String? = ADDRESS,
    ): Long {
        slots.onDrop()
        return checkNotNull(slots.onShed(address, links))
    }

    private fun snap(
        id: String,
        rssi: Double,
    ) = BlePresenceTracker.Snapshot(
        nodeId = id,
        protoVersion = 1,
        capabilities = 0L,
        psm = 100,
        digestCue = 0,
        smoothedRssi = rssi,
        dwellMs = 15_000,
        lastSeenAgoMs = 0,
    )

    private fun held(
        id: String,
        rssi: Double,
    ) = PromotionPolicy.LinkSnapshot(id, rssi, ageMs = 60_000, idleMs = 0)

    @Test
    fun untilADropNothingIsHeldBack() {
        val untouched = { error("read only under a reserved budget") }
        assertNull("release has no budget at all", slots.cap(null))
        assertEquals("the debug cap alone", 3, slots.cap(3))
        assertFalse(slots.hushed())
        assertFalse(slots.full(null, untouched))
        assertFalse("a debug cap alone moves neither the reads nor the scan", slots.full(3, untouched))
        assertNull(slots.pendingAsk())
        assertNull(slots.msUntilDue())
        assertFalse(slots.lapsed())
        val before = slots.hold.value
        slots.release() // a disarm that held nothing wakes no loop
        assertEquals(before, slots.hold.value)
    }

    @Test
    fun theFirstDropHushesAndAsks() {
        slots.onDrop()
        assertTrue(slots.hushed())
        assertNotNull(slots.pendingAsk())
        assertNull("the budget moves only with a link", slots.cap(null))
        assertEquals(BleSlotReserve.HUSH_MS, slots.msUntilDue())
        now += BleSlotReserve.HUSH_MS
        assertTrue("no dial of ours starts while the ask stands", slots.hushed())
        now += BleSlotReserve.ASK_MS - BleSlotReserve.HUSH_MS
        assertFalse(slots.hushed())
        assertNull(slots.pendingAsk())
        assertTrue("an ask no link could answer lapses", slots.lapsed())
        assertFalse("once", slots.lapsed())
        assertNull("and gives nothing up late", slots.onShed(ADDRESS, 6))
    }

    @Test
    fun dropsMinutesApartEachAsk() {
        // A refused puck most likely sleeps until it is pressed long again, so the next drop is the next press: the old
        // rule, a second drop within a minute, never gave a link up for someone who presses every two minutes.
        slots.onDrop()
        now += 120_000
        assertNull(slots.pendingAsk())
        slots.onDrop()
        assertNotNull(slots.onShed(ADDRESS, 6))
        assertEquals(5, slots.cap(null))
    }

    /** One look of the transport's connect loop at the ask, a dial or a read of its own running or not. */
    private suspend fun look(connecting: Boolean): SlotShedPolicy.Choice? {
        val ask = slots.pendingAsk() ?: return null
        return SlotShedPolicy.answer(
            connecting = connecting || slots.awaiting(),
            orphansTried = ask.orphansTried,
            fromOrphans = { false.also { slots.onOrphansTried() } },
            spares = { emptySet() },
            links = {
                listOf("near" to -50.0, "weak" to -80.0).map { (id, score) ->
                    SlotShedPolicy.Held(id, score, ageMs = 60_000, busy = false, doorbell = false, elsewhere = false)
                }
            },
        )
    }

    private fun shedOf(choice: SlotShedPolicy.Choice?) = (choice as? SlotShedPolicy.Choice.Shed)?.link?.nodeId

    @Test
    fun anOwnReadThatFilledTheTableCostsNoLink() =
        runTest {
            slots.onDrop()
            assertEquals("the read is let end", SlotShedPolicy.Choice.None, look(connecting = true))
            val token = checkNotNull(slots.awaitDown(setOf(ADDRESS)))
            assertEquals("and its ACL go down", SlotShedPolicy.Choice.None, look(connecting = false))
            assertFalse("another connection's", slots.onAclDown("11:22:33:44:55:66"))
            assertTrue(slots.onAclDown(ADDRESS))
            assertEquals(1L, slots.freed.value)
            assertNull("answered", look(connecting = false))
            assertNull(slots.cap(null))
            assertFalse(slots.onOverdue(token))
        }

    @Test
    fun anOwnReadWhoseAclWentDownBeforeItsResultCostsNoLink() {
        slots.onDrop()
        slots.onAclDown(ADDRESS)
        assertNull(slots.awaitDown(setOf(ADDRESS)))
        assertEquals(1L, slots.freed.value)
        assertNull(slots.pendingAsk())
        // Up again since, it is a connection that has yet to end.
        slots.onDrop()
        slots.onAclDown(ADDRESS)
        slots.onAclUp(ADDRESS)
        assertNotNull(slots.awaitDown(setOf(ADDRESS)))
        assertEquals(1L, slots.freed.value)
    }

    @Test
    fun anOwnDialWhoseAclStaysUpLeadsToAShedWithoutAnotherDrop() =
        runTest {
            slots.onDrop()
            now += 35_000 // the slowest dial of ours
            assertEquals(SlotShedPolicy.Choice.None, look(connecting = true))
            val token = checkNotNull(slots.awaitDown(setOf(ADDRESS)))
            now += BleSlotReserve.FREED_OVERDUE_MS
            assertFalse("nothing was freed", slots.onOverdue(token))
            assertEquals(0L, slots.freed.value)
            assertEquals("weak", shedOf(look(connecting = false)))
        }

    @Test
    fun anOwnDialThatBecameALinkOrNeverConnectedLeadsToAShedWithoutAnotherDrop() =
        runTest {
            slots.onDrop()
            assertEquals(SlotShedPolicy.Choice.None, look(connecting = true))
            assertEquals("weak", shedOf(look(connecting = false)))
        }

    @Test
    fun theBudgetIsTakenOnceAndHeldUntilTheRelease() {
        shed(links = 6)
        assertEquals(5, slots.cap(null))
        assertEquals("the lower of the two", 2, slots.cap(2))
        assertEquals("the lower of the two", 5, slots.cap(6))
        now += 3_600_000
        assertEquals("no clock ends it", 5, slots.cap(null))
        slots.onDrop()
        assertNull("at most one link per arming", slots.pendingAsk())
        assertFalse(slots.hushed())
        slots.release()
        assertNull(slots.cap(null))
        assertFalse(slots.full(null) { 6 })
        shed(links = 4)
        assertEquals("a new arming may take one again", 3, slots.cap(null))
    }

    @Test
    fun theBudgetNeverFallsBelowOneNorRisesAboveTheShippedOne() {
        shed(links = 1)
        assertEquals(1, slots.cap(null))
        slots.release()
        shed(links = 9)
        assertEquals(PromotionConfig.DEFAULT_MAX_LINKS, slots.cap(null))
    }

    @Test
    fun aDisarmBeforeTheAnswerClosesNothing() {
        slots.onDrop()
        slots.release()
        assertNull(slots.onShed(ADDRESS, 6))
        assertNull(slots.awaitDown(setOf(ADDRESS)))
        assertNull(slots.cap(null))
    }

    @Test
    fun theSlotIsFreedByTheShedAclsDisconnectOrWhenThatIsOverdue() {
        val token = shed()
        assertFalse("another peer's", slots.onAclDown("11:22:33:44:55:66"))
        assertEquals(0L, slots.freed.value)
        assertTrue(slots.onAclDown(ADDRESS))
        assertEquals(1L, slots.freed.value)
        assertFalse("told once", slots.onOverdue(token))
        assertFalse(slots.onAclDown(ADDRESS))
        assertTrue("and known if it comes back", slots.onAclUp(ADDRESS))
        slots.release()
        assertFalse(slots.onAclUp(ADDRESS))
        val lost = shed()
        assertTrue("the edge never came", slots.onOverdue(lost))
        assertEquals(2L, slots.freed.value)
        slots.release()
        val old = shed()
        slots.release()
        assertFalse("a disarmed ask frees nothing", slots.onOverdue(old))
    }

    @Test
    fun anOrphanAnswersTheAskAndCostsNoLink() {
        slots.onDrop()
        assertFalse(checkNotNull(slots.pendingAsk()).orphansTried)
        slots.onOrphansTried()
        assertTrue("looked at once per ask", checkNotNull(slots.pendingAsk()).orphansTried)
        assertNotNull(slots.awaitDown(setOf(ADDRESS)))
        assertTrue(slots.onAclDown(ADDRESS))
        assertNull(slots.cap(null))
        assertNull(slots.pendingAsk())
        slots.onDrop()
        assertFalse("a new ask looks again", checkNotNull(slots.pendingAsk()).orphansTried)
        val kept = checkNotNull(slots.awaitDown(setOf(ADDRESS)))
        assertFalse("an orphan that would not go frees nothing", slots.onOverdue(kept))
        assertNotNull("and the ask goes on to a link", slots.pendingAsk())
    }

    @Test
    fun aDropWhileTheAskStandsDoesNotStartItOver() {
        slots.onDrop()
        slots.onOrphansTried()
        now += 10_000
        slots.onDrop()
        assertTrue(checkNotNull(slots.pendingAsk()).orphansTried)
        now += BleSlotReserve.ASK_MS - 10_000
        assertNull("its own time", slots.pendingAsk())
    }

    @Test
    fun aFullMeshHasNoCandidatesSoNothingIsSwapped() {
        // The peer given up, for being on Wi-Fi Aware too, is the strongest around: it would beat the weakest link at
        // once, whose own peer would then beat the next. And the weakest link may be the call's.
        shed(links = 3)
        val links = listOf(held("b", -70.0), held("call", -85.0))
        val config = PromotionConfig(maxLinks = checkNotNull(slots.cap(null)))
        val snaps = listOf(snap("strong", -50.0))
        assertEquals("the fault this guards", listOf("call"), PromotionPolicy.decide(snaps, links, emptySet(), config).evict)
        val candidates = if (slots.full(null) { links.size }) emptyList() else snaps
        assertEquals(PromotionPolicy.Decision(emptyList(), emptyList()), PromotionPolicy.decide(candidates, links, emptySet(), config))
        assertFalse("a link that ends reopens its place", slots.full(null) { links.size - 1 })
    }

    @Test
    fun thePromotionTheDialsInFlightAndTheAdmissionAllKeepToTheBudget() {
        shed(links = 3)
        val cap = checkNotNull(slots.cap(null))
        val links = listOf(held("b", -70.0), held("c", -72.0))
        val config = PromotionConfig(maxLinks = cap)
        assertEquals(emptyList<String>(), PromotionPolicy.decide(listOf(snap("new", -71.0)), links, emptySet(), config).promote)
        // One link short, but the dial for it is already in flight.
        val one = PromotionPolicy.decide(listOf(snap("new", -71.0)), links.take(1), emptySet(), config)
        assertEquals(listOf("new"), one.promote)
        assertEquals(emptyList<String>(), DialPlan.decision(one, null, cap, linkCount = 1) { 1 }.promote)
        val verdict = BleAdmissionPolicy.decide("a", "b", sighted = false, heldLinkAgeMs = null, atCap = links.size >= cap)
        assertEquals(BleAdmissionPolicy.Verdict.Refuse, verdict)
    }

    @Test
    fun everyGateInTheTransportReadsTheReserve() {
        // No JVM test builds the transport: each gate is pinned in the function it guards.
        listOf(
            "ordinaryCandidates" to "if (slots.hushed() || slotsFull()) return emptyList()",
            "lonelyCandidates" to "if (slots.hushed()) return emptyList()",
            "maybeReadGatt" to "if (slots.hushed() || slotsFull()) return",
            "isBoostTrigger" to "} && !slotsFull()",
            "floorScan" to "val reserved = links.isNotEmpty() && slotsFull()",
            "floorScan" to "val floor = audioFloors || reserved || demand == ScanDemandPolicy.Demand.Floor",
            "maybeReadGatt" to "noteOwnEnd(address, result.connected)",
            "initiateTo" to "noteOwnEnd(device.address, connected = true)",
            "initiateTo" to "noteOwnEnd(device.address, connected = orphans.aclUp(device.address))",
            "answerSlotAsk" to
                "connecting = inFlightSnapshot().isNotEmpty() || gattPayloads.current != null || slots.awaiting(),",
            "awaitSlotFreed" to "wake()",
            "noteColdSightings" to "val full = slotsFull()",
            "noteColdSightings" to "promotes = dialsBack && !full && DialPlan.promotes(snap, linkSnaps, backoff, config),",
        ).forEach { (function, gate) ->
            val opens = listOf("    private fun $function(", "    private suspend fun $function(")
            val body = transport.dropWhile { line -> opens.none(line::startsWith) }.takeWhile { it != "    }" }
            assertEquals("$function: $gate", 1, body.count { code(it) == gate })
        }
    }

    @Test
    fun theTransportReadsTheDebugCapOnlyThroughTheReserve() {
        // The three readers sit in the transport, which no JVM test builds: one that went back to the debug cap alone
        // would quietly take the button's slot again.
        val source = transport.map(::code)
        val reads = source.filter { "debugCap" in it }
        val known =
            listOf(
                "@Volatile private var debugCap",
                "debugCap = it",
                "slots.cap(debugCap)",
                "slots.full(debugCap,",
            )
        assertEquals(emptyList<String>(), reads.filter { line -> known.none { it in line } })
        val effective = source.filter { "effectiveCap()" in it && "fun effectiveCap" !in it }
        listOf("PromotionConfig(maxLinks = effectiveCap()", "val cap = effectiveCap()", "val atCap = effectiveCap()").forEach { reader ->
            assertEquals(reader, 1, effective.count { reader in it })
        }
    }

    @Test
    fun roomReadsMakingUntilTheShedLinksEntryIsFreeThenKept() {
        assertEquals(BleSlotReserve.Room.NONE, slots.room())
        assertNull(slots.msUntilRoomDue())
        slots.onDrop()
        assertEquals(BleSlotReserve.Room.MAKING, slots.room())
        assertEquals(BleSlotReserve.ASK_MS, slots.msUntilRoomDue())
        val overdue = checkNotNull(slots.onShed(ADDRESS, 6))
        now += 1_000
        assertEquals("the budget is taken seconds before the entry is free", BleSlotReserve.Room.MAKING, slots.room())
        assertEquals(BleSlotReserve.FREED_OVERDUE_MS - 1_000, slots.msUntilRoomDue())
        assertTrue(slots.onAclDown(ADDRESS))
        assertEquals(BleSlotReserve.Room.KEPT, slots.room())
        assertNull(slots.msUntilRoomDue())
        slots.onDrop()
        assertEquals("a drop with the link given up asks nothing", BleSlotReserve.Room.KEPT, slots.room())
        slots.release()
        assertEquals(BleSlotReserve.Room.NONE, slots.room())
        assertFalse(slots.onOverdue(overdue))
    }

    @Test
    fun roomIsKeptOnceTheShedIsOverdueEvenWithNoCheck() {
        shed()
        now += BleSlotReserve.FREED_OVERDUE_MS - 1
        assertEquals(BleSlotReserve.Room.MAKING, slots.room())
        now += 1
        assertEquals("a transport stopped before its overdue check", BleSlotReserve.Room.KEPT, slots.room())
    }

    @Test
    fun roomIsNoneOnceAnAskLapsesOrAnEntryOfTheMeshsOwnIsFreed() {
        slots.onDrop()
        now += BleSlotReserve.ASK_MS - 1
        assertEquals(BleSlotReserve.Room.MAKING, slots.room())
        now += 1
        assertEquals(BleSlotReserve.Room.NONE, slots.room())
        slots.onDrop()
        assertEquals(BleSlotReserve.Room.MAKING, slots.room())
        assertNotNull(slots.awaitDown(setOf(ADDRESS)))
        assertTrue(slots.onAclDown(ADDRESS))
        assertEquals("no link went: the table may fill again", BleSlotReserve.Room.NONE, slots.room())
    }

    private companion object {
        const val ADDRESS = "6A:00:00:00:00:01"
    }
}
