package app.getknit.knit.call

/**
 * What a member on a group call's Wi-Fi Direct lane tells its host about itself for choosing bridges (ADR 2026-12.fc65):
 * the members off the lane it [hears] directly over Bluetooth, whether its call audio is on a Bluetooth headset ([sco]:
 * the headset's call link leaves its Bluetooth nearly deaf, #362), whether it is [charging], and whether its battery is
 * low ([batteryLow]).
 */
data class BridgeCandidate(
    val member: String,
    val hears: Set<String>,
    val sco: Boolean = false,
    val charging: Boolean = false,
    val batteryLow: Boolean = false,
)

/**
 * The host's choice of bridges: the fewest lane members whose Bluetooth reaches every member off the lane (ADR
 * 2026-12.fc65). A bridge sends every call frame it gets over the lane out over Bluetooth once, and one broadcast reaches
 * every off-lane member near it, so each extra bridge only spends Bluetooth air.
 *
 * Greedy set cover, which is within a log factor of the fewest and plenty for a handful of members. A member on a headset
 * is passed over while anyone else covers the same members, and used only for those no one else hears; among equals, a
 * charging member, then one whose battery is not low, then the smaller node id, so every host picks the same bridges
 * from the same reports. Pure (`GroupBridgePlanTest`).
 */
object GroupBridgePlan {
    /**
     * Bridges for [offLane] from [candidates]: each chosen member with the off-lane members it covers. An off-lane member
     * nobody hears is left out of every entry (it hears the call only if it hears a lane member's own Bluetooth, as today).
     */
    fun choose(
        offLane: Set<String>,
        candidates: List<BridgeCandidate>,
    ): Map<String, Set<String>> {
        val chosen = LinkedHashMap<String, Set<String>>()
        val left = offLane.toMutableSet()
        // Members on a headset last: they cover only what nobody else can.
        for (tier in listOf(candidates.filterNot { it.sco }, candidates.filter { it.sco })) {
            val pool = tier.filter { it.member !in offLane }.toMutableList()
            while (left.isNotEmpty()) {
                val best =
                    pool
                        .map { it to (it.hears intersect left) }
                        .filter { (_, covers) -> covers.isNotEmpty() }
                        .minWithOrNull(
                            compareByDescending<Pair<BridgeCandidate, Set<String>>> { it.second.size }
                                .thenByDescending { it.first.charging }
                                .thenBy { it.first.batteryLow }
                                .thenBy { it.first.member },
                        ) ?: break
                chosen[best.first.member] = best.second
                left.removeAll(best.second)
                pool.remove(best.first)
            }
        }
        return chosen
    }
}
