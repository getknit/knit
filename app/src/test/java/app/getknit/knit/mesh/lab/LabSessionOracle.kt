package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.RatchetPeerState

// The DM-session half of `MeshLab.assertConverged`'s oracle, kept out of the class (detekt's LargeClass).

/** [a] and [b]'s sides of their DM session agree ([sessionsAgree]), or one side holds its answer by design ([heldAnswer]). */
internal suspend fun pairAgrees(
    a: LabNode,
    b: LabNode,
): Boolean {
    val sa = a.session(b)
    val sb = b.session(a)
    return sessionsAgree(sa, sb) || heldAnswer(a, sa, b, sb) || heldAnswer(b, sb, a, sa)
}

/**
 * [responder] opened [initiator]'s X3DH init and holds its answer because it never added them (ADR 2026-11.sc3w): one
 * root and era, the responder's side confirmed and never sealed on (`sendEpoch == 0`: a race loser, which sealed its own
 * init first, answers and is never excused), the initiator's unconfirmed. A settled state, not a disagreement, for as
 * long as the responder does not answer inits from the initiator ([LabNode.answersInitsFrom]): once it does, or seals
 * anything to it, the pair must confirm like any other, so the oracle stops excusing it.
 */
private suspend fun heldAnswer(
    responder: LabNode,
    ours: RatchetPeerState?,
    initiator: LabNode,
    theirs: RatchetPeerState?,
): Boolean {
    if (ours?.hasSession != true || theirs?.hasSession != true) return false
    val held =
        ours.confirmed && !ours.weAreInitiator && ours.sendEpoch == 0 && !theirs.confirmed && theirs.weAreInitiator &&
            ours.rootHash == theirs.rootHash && ours.establishedAt == theirs.establishedAt
    return held && !responder.answersInitsFrom(initiator)
}

/**
 * Two sides of one DM session agree when both are confirmed on the same root and era with opposite roles.
 * A pair with no session on either side (a room-only acquaintance) or on one side only (an init still in
 * flight, or a peer that only ever received) has nothing to disagree about.
 */
private fun sessionsAgree(
    a: RatchetPeerState?,
    b: RatchetPeerState?,
): Boolean {
    if (a?.hasSession != true || b?.hasSession != true) return true
    return a.confirmed && b.confirmed && a.rootHash == b.rootHash && a.establishedAt == b.establishedAt &&
        a.weAreInitiator != b.weAreInitiator
}
