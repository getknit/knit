package app.getknit.knit.call

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupBridgePlanTest {
    private fun c(
        member: String,
        vararg hears: String,
        sco: Boolean = false,
        charging: Boolean = false,
        batteryLow: Boolean = false,
    ) = BridgeCandidate(member, hears.toSet(), sco, charging, batteryLow)

    @Test
    fun oneBridgeThatHearsEveryOffLaneMemberIsEnough() {
        val plan = GroupBridgePlan.choose(setOf("m1", "m2"), listOf(c("a", "m1"), c("b", "m1", "m2"), c("c", "m2")))
        assertEquals(mapOf("b" to setOf("m1", "m2")), plan)
    }

    @Test
    fun theFewestBridgesCoverMembersNoSingleOneHears() {
        val plan = GroupBridgePlan.choose(setOf("m1", "m2", "m3"), listOf(c("a", "m1", "m2"), c("b", "m3"), c("c", "m2")))
        assertEquals(mapOf("a" to setOf("m1", "m2"), "b" to setOf("m3")), plan)
    }

    @Test
    fun aMemberOnAHeadsetIsPassedOverWhileAnyoneElseCoversTheSameMembers() {
        val plan = GroupBridgePlan.choose(setOf("m1", "m2"), listOf(c("a", "m1", "m2", sco = true), c("b", "m1", "m2")))
        assertEquals(mapOf("b" to setOf("m1", "m2")), plan)
    }

    @Test
    fun aMemberOnAHeadsetBridgesOnlyThoseNobodyElseHears() {
        val plan = GroupBridgePlan.choose(setOf("m1", "m2"), listOf(c("a", "m1", "m2", sco = true), c("b", "m1")))
        assertEquals(mapOf("b" to setOf("m1"), "a" to setOf("m2")), plan)
    }

    @Test
    fun amongEqualsAChargingMemberThenOneNotLowThenTheSmallerIdBridges() {
        val off = setOf("m1")
        assertEquals(setOf("z"), GroupBridgePlan.choose(off, listOf(c("a", "m1"), c("z", "m1", charging = true))).keys)
        assertEquals(setOf("z"), GroupBridgePlan.choose(off, listOf(c("a", "m1", batteryLow = true), c("z", "m1"))).keys)
        assertEquals(setOf("a"), GroupBridgePlan.choose(off, listOf(c("z", "m1"), c("a", "m1"))).keys)
    }

    @Test
    fun anOffLaneMemberNobodyHearsIsLeftOutAndNoOneBridgesForNothing() {
        assertEquals(mapOf("a" to setOf("m1")), GroupBridgePlan.choose(setOf("m1", "m2"), listOf(c("a", "m1"), c("b"))))
        assertEquals(emptyMap<String, Set<String>>(), GroupBridgePlan.choose(emptySet(), listOf(c("a", "m1"))))
    }

    @Test
    fun aCandidateThatIsItselfOffTheLaneIsNeverABridge() {
        // A report naming an off-lane member as a candidate (a stale roster) never makes it a bridge.
        assertEquals(mapOf("b" to setOf("m1")), GroupBridgePlan.choose(setOf("m1", "m2"), listOf(c("m2", "m1"), c("b", "m1"))))
    }
}
