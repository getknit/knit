package app.getknit.knit.mesh

import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RelayEnvelope

/**
 * A per-**link** token bucket over a frame anyone in radio range can write: by default the cleartext
 * broadcast-room post ([isRoomPost]). A second one, [groupWalkie], meters the group walkie's flooded frames on
 * their own tokens (ADR 2026-11.ry36); the rest of this note is the room post's case, and holds for those too, except
 * that nothing re-serves a refused walkie frame.
 *
 * Every other bound on a room post is keyed on a node id, and a node id is free — it is the hash of a key
 * pair the sender minted itself — so a flood from one device can wear a fresh identity per frame and slip
 * every per-sender quota (`ForwardRepository.maxPerSender`, the room's per-sender retention cap). A link is
 * not free: it is one radio peer — one NDP, one L2CAP socket — and a device holds one at a time, so metering
 * on the link a frame arrived over gives one attacking device one link's budget however many identities it
 * claims. It is the mesh's per-IP limit.
 *
 * It runs in [MeshRouter] ahead of everything a frame costs — the Ed25519 verify, custody, the moderation
 * model, the relay to every other neighbor — so a refused frame costs one map probe and goes no further: the
 * flood stops at the first honest hop instead of being relayed, re-verified and re-classified across the
 * whole mesh. A refused frame is **not** marked seen, so the custody re-offer (`ForwardSync`) serves it again
 * later through the same meter: a burst over budget is delayed, never vetoed, and the carried sets still
 * converge — at the metered pace — once the flood stops. Duplicates are deduped *before* the meter and cost
 * nothing, so a dense mesh where every post arrives over every link pays for each post once.
 *
 * Sized to the largest honest burst a link carries: a link-up custody re-serve hands over at most the peer's
 * broadcast quota (`ForwardRepository.DEFAULT_MAX_BROADCAST`, 200) of room posts at once, so [burst] covers
 * that with headroom, and [perMinute] is the sustained rate of a busy room's first copies through one link.
 */
class IngressBudget(
    private val burst: Int = DEFAULT_BURST,
    private val perMinute: Int = DEFAULT_PER_MINUTE,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val metered: (RelayEnvelope) -> Boolean = ::isRoomPost,
) {
    private class Bucket(
        var tokens: Double,
        var refilledAt: Long,
    )

    // Bounded LRU keyed by the transport's attribution of the link. The live neighbor set is small, but links
    // come and go and nothing here may grow with history. An evicted bucket comes back full, which is the
    // same gain as re-linking — a cost the radio already charges in seconds of setup.
    private val buckets =
        object : LinkedHashMap<String, Bucket>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bucket>): Boolean = size > MAX_LINKS
        }

    /** Whether [env] is a frame this budget meters: by default a cleartext broadcast-room post. */
    fun meters(env: RelayEnvelope): Boolean = metered(env)

    /** Takes one token from [link]'s bucket, or returns false when it is empty (the frame is refused). */
    @Synchronized
    fun admit(link: String): Boolean {
        val now = clock()
        val bucket = buckets.getOrPut(link) { Bucket(burst.toDouble(), now) }
        val elapsed = (now - bucket.refilledAt).coerceAtLeast(0L)
        bucket.tokens = minOf(burst.toDouble(), bucket.tokens + elapsed * perMinute / MS_PER_MINUTE)
        bucket.refilledAt = now
        if (bucket.tokens < 1.0) return false
        bucket.tokens -= 1.0
        return true
    }

    companion object {
        /** Room posts one link may hand over at once — a full custody re-serve of the broadcast quota, plus headroom. */
        const val DEFAULT_BURST = 240

        /** Room posts per minute one link may sustain — first copies only, a busy room's worth through one neighbor. */
        const val DEFAULT_PER_MINUTE = 30

        private const val MAX_LINKS = 64
        private const val MS_PER_MINUTE = 60_000.0

        /** A cleartext broadcast-room post: what the default budget meters. */
        fun isRoomPost(env: RelayEnvelope): Boolean = env.type == FrameType.CHAT && env.recipientId == null && env.group == null

        /**
         * A group walkie frame's (ADR 2026-11.ry36): a `gcall` beacon or a `gtalk` chunk, signed by a sender id anyone can
         * mint and relayed one hop by every neighbour, so a flood of them under fresh ids costs every listener in range a
         * verify each unless the link pays first.
         */
        fun isGroupWalkie(env: RelayEnvelope): Boolean = env.type == FrameType.GROUP_CALL || env.type == FrameType.GROUP_TALK

        /**
         * Group walkie frames one link may hand over at once: a few speakers' worth of chunks queued behind a link that
         * came round again, and a rekey's beacons from every member.
         */
        const val GROUP_WALKIE_BURST = 64

        /**
         * Group walkie frames per minute one link may sustain: one speaker's chunks are 125 a minute (one per
         * `WalkiePolicy.CHUNK_MS`, 480 ms), so this is about five speakers at once, or their chunks and every member's
         * beacon (3 a minute each) through one relay. A refused one is lost, never re-served, so it errs generous.
         */
        const val GROUP_WALKIE_PER_MINUTE = 600

        /** The per-link meter on group walkie frames ([isGroupWalkie]), on [clock]. */
        fun groupWalkie(clock: () -> Long = { System.currentTimeMillis() }): IngressBudget =
            IngressBudget(GROUP_WALKIE_BURST, GROUP_WALKIE_PER_MINUTE, clock, ::isGroupWalkie)
    }
}
