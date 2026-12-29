package app.getknit.knit.mesh.lab

import org.robolectric.shadows.ShadowLog

/*
 * The spool's C-9.6-5 hold-backs, per frame (`ScopeSync`'s `holdBack`): the metric counts every id a worker held back, and a
 * scenario that judges one DM must not count another frame's (a ctl DM the same round met), so it reads the worker's own
 * log line for that id and sender.
 */

// `ScopeSync`'s `LOG_HASH_CHARS`: the id and sender prefixes its log lines print.
private const val HOLD_BACK_ID_CHARS = 8

/** How many times a spool worker held back a copy of [frameId] from [senderId] (C-9.6-5), read off its log line. */
internal fun heldBackCount(
    frameId: String,
    senderId: String,
): Int {
    val line = "re-seal ${frameId.take(HOLD_BACK_ID_CHARS)} from ${senderId.take(HOLD_BACK_ID_CHARS)} held back"
    return ShadowLog.getLogs().count { line in it.msg }
}
