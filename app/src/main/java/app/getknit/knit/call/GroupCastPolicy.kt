package app.getknit.knit.call

import app.getknit.knit.mesh.spool.GroupCastReach

/**
 * Whether one of this phone's own group mesh call frames is also cast through a spool into the group's scope (ADR
 * 2026-12.f92p): only for a member the radios cannot reach, never while the group's scope or this phone's talk key
 * could still open for a member who has left. Pure (`GroupCastPolicyTest`).
 */
object GroupCastPolicy {
    /**
     * What the call layer knows that a cast needs (ADR 2026-12.f92p), handed to the mesh's group sends: the call's
     * [groupId]; who is in its session ([inCall], this phone left out), whom a chunk is cast for; whether a member of the
     * session said in its HERE that it holds a cast ticket ([unlocked], `GroupCallManager.castUnlocked`), which a chunk
     * needs on a spool that gates casts by ticket and a beacon does not (#380); and whether this
     * phone's talk key is one no leaver holds ([keySafe], `GroupCallManager.castKeySafe`). A beacon is cast for the
     * group's members, which the mesh reads from the group itself.
     */
    class Ask(
        val groupId: String,
        val inCall: Set<String>,
        val unlocked: Boolean,
        val keySafe: Boolean,
    )

    /** What is sent: a walkie chunk (`gtalk`), a HERE beacon (the talk key) or a LEAVE (the kid alone). */
    enum class Frame { CHUNK, HERE, LEAVE }

    /**
     * Whether [frame] is cast beside its radio and lane copies.
     *
     * - [remintOwed]: this phone owes the group a re-mint of its spool scope (`GroupRootState.remintDueAt`), so the
     *   scope still opens for a member who left: nothing is cast until the re-mint lands.
     * - [keySafe]: this phone's talk key was minted for a roster nobody has since left (`GroupCallManager.castKeySafe`).
     *   A chunk or a HERE under a key a leaver holds is never cast; a LEAVE carries no key.
     * - [castable]: a connected spool would carry the cast (`ScopeSync.canCastGroup`, whose ticket gate a beacon passes
     *   without [Ask.unlocked]).
     * - [forMembers]: who the frame is for — the members in the session for a chunk, the group's members for a beacon,
     *   whose offer reaches the members online. One of them other than [selfId] that is not [reachable] (a radio path,
     *   or this phone's lane) is the reason to cast.
     */
    @Suppress("LongParameterList") // each fact the rule reads, named
    fun casts(
        frame: Frame,
        forMembers: Collection<String>,
        selfId: String,
        reachable: (String) -> Boolean,
        keySafe: Boolean,
        remintOwed: Boolean,
        castable: Boolean,
    ): Boolean {
        if (remintOwed || !castable) return false
        if (frame != Frame.LEAVE && !keySafe) return false
        return forMembers.any { it != selfId && !reachable(it) }
    }

    /**
     * Whether the call screen says the relays are why members out of range hear nothing (docs/VOICE_CALLS.md
     * C-3.15-21), and which reason: only while some current member of the group is [unreached] (no radio path, not on
     * the lane) and the spools' [reach] names one ([GroupCastReach.LOCKED] or [GroupCastReach.NO_CASTS]). Never while
     * this phone owes a re-mint ([remintOwed]) or its talk key is one a leaver holds (not [keySafe]): a ticket or a
     * relay that carries calls would not lift either.
     */
    fun relayGap(
        reach: GroupCastReach,
        unreached: Boolean,
        keySafe: Boolean,
        remintOwed: Boolean,
    ): GroupRelayGap? {
        if (!unreached || !keySafe || remintOwed) return null
        return when (reach) {
            GroupCastReach.LOCKED -> GroupRelayGap.LOCKED
            GroupCastReach.NO_CASTS -> GroupRelayGap.NO_CASTS
            GroupCastReach.CARRIED, GroupCastReach.NONE -> null
        }
    }
}

/**
 * Why a group call reaches no member out of range through the relays, as the call screen says it (docs/VOICE_CALLS.md
 * C-3.15-21): they carry calls only for ticket holders and nobody in the call holds one ([LOCKED]), or they carry no
 * calls at all ([NO_CASTS]).
 */
enum class GroupRelayGap { LOCKED, NO_CASTS }

/**
 * The [GroupCastPolicy.Ask] for the session this phone is in, as its group sends hand it to the mesh (ADR 2026-12.f92p);
 * null outside one, where a LEAVE still goes on this phone's own ticket alone.
 */
fun GroupCallManager.castAsk(): GroupCastPolicy.Ask? =
    state.value?.let { GroupCastPolicy.Ask(it.groupId, it.inCall, castUnlocked(), castKeySafe()) }
