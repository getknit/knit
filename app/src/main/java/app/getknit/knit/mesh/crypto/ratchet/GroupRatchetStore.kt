package app.getknit.knit.mesh.crypto.ratchet

/**
 * One member's seed-distribution state for a group — the **outbox** row (docs/GROUP_FORWARD_SECRECY.md
 * §3). Custody of the seed ctl DM is only an accelerator; this row is the source of truth for "does
 * [memberId] hold our current epoch": [sentEpoch]/[sentAt] record the newest distribution attempt,
 * [ackedEpoch]/[ackedAt] the newest `CTL_GROUP_KEY_ACK` — re-send triggers fire while
 * `ackedEpoch < sentEpoch` (or no row).
 */
class GroupKeySendState(
    val groupId: String,
    val memberId: String,
    val sentEpoch: Int,
    val sentAt: Long,
    val ackedEpoch: Int,
    val ackedAt: Long,
)

/**
 * Persistence seam for the group sender-key ratchet state (implemented by
 * `data/ratchet/GroupRatchetRepository` over Room; in-memory fakes in tests) — the [RatchetStore]
 * pattern, same **transaction-agnostic** contract: methods perform only their own row operations, and
 * the caller (via `GroupRatchetSessions`) wraps `applyOpen`/`commitSend`/`insertRecvChain` in the same
 * `db.withWriteTransaction` as the surrounding mutation so state advance and plaintext persistence commit
 * atomically.
 */
@Suppress("TooManyFunctions") // one seam, four row families (send/recv/skipped/outbox); splitting would obscure
interface GroupRatchetStore {
    /**
     * Our newest send chain for [groupId] (the sealing epoch), or null when none was ever minted (or a wipe
     * or a local leave took them all). May be a [GroupRatchetEngine.SendChain.isRetired] row — the number a
     * forced rekey kept so the next mint numbers past it; the seal path is the one reader that needs it.
     */
    suspend fun sendChain(groupId: String): GroupRatchetEngine.SendChain?

    /**
     * Our retained send chains newest-epoch-first (the current one plus the ≤48 h draining previous) — the
     * seeds we re-serve (key-request answer, re-send flush, root gossip). Never a retired row: it has no seed to
     * serve, and an empty one in a `CTL_GROUP_KEY` would be a seed every receiver derives the same wrong chain from.
     */
    suspend fun sendChains(groupId: String): List<GroupRatchetEngine.SendChain>

    /** Persists a mint or a seal advance (PK `(groupId, epoch)` — a mint inserts, an advance updates). */
    suspend fun commitSend(chain: GroupRatchetEngine.SendChain)

    /**
     * The forced rekey of a departure or a rejoin (docs/GROUP_FORWARD_SECRECY.md §4 rule 4, §6.1; ADR
     * 2026-10.xgwj): deletes every send chain for [groupId] — every seed and chain key, the draining previous
     * included — and keeps the newest epoch's number as one [GroupRatchetEngine.SendChain.retired] row, so the
     * next send mints `newest + 1`, never a second epoch under a number receivers already hold (#167). A no-op
     * when we never minted. The retired row stays while it is the newest, and drains through [sweep] like any
     * superseded chain once a mint follows it.
     */
    suspend fun retireSendChains(groupId: String)

    /** Recv chains for the header's coordinates, newest-mint-first (live mint + draining older era). */
    suspend fun recvChains(
        groupId: String,
        senderId: String,
        epoch: Int,
    ): List<GroupRatchetEngine.RecvChain>

    /**
     * The epoch of [senderId]'s newest mint in [groupId] we hold a recv chain for — the greatest `(mintedAt, epoch)` — or
     * null with none: what an ack of its seeds names once the user accepts the group (ADR 2026-12.ajfq, contract revisions
     * 6 and 8). Never the highest epoch number: a sender that wiped and re-minted from epoch 1 keeps its old era's chains
     * draining beside the new one for 48 h, and acking the old era's higher number would raise its acked epoch past
     * epochs we never adopted, so it would never re-send them.
     */
    suspend fun newestMintEpoch(
        groupId: String,
        senderId: String,
    ): Int?

    /** Stored out-of-order keys for exactly `(groupId, senderId, epoch, idx)`, any mint era. */
    suspend fun skippedKeys(
        groupId: String,
        senderId: String,
        epoch: Int,
        idx: Int,
    ): List<GroupRatchetEngine.SkippedKey>

    /** Inserts a freshly adopted recv chain (older mints of the same epoch stay, draining via sweep). */
    suspend fun insertRecvChain(chain: GroupRatchetEngine.RecvChain)

    /**
     * Persists everything a successful open changed: the recv-chain upsert, the skipped-key inserts,
     * and the consumed skipped key — only the mint era the delta names at `(headerSe, headerN)`. A sibling
     * era's key at the same index opens a different frame: deleting it lost that frame for good, read as
     * DUPLICATE on every re-serve, which no key request can repair (#177).
     */
    suspend fun applyOpen(
        groupId: String,
        senderId: String,
        delta: GroupRatchetEngine.OpenDelta,
        headerSe: Int,
        headerN: Int,
    )

    /**
     * Drops the group-ratchet state for [groupId] on a local leave or delete: receive chains, skipped keys and
     * the outbox go, and the send chain is retired through [retireSendChains] rather than deleted — the same
     * people put together again are the same group id, and the next mint must number past what the others
     * still hold (ADR 2026-10.xgwj). A group left for good keeps that one key-less row.
     */
    suspend fun purgeGroup(groupId: String)

    /**
     * [purgeGroup] for a group request the user declined (#386, `GroupRepository.decline`): the outbox goes and the send
     * chain is retired the same way, but the members' receive chains and skipped keys stay. A contact's seed we adopted
     * while the group was a request is acked, so its author never sends it again; the message that lifts the decline is
     * sealed under that chain, and without it the group would come back unreadable until a key request or a rekey. While
     * no row is held nothing opens a frame under them (the pipeline refuses the group first), and [sweep]'s 48 h bound
     * takes the ones nobody uses, as for any other group.
     */
    suspend fun purgeGroupKeepingReceive(groupId: String)

    /** The outbox row for one member, or null when never distributed. */
    suspend fun keySend(
        groupId: String,
        memberId: String,
    ): GroupKeySendState?

    /** All outbox rows for [groupId]. */
    suspend fun keySends(groupId: String): List<GroupKeySendState>

    /** Records a distribution attempt of [epoch] to [memberId] (upsert; keeps any recorded ack). */
    suspend fun markKeySent(
        groupId: String,
        memberId: String,
        epoch: Int,
        at: Long,
    )

    /** Records the member's adoption ack for [epoch]; a stale ack (older epoch) still records monotonically. */
    suspend fun markKeyAcked(
        groupId: String,
        memberId: String,
        epoch: Int,
        at: Long,
    )

    /** Drops one member's outbox row (their departure — they stop being a distribution target). */
    suspend fun deleteKeySend(
        groupId: String,
        memberId: String,
    )

    /**
     * Retention GC, riding the existing sweep loops: recv chains + skipped keys past 48 h of last
     * use, the group skipped-key global cap, and superseded send chains 48 h past their successor's
     * mint — the sender-side forward-secrecy enforcement point. A retired newest chain is never swept: it
     * holds the number the next mint must pass (ADR 2026-10.xgwj).
     */
    suspend fun sweep(now: Long)
}
