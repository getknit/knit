package app.getknit.knit.mesh

import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RelayEnvelope

/**
 * When a frame arriving over a **store-and-forward** plane is evidence that its *author* is currently
 * there, as opposed to evidence that somebody's storage still holds something it wrote long ago.
 *
 * Both planes that need this key presence on the frame's `senderId`, and on both of them a frame is
 * routinely handed over by somebody other than its author:
 *  - **LoRa** (`mesh/lora/`) — the ADR 044 bridge backfill re-serves history by design, the ADR 039
 *    re-offer replays old DMs, and `InboundPipeline.onDeliver` re-fans anything first-seen.
 *  - **The Internet plane** (`mesh/spool/`) — a spool holds blobs for 48 h and a client pulls whatever
 *    it lacks whenever it next connects, so a scope yields old frames as a matter of course.
 *
 * Without an age rule a phone that has been switched off for days reads as a live neighbour: its last
 * frames are still in somebody's custody, still get re-fanned, and still name it as their author.
 * `onDeliver` even re-fans over LoRa a frame the Internet plane pulled off a spool moments earlier, which
 * is how a node nobody had seen in days arrived on the air of a mesh it was never part of (ADR
 * 2026-09.2ajk).
 *
 * **Two windows, because the two stamps mean different things:**
 *  - a `profile`'s `sentAt` is a **publish** stamp its author refreshes on a cadence
 *    (`MeshManager.PROFILE_REPUBLISH_MS`, 12 h) while the profile *version* stays put, so a live node's
 *    beacon is always inside [PRESENCE_PROFILE_MS] and a node that stopped republishing simply ages out.
 *    It has to stay evidence at all: a peer whose board comes up beacons its profile *first*, and that
 *    first hearing is what fires the ADR 039 re-offer of the DMs waiting for it.
 *  - everything else is live traffic when it is live at all, so it gets [PRESENCE_FRESH_MS] — the same
 *    window LoRa's fan-out applies before transmitting, which is what makes a backfilled or re-offered
 *    frame fail here while the live copy of the same frame passes.
 *
 * Deliberately **not** `LoraFramePolicy.isFresh`, which shares one of those numbers: that predicate
 * short-circuits **true** for every non-chat type, which is right for "may this ride" and exactly wrong
 * for "does this prove anyone is there". Answering different questions is why they stay separate
 * (`LoraFramePolicyTest.presenceIsNotFreshness`).
 *
 * Presence only — never a delivery gate. A frame that fails this is still decoded, delivered, custodied
 * and relayed exactly as before; a caller that lets it decide anything else turns its plane into a
 * propagation black hole for the very backfill the bridge exists to serve.
 */
internal fun isPresenceEvidence(
    env: RelayEnvelope,
    now: Long,
): Boolean =
    !futureDated(env, now) &&
        now - env.sentAt <= if (env.type == FrameType.PROFILE) PRESENCE_PROFILE_MS else PRESENCE_FRESH_MS

/**
 * Whether a frame pulled from or fanned out by a spool says its author is on that spool **now**, closely enough to
 * route by (ADR 2026-11.b9q8): the LoRa plane's Internet cover, `AckSync`'s spool route and `ReadSync`'s quick spool push
 * all spend air or chain keys on the answer. Stricter than [isPresenceEvidence], which the presence dot keeps:
 *  - a [live] frame — a spool `event` for a blob that is new to us, which the spool fans out to every subscriber but its
 *    uploader (§7.2), so its author pushed it this moment — counts inside [isPresenceEvidence]'s windows;
 *  - anything else must itself be under [PRESENCE_FRESH_MS] old, a profile included. A pulled profile 12 h old proves
 *    its author was on the relay once in those 12 h, which is a fine thing to tell a reader and a wrong one to hold a
 *    DM off the air for.
 * The caller has already excluded blobs this device uploaded itself; nothing here can tell those apart.
 */
internal fun isRouteEvidence(
    env: RelayEnvelope,
    now: Long,
    live: Boolean,
): Boolean = isPresenceEvidence(env, now) && (live || now - env.sentAt <= PRESENCE_FRESH_MS)

/**
 * A `sentAt` further ahead of our clock than custody would take ([Protocol.MAX_FUTURE_SKEW_MS]). Without the bound any
 * future stamp reads as fresh for as long as a store keeps re-serving the frame.
 */
private fun futureDated(
    env: RelayEnvelope,
    now: Long,
): Boolean = env.sentAt > now + Protocol.MAX_FUTURE_SKEW_MS

/** How recent live traffic must be to say its author is here: LoRa's fan-out freshness window. */
internal const val PRESENCE_FRESH_MS = 15 * 60_000L

/**
 * How old a `profile`'s publish stamp may be and still say its author is here: the 12 h republish cadence
 * plus an hour of slack, so a beacon from a node that is merely idle never falls off while a node that
 * has stopped republishing does.
 */
internal const val PRESENCE_PROFILE_MS = 13 * 60 * 60_000L

/**
 * How long presence lingers after the evidence for it: fifteen minutes, the same as [PRESENCE_FRESH_MS]. There are no
 * periodic cues on either plane, so a peer that is present but quiet must not blink out between messages, but a peer
 * that walked away must not read reachable for most of an hour after (ADR 2026-10.fw8g's amendment; it was 45 min,
 * LoRa's number). `LoraMeshTransport`'s own `REACHABLE_LINGER_MS` stays separate and stays at 45: that one is a routing
 * linger the plane sweeps against, this one is how long a reader of the presence dot or Diagnostics is told a path
 * exists. Never a route: the walkie's send path reads `TalkRadioPaths`, not this.
 */
internal const val PRESENCE_LINGER_MS = 15 * 60_000L

/**
 * How recently a peer must have pushed into a scope on a connected spool for the mesh to treat the spool
 * as that peer's path (ADR 2026-09.y5f3): `AckSync` sends a room tick there first, `ReadSync` pushes a read there, and
 * the LoRa plane keeps every DM-form frame to such a peer off the air. Read against `ScopeStatus.peerLiveAt`, the stamp
 * [isRouteEvidence] writes, never the presence dot's `peerSeenAt` (ADR 2026-11.b9q8). The same window as
 * [PRESENCE_FRESH_MS], the evidence rule it rests on, and now as [PRESENCE_LINGER_MS] too; kept a constant of its own
 * because this one spends chain keys and airtime and that one is a statement to a reader, so either may move without
 * the other.
 */
internal const val SPOOL_COVER_MS = 15 * 60_000L
