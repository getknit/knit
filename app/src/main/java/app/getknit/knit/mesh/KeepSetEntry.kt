package app.getknit.knit.mesh

/**
 * Who an acceptance pass brought into the keep set (the session-set contract §8, revision 173): what waited on a peer's
 * consent is sent only for a peer that just entered, never for one already in it, nor for one still outside.
 * `MeshManager`'s acceptance pass reads the inputs; the rule is here, apart from Android, so it is tested alone.
 */
internal object KeepSetEntry {
    /**
     * Of [candidates] (revision 146's diff: the newly added, a newly accepted group's co-members, those that left
     * `blockedNodeIds`), those in the keep set now ([keptNow]) and not under the previous pass's inputs: in
     * [blockedBefore], or
     * neither added ([addedBefore]), written to ([writtenTo]) nor a co-member of a group accepted then ([coMembersBefore]).
     * [writtenTo] is read now: a DM written since the previous pass brought its peer in at its own seal (revision 170).
     */
    fun entered(
        candidates: Set<String>,
        keptNow: Set<String>,
        blockedBefore: Set<String>,
        addedBefore: Set<String>,
        writtenTo: Set<String>,
        coMembersBefore: Set<String>,
    ): Set<String> =
        candidates.filterTo(HashSet()) {
            it in keptNow && (it in blockedBefore || (it !in addedBefore && it !in writtenTo && it !in coMembersBefore))
        }
}
