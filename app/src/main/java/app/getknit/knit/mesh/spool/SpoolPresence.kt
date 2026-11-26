package app.getknit.knit.mesh.spool

import app.getknit.knit.mesh.PRESENCE_LINGER_MS

/**
 * The DM peers the Internet plane is currently a path to. A scope existing proves nothing about its peer:
 * it is derived from the pairwise ratchet root, so it stays subscribed and converged while its peer sits
 * switched off in a drawer, and reading that as reach put two long-dead emulators under "reachable via
 * relay" the day Diagnostics shipped (ADR 2026-09.2ajk). Only [ScopeStatus.peerSeenAt] — that peer's own
 * recent traffic, within [lingerMs] of [now] — is evidence, and only on a connected spool. The label is the
 * DM peer's node id, so a group scope's `g-…` matches no peer; a retiring scope is a drained rotation and
 * carries nothing new either way.
 *
 * This is the presence dot's rule, at [PRESENCE_LINGER_MS]. The mesh's routes — `AckSync`'s and `ReadSync`'s spool
 * routes and the LoRa plane's Internet cover — read [spoolRoutePeers] instead (ADR 2026-11.b9q8): a stamp a pulled
 * 12 h old profile may set is a fine thing to tell a reader and a wrong one to hold a DM off the air for.
 */
fun spoolPresentPeers(
    spools: List<SpoolStatus>,
    now: Long,
    lingerMs: Long = PRESENCE_LINGER_MS,
): Set<String> = present(spools, now, lingerMs) { it.peerSeenAt }

/**
 * The DM peers a connected spool is a **route** to, at [lingerMs] of [now] (ADR 2026-11.b9q8): [ScopeStatus.peerLiveAt],
 * set only by a frame the peer pushed this moment or one under 15 minutes old, never by a blob this device uploaded.
 * Never more than [spoolPresentPeers] at the same window, since every live stamp is a seen one too.
 */
fun spoolRoutePeers(
    spools: List<SpoolStatus>,
    now: Long,
    lingerMs: Long,
): Set<String> = present(spools, now, lingerMs) { it.peerLiveAt }

private inline fun present(
    spools: List<SpoolStatus>,
    now: Long,
    lingerMs: Long,
    stamp: (ScopeStatus) -> Long?,
): Set<String> =
    spools
        .filter { it.connected }
        .flatMap { it.scopes }
        .filter { scope -> !scope.retiring && stamp(scope)?.let { now - it <= lingerMs } == true }
        .mapTo(mutableSetOf()) { it.label }
