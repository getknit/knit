package app.getknit.knit.mesh.spool

/**
 * A roster-only peer's place in the roster tier (the session-set contract §11, revisions 117 #2, 119 #3, 121, 132 and 134):
 * a peer this phone keeps scopes with only because it is on the roster of an accepted group. [activityAt] is the newest
 * activity of those groups' threads on this phone's clock ([ThreadActivity]); [vouchers] are the nodes whose standing
 * made any of those groups count: an accepted contact whose post did, while it is on that group's current roster and
 * outside `blockedNodeIds`, or this phone's own node for a group it accepted or wrote in. [tie] breaks equal activity:
 * a keyed hash of the
 * peer's node id ([SubscriptionPlan.rosterTie]).
 */
class RosterPeer(
    val activityAt: Long?,
    val vouchers: Set<String>,
    val tie: ByteArray,
)

/**
 * Who the plan admits beside the scope table: [accepted] are the peers accepted on their own DM thread and outside
 * `blockedNodeIds`,
 * the units tier's; [roster] the roster tier's ([RosterPeer]). Null [accepted] admits every DM peer to the units tier, the
 * shape of a table built with no standing to read.
 */
class PlanPeers(
    val accepted: Set<String>? = null,
    val roster: Map<String, RosterPeer> = emptyMap(),
)

/**
 * The order this phone asks a spool to subscribe its scopes in, and the records that carry them (the session-set contract
 * §11, revisions 104, 108, 110, 111, 115, 117, 119, 121, 132 and 134). Pure: it reads the scope table it is handed and the
 * standing beside it, and keeps nothing.
 *
 * A spool keeps no per-connection count of subscriptions (revision 110): `maxScopes` bounds the entries of one `sub`
 * record, and a later record may add scopes at any time. So the order matters in two ways only: the spool's record
 * bucket refuses a record's tail `rate` from its first dry entry onward, and `quota` refuses a new scope. The order is
 * therefore the ranking, the least needed last, tier by tier:
 *
 * 1. **commons** scopes;
 * 2. **units**: every peer accepted on its own DM thread ([PlanPeers.accepted]) gets its relay unit, kept member by
 *    member, anchor first: every anchor (by activity on our clock, newest first, then node id), then every second member.
 *    A set peer's unit is [RelayRank]'s. A classical peer's is its live scope, with its replaced scope ahead of it while our
 *    own reset waits (P9b), or a restore's carried anchor ahead of its reset's scope; a restore's anchor-only scope (revision
 *    156, no declaration yet) is its peer's unit alone, ranked by the peer's activity. A peer with only a pair scope (an
 *    intro pending) has that as its unit;
 * 3. **groups**;
 * 4. **roster** peers, their units as in 2, at most [ROSTER_PEERS]. Room goes in rounds (revision 134): each round, every
 *    voucher's share that still has an untaken peer names its top-ranked one, and the peers named are taken in the tier's
 *    rank until the room is full; a share with none left drops out. The tier ranks by the peers' groups' activity, ties by
 *    [RosterPeer.tie];
 * 5. **pair** scopes of a peer that has a DM scope too;
 * 6. **the rest** of the DM scopes.
 *
 * A peer with a DM scope that is neither accepted nor kept in the roster tier is left out of the plan, every scope of it.
 * Scope id breaks every tie that remains (revision 115).
 */
object SubscriptionPlan {
    /** The roster tier's room, in peers (iOS's figure, revision 132). */
    const val ROSTER_PEERS = 32

    /** [wanted] in cap order, for [peers]' standing. [rosterRoom] is the roster tier's room, at most [ROSTER_PEERS]. */
    fun order(
        wanted: List<Scope>,
        peers: PlanPeers = PlanPeers(),
        rosterRoom: Int = ROSTER_PEERS,
    ): List<Scope> {
        val commons = wanted.filter { it.commonsId != null }
        val groups = wanted.filter { it.groupId != null && it.commonsId == null }
        val dm = wanted.filter { it.peerId != null && it.commonsId == null }
        val withDmScope = dm.filter { !it.pair }.mapNotNullTo(HashSet()) { it.peerId }
        val roster = peers.roster.filterKeys { it in withDmScope && (peers.accepted == null || it !in peers.accepted) }
        val kept = keptRoster(roster, rosterRoom.coerceIn(0, ROSTER_PEERS))
        // Who stands in the units tier: an accepted peer, or a peer with only a pair scope (an intro pending).
        val admitted = { peer: String -> peer !in withDmScope || peers.accepted == null || peer in peers.accepted }
        val members = HashMap<String, List<Scope>>()
        for ((peer, scopes) in dm.groupBy { checkNotNull(it.peerId) }) {
            if (peer in kept || (peer !in roster && admitted(peer))) members[peer] = unitOf(scopes, peer in withDmScope)
        }
        val inUnits = members.values.flatten().mapTo(HashSet()) { it.idHex }
        val units = layered(members.filterKeys { it !in kept }, activityOrder(members))
        val rosterTier = layered(members.filterKeys { it in kept }, rosterOrder(roster))
        val rest = dm.filter { it.idHex !in inUnits && it.peerId in members }
        val (pairs, others) = rest.partition { it.pair }
        return commons.sortedBy { it.idHex } +
            units +
            groups.sortedWith(compareBy<Scope> { it.retiring }.thenBy { it.idHex }) +
            rosterTier +
            pairs.sortedBy { it.idHex } +
            others.sortedWith(compareByDescending<Scope> { it.rank?.activityAt ?: Long.MIN_VALUE }.thenBy { it.peerId }.thenBy { it.idHex })
    }

    /** [ordered] cut into `sub` records of at most [maxScopes] entries, in order. */
    fun records(
        ordered: List<Scope>,
        maxScopes: Int,
    ): List<List<Scope>> = ordered.chunked(maxScopes.coerceAtLeast(1))

    /**
     * A peer's unit members, in order: a set peer's by [RelayRank.unit], behind a restore's carried anchor; a classical
     * peer's replaced scope (or a restore's carried anchor) while our own reset waits, then its live scope; a peer with no DM
     * scope, its pair scope.
     */
    private fun unitOf(
        scopes: List<Scope>,
        hasDmScope: Boolean,
    ): List<Scope> {
        if (!hasDmScope) return scopes.filter { it.pair }.sortedBy { it.idHex }.take(1)
        val set = scopes.filter { it.set && it.rank?.unit != null }
        // A restore's carried anchor heads a set peer's unit too (revision 152): while a declaration stands, the declared
        // session is the unit's own member, and the anchor is the only scope a peer still on the old root reads.
        val anchor = scopes.filter { !it.pair && it.restoreAnchor && !it.set }.sortedBy { it.idHex }.take(1)
        if (set.isNotEmpty()) return anchor + set.sortedWith(compareBy<Scope> { it.rank?.unit }.thenBy { it.idHex })
        val live = scopes.filter { !it.pair && !it.retiring }.sortedBy { it.idHex }
        // A restore's anchor-only scope (revision 156) has no init yet and leads as an anchor with one does.
        val replaced =
            scopes
                .filter { !it.pair && it.retiring && (it.resetInit != null || it.restoreAnchor) }
                .sortedWith(compareByDescending<Scope> { it.restoreAnchor }.thenBy { it.idHex })
        if (replaced.isNotEmpty() && live.isNotEmpty()) return replaced.take(1) + live.take(1)
        // A restored set peer before its declaration holds no session, so no live scope: the anchor-only scope is the unit.
        if (live.isEmpty()) return replaced.filter { it.restoreAnchor && it.resetInit == null }.take(1)
        return live.take(1)
    }

    /** The units tier's ranking: newest activity first (its first ranked member's: a carried anchor has none), then node id. */
    private fun activityOrder(members: Map<String, List<Scope>>): Comparator<String> =
        compareByDescending<String> { members[it]?.firstNotNullOfOrNull { scope -> scope.rank?.activityAt } ?: Long.MIN_VALUE }
            .thenBy { it }

    /** Units laid out member by member: every unit's first member by [order], then every second, then every third. */
    private fun layered(
        units: Map<String, List<Scope>>,
        order: Comparator<String>,
    ): List<Scope> {
        val peers = units.keys.sortedWith(order)
        val depth = units.values.maxOfOrNull { it.size } ?: 0
        return (0 until depth).flatMap { level -> peers.mapNotNull { units.getValue(it).getOrNull(level) } }
    }

    /** The roster tier's ranking: newest group activity first, then the keyed tie, then node id. */
    private fun rosterOrder(roster: Map<String, RosterPeer>): Comparator<String> =
        compareByDescending<String> { roster[it]?.activityAt ?: Long.MIN_VALUE }
            .thenComparator { a, b -> compareBytes(roster[a]?.tie, roster[b]?.tie) }
            .thenBy { it }

    /**
     * The roster peers kept, in [room] (revision 134): rounds in which every voucher's share that still has an untaken peer
     * names its top-ranked one, and the distinct peers named are taken in the tier's rank until the room is full. A share
     * whose peer another share took that round has had its turn; one with nothing left drops out. A peer with no voucher
     * is never named.
     */
    private fun keptRoster(
        roster: Map<String, RosterPeer>,
        room: Int,
    ): Set<String> {
        val order = rosterOrder(roster)
        val shares =
            roster.values
                .flatMap { it.vouchers }
                .toSortedSet()
                .map { voucher -> roster.filterValues { voucher in it.vouchers }.keys.sortedWith(order) }
        val kept = LinkedHashSet<String>()
        while (kept.size < room) {
            val named = shares.mapNotNull { share -> share.firstOrNull { it !in kept } }.toSortedSet(order)
            if (named.isEmpty()) break
            named.take(room - kept.size).forEach { kept += it }
        }
        return kept
    }

    private fun compareBytes(
        a: ByteArray?,
        b: ByteArray?,
    ): Int {
        if (a == null || b == null) return compareValues(a == null, b == null)
        for (i in 0 until minOf(a.size, b.size)) {
            val c = (a[i].toInt() and BYTE_MASK).compareTo(b[i].toInt() and BYTE_MASK)
            if (c != 0) return c
        }
        return a.size.compareTo(b.size)
    }

    private const val BYTE_MASK = 0xFF

    /** The roster tier's tie for [nodeId]: HMAC-SHA256 under this phone's own roster key. */
    fun rosterTie(
        key: ByteArray,
        nodeId: String,
    ): ByteArray =
        javax.crypto.Mac
            .getInstance("HmacSHA256")
            .apply { init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256")) }
            .doFinal(nodeId.toByteArray())
}
