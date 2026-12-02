package app.getknit.knit.mesh.bluetooth

/**
 * How Bluetooth audio moves the presence scan (#362): what [BtAudioState] bans of the hunt and when it floors the scan.
 *
 * A2DP [BtAudioState.Streaming] does both, whatever else holds: the music and our own dials share the one radio. Call
 * audio ([BtAudioState.Call], SCO or LE Audio) backs off only while nobody is lost. The phone on the headset may be the
 * side that dials a pair back, and its peer never dials it (the larger id dials), so if a link of its own drops in a
 * walkie, a floored scan or a banned hunt would leave the pair apart for a settled gap (120 s or more) with neither side
 * acting. So under a call it keeps the hunt for a lost peer ([lostWanted]) and gives up only the in-use hunt with nobody
 * lost, and floors only with a link held and nobody lost: zero links never floor, as without audio.
 */
internal object BtAudioPolicy {
    /** Whether [audio] bans this window's hunt: streaming always; a call only while nobody is [lostWanted]. */
    fun bansHunt(
        audio: BtAudioState,
        lostWanted: Boolean,
    ): Boolean =
        when (audio) {
            BtAudioState.Streaming -> true
            BtAudioState.Call -> !lostWanted
            else -> false
        }

    /**
     * Whether [audio] floors the scan on its own (the demand check may still floor it): streaming always; a call only with
     * [links] held and nobody [lostWanted].
     */
    fun floors(
        audio: BtAudioState,
        links: Int,
        lostWanted: Boolean,
    ): Boolean =
        when (audio) {
            BtAudioState.Streaming -> true
            BtAudioState.Call -> links > 0 && !lostWanted
            else -> false
        }

    /**
     * Whether moving from [from] to [to] floors or bans less: Streaming → Call, or either → Idle / Connected. Such a
     * change wakes the scan (after a settle), since `contended` alone never shows Streaming → Call; a tightening change
     * wakes nothing, as the next gap floors on its own.
     */
    fun relaxes(
        from: BtAudioState,
        to: BtAudioState,
    ): Boolean = strictness(to) < strictness(from)

    // How much of the scan an audio state takes away: Streaming floors and bans always, Call only with nobody lost.
    private fun strictness(audio: BtAudioState): Int =
        when (audio) {
            BtAudioState.Streaming -> 2
            BtAudioState.Call -> 1
            else -> 0
        }

    /** The suffix the scan's floor and hunt lines name audio by (`streaming`, `call`), never the profile. */
    fun label(audio: BtAudioState): String = audio.name.lowercase()
}

/**
 * The audio state a change is judged against ([BtAudioPolicy.relaxes]): the last one fully handled, not the last one
 * seen. A relaxing change's settle can be cut short by the next change (`collectLatest`), and then the net move counts:
 * a walkie starting during music reads Streaming → Connected (A2DP suspends) → Call (SCO opens about 1 s later), and
 * Streaming → Call relaxes though Connected → Call alone does not. The first state seen is the baseline, never a change.
 *
 * For one collector: [judge] each state as it arrives, act, then [handled] it once the action finished.
 */
internal class AudioBaseline {
    private var base: BtAudioState? = null

    /** Whether [next] relaxes against the baseline, or null for the first state seen (which becomes the baseline). */
    fun judge(next: BtAudioState): Boolean? {
        val from = base
        if (from == null) base = next
        return from?.let { BtAudioPolicy.relaxes(it, next) }
    }

    /** [state]'s change was handled in full: later changes are judged against it. */
    fun handled(state: BtAudioState) {
        base = state
    }
}

/**
 * The peers whose link of ours ended on its own (`eof`, `silent`) on the side that dials them back, by when, held until
 * they link again or [held]'s hold runs out: [BtAudioPolicy]'s "lost" under a call, beside [RangeHunt]'s drops at range.
 * A link SCO starves drops near, not at range, so [RangeHunt] alone never holds it (#362).
 *
 * Pure and thread-safe: the transport's link edges and its scan loop both touch it.
 */
internal class OwnDrops {
    private val droppedAt = HashMap<String, Long>()

    /** [peerNodeId]'s link dropped at [now], and this phone dials it back. */
    @Synchronized
    fun onDrop(
        peerNodeId: String,
        now: Long,
    ) {
        droppedAt[peerNodeId] = now
    }

    /** [peerNodeId] linked again. */
    @Synchronized
    fun onLinkUp(peerNodeId: String) {
        droppedAt.remove(peerNodeId)
    }

    /** Whether any peer dropped less than [holdMs] before [now]; older drops are forgotten. */
    @Synchronized
    fun held(
        now: Long,
        holdMs: Long,
    ): Boolean {
        droppedAt.values.removeAll { now - it >= holdMs }
        return droppedAt.isNotEmpty()
    }

    /** Forgets every peer: the transport stopped. */
    @Synchronized
    fun clear() = droppedAt.clear()
}
