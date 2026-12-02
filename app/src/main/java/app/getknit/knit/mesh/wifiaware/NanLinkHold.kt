package app.getknit.knit.mesh.wifiaware

/**
 * The peers a live call holds a Wi-Fi Aware link to (`MeshTransport.holdLink`, docs/VOICE_CALLS.md §3.11): while one is
 * held, its link is not torn down for being idle ([NanLinkLife]). A sliding TTL renewed by the call's next ask, so a
 * hold lapses on its own once the call ends or its process dies; capped, since a phone is in one call at a time. Pure,
 * so `NanLinkHoldTest` pins it; `@Synchronized` for the callers' threads against the link supervisors'.
 */
internal class NanLinkHolds(
    private val clock: () -> Long,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxRearms: Int = DEFAULT_MAX_REARMS,
    private val maxSlowFails: Int = DEFAULT_MAX_SLOW_FAILS,
) {
    private val until = HashMap<String, Long>()

    /**
     * One peer's hold episode (#362): from its first ask until its hold lapses on the clock ([heldUntil], the TTL past its
     * last ask), or a link to it refunds it ([noteLinked]). Kept apart from [until] on purpose: the [maxEntries] cap evicts a
     * hold, and an evicted peer's next ask must not start a fresh episode with its budgets refunded — with three held peers
     * every ask cycle would evict one. Only a lapse on the clock ends an episode; [MAX_EPISODES] bounds the map.
     */
    private class Episode(
        var heldUntil: Long,
        var rearms: Int = 0,
        var slowFails: Int = 0,
    )

    private val episodes = HashMap<String, Episode>()

    /** Holds [nodeId]'s link for [ttlMs] from now. A hold whose episode lapsed starts a new one: its budgets are refunded. */
    @Synchronized
    fun note(nodeId: String) {
        val now = clock()
        until.values.removeAll { it <= now }
        if (nodeId !in until && until.size >= maxEntries) until.entries.minByOrNull { it.value }?.let { until.remove(it.key) }
        until[nodeId] = now + ttlMs
        episodes.values.removeAll { it.heldUntil <= now } // lapsed on the clock: the next ask is a new episode
        episodes.getOrPut(nodeId) { Episode(heldUntil = 0L) }.heldUntil = now + ttlMs
        if (episodes.size > MAX_EPISODES) {
            val oldest = episodes.entries.filter { it.key != nodeId }.minByOrNull { it.value.heldUntil }
            oldest?.let { episodes.remove(it.key) }
        }
    }

    /** Whether [nodeId]'s link is held now. */
    @Synchronized
    fun isHeld(nodeId: String): Boolean = (until[nodeId] ?: return false) > clock()

    /** Whether any link is held now: a call wants its link, so the plane does not go dormant ([NanDormancyPolicy]). */
    @Synchronized
    fun anyHeld(): Boolean {
        val now = clock()
        return until.values.any { it > now }
    }

    /**
     * Whether [nodeId] is held and its hold episode may spend another subscribe re-arm hunting it: at most [maxRearms]
     * until a link to it comes up ([noteLinked]) or its hold lapses and a new one begins ([note]). Nothing a re-arm
     * causes refunds it: a re-arm brings a fresh session and fresh matches, never a link by itself.
     */
    @Synchronized
    fun mayRearm(nodeId: String): Boolean = isHeld(nodeId) && (episodes[nodeId]?.rearms ?: 0) < maxRearms

    /** A subscribe re-arm went out for held [nodeId] ([mayRearm]'s budget). */
    @Synchronized
    fun noteRearm(nodeId: String) {
        if (isHeld(nodeId)) episodes[nodeId]?.let { it.rearms++ }
    }

    /**
     * Whether [nodeId] is held and its episode still exempts it from the bulk fail-cooldown (`BulkWantTracker`): until
     * [maxSlowFails] slow failures ([noteSlowFail]). A fast fail never spends it — a dial right after a held window closes
     * can fail fast, and the connect backoff paces those — but a dial that ran out the handshake timeout is a wedged
     * responder's signature, and at the flat 10 s backoff it would hold the one initiator NDI most of the call.
     */
    @Synchronized
    fun exemptsCooldown(nodeId: String): Boolean = isHeld(nodeId) && (episodes[nodeId]?.slowFails ?: 0) < maxSlowFails

    /** A dial to held [nodeId] failed slowly (the handshake timeout, or after its socket was up). */
    @Synchronized
    fun noteSlowFail(nodeId: String) {
        if (isHeld(nodeId)) episodes[nodeId]?.let { it.slowFails++ }
    }

    /** A link to [nodeId] came up: the hunt worked, so its episode's re-arms and slow failures are refunded. */
    @Synchronized
    fun noteLinked(nodeId: String) {
        episodes[nodeId]?.let {
            it.rearms = 0
            it.slowFails = 0
        }
    }

    /** `id(re-arms/slow fails spent)` per held peer, for the transport's state and re-arm lines. */
    @Synchronized
    fun debug(): String {
        val now = clock()
        return until.entries.filter { it.value > now }.joinToString(" ") { (id, _) ->
            "$id(${episodes[id]?.rearms ?: 0}/${episodes[id]?.slowFails ?: 0})"
        }
    }

    @Synchronized
    fun clearAll() {
        until.clear()
        episodes.clear()
    }

    companion object {
        /** Past two of a walkie call's 10 s asks, so one late ask never lets its link go. */
        const val DEFAULT_TTL_MS = 25_000L
        const val DEFAULT_MAX_ENTRIES = 2

        /**
         * Subscribe re-arms one hold episode may spend hunting its peer (#362). Three at the 15 s re-arm cooldown is about
         * 45 s of hunting after a held link closes, inside the 45 s freshness the hunt also needs; a peer three fresh
         * subscribe sessions did not match is not one more re-arm away.
         */
        const val DEFAULT_MAX_REARMS = 3

        /**
         * Slow failures one hold episode takes before its peer is back under the 120 s bulk fail-cooldown (#362): the
         * second puts it there. One is a responder busy for a moment; two in a row, 25 s apart, is one wedged.
         */
        const val DEFAULT_MAX_SLOW_FAILS = 2

        /** Episodes kept at once: far above the peers any call holds, so the bound never refunds a live call's budget. */
        const val MAX_EPISODES = 16
    }
}

/** When a Wi-Fi Aware link's sync is over and it comes down (`WifiAwareTransport.superviseLink`). Pure. */
internal object NanLinkLife {
    /**
     * Whether a link [idleMs] quiet and [ageMs] old is done, on a side whose idle teardown is [quiescenceMs] and whose
     * absolute window is [windowMs]. A [held] link is never done for being idle — the call that holds it wants it between
     * its bursts — but its window still ends it: a responder has no other way to tell a dead initiator from a quiet one,
     * and the hold raises the link again at once.
     */
    fun done(
        idleMs: Long,
        ageMs: Long,
        quiescenceMs: Long,
        windowMs: Long,
        held: Boolean,
    ): Boolean = (!held && idleMs >= quiescenceMs) || ageMs >= windowMs

    /**
     * Whether custody's live answer to the peer, carried by this plane ([answerLive]: `CustodyProgress.answerCarrier` names
     * Wi-Fi Aware), holds a link [ageMs] old not idle: only while the link drained within the last [spanMs] (the side's own
     * uncontended quiescence), [sinceDrainMs] ago, or null if it never has. Custody cuts its next round as the link drains
     * (custody-carry-policy §2, revision 13), so an answer on a link that drains is between rounds, and a quiescence close
     * there would leave its releases unjudged. A link that stopped draining (a peer that reads slowly or not at all) gets no
     * hold: its answer would send nothing more on it, and the path is the single NDI. Only within [windowMs]
     * (`SYNC_MAX_WINDOW_MS`, on either role): an answer is no reason to hold the one data path longer than a sync may last,
     * and a responder's longer backstop is for a dead initiator.
     *
     * A path that has not drained yet ([sinceDrainMs] null) is held while it is under one [spanMs] old: `answerCarrier`
     * names Wi-Fi Aware from the digest's landing, before the first round is cut, so a contended initiator would otherwise
     * close a fresh path before its answer starts.
     *
     * The writer touches the link's activity after the same flush that drains it, so against the side's own quiescence the
     * hold adds nothing; what it changes is the initiator's contended linger, which a draining answer does not pay. A
     * quiescence close never waits for what the kernel's TCP send buffer below the count still holds (custody-carry-policy
     * §9's owed item): a drain is the flush returning, not the bytes leaving the radio.
     */
    fun answerHeld(
        answerLive: Boolean,
        sinceDrainMs: Long?,
        spanMs: Long,
        ageMs: Long,
        windowMs: Long,
    ): Boolean = answerLive && (sinceDrainMs ?: ageMs) < spanMs && ageMs < windowMs
}
