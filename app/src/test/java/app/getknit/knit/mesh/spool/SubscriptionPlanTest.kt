package app.getknit.knit.mesh.spool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [SubscriptionPlan]: tiers in cap order, units member by member, the tier rankings and their ties, roster shares, records. */
class SubscriptionPlanTest {
    private val bob = "bbbbbbbbbbbbbbbbbbbbbbbbbe"
    private val carol = "ccccccccccccccccccccccccce"
    private val dave = "ddddddddddddddddddddddddde"

    private fun id(label: String) = sha256(label.toByteArray())

    private fun keys() =
        app.getknit.knit.mesh.crypto.scope.ScopeCrypto
            .SealKeys(ByteArray(32), ByteArray(32))

    private fun set(
        label: String,
        peer: String,
        unit: Int?,
        activityAt: Long?,
    ) = Scope(
        id(label),
        keys(),
        ScopeRegistry.DEFAULT_BOUNDS,
        peerId = peer,
        set = true,
        sessionTag = label.hashCode().toLong(),
        rank = RelayRank(peer, unit, activityAt),
    )

    private fun classical(
        label: String,
        peer: String,
        activityAt: Long? = null,
        retiring: Boolean = false,
        resetInit: ByteArray? = null,
    ) = Scope(
        id(label),
        keys(),
        ScopeRegistry.DEFAULT_BOUNDS,
        retiring = retiring,
        peerId = peer,
        resetInit = resetInit,
        rank = RelayRank(peer, null, activityAt),
    )

    private fun pair(
        label: String,
        peer: String,
    ) = Scope(id(label), keys(), ScopeRegistry.DEFAULT_BOUNDS, peerId = peer, pair = true)

    private fun group(
        label: String,
        retiring: Boolean = false,
    ) = Scope(id(label), keys(), ScopeRegistry.DEFAULT_BOUNDS, retiring = retiring, groupId = "g-$label")

    private fun commons(label: String) =
        Scope(id(label), keys(), ScopeRegistry.COMMONS_DEFAULT_BOUNDS, commonsId = "c-$label", spoolUrl = "ws://x")

    private fun List<Scope>.labels(all: Map<String, Scope>) = map { s -> all.entries.single { it.value.idHex == s.idHex }.key }

    @Test
    fun `tiers go commons, units, groups, roster, pairs, then the rest`() {
        val all =
            linkedMapOf(
                "rest" to set("rest", bob, null, 50),
                "pairWithDm" to pair("pairWithDm", bob),
                "group" to group("group"),
                "bobAnchor" to set("bobAnchor", bob, 0, 50),
                "commons" to commons("commons"),
                "rosterAnchor" to set("rosterAnchor", dave, 0, 10),
            )
        val roster = mapOf(dave to RosterPeer(10, setOf("me"), byteArrayOf(1)))
        val order = SubscriptionPlan.order(all.values.toList(), PlanPeers(roster = roster)).labels(all)
        assertEquals(listOf("commons", "bobAnchor", "group", "rosterAnchor", "pairWithDm", "rest"), order)
    }

    @Test
    fun `units go member by member, anchors by activity newest first, ties by node id`() {
        val all =
            linkedMapOf(
                "bob1" to set("bob1", bob, 1, 100),
                "bob0" to set("bob0", bob, 0, 100),
                "carol0" to set("carol0", carol, 0, 900),
                "carol1" to set("carol1", carol, 1, 900),
                "dave0" to set("dave0", dave, 0, 100),
            )
        val order = SubscriptionPlan.order(all.values.toList()).labels(all)
        assertEquals(listOf("carol0", "bob0", "dave0", "carol1", "bob1"), order)
    }

    @Test
    fun `a classical unit puts the replaced scope ahead of the live one while our reset waits`() {
        val all =
            linkedMapOf(
                "live" to classical("live", bob, 5, resetInit = ByteArray(32) { 1 }),
                "replaced" to classical("replaced", bob, 5, retiring = true, resetInit = ByteArray(32) { 1 }),
                "carol" to classical("carol", carol, 9),
            )
        val order = SubscriptionPlan.order(all.values.toList()).labels(all)
        assertEquals(listOf("carol", "replaced", "live"), order)
    }

    @Test
    fun `a peer with only a pair scope has it as its unit`() {
        val all = linkedMapOf("pairOnly" to pair("pairOnly", bob), "group" to group("group"))
        assertEquals(listOf("pairOnly", "group"), SubscriptionPlan.order(all.values.toList()).labels(all))
    }

    @Test
    fun `equal activity in the roster tier falls to the keyed tie, not the node id`() {
        val all = linkedMapOf("bob" to set("bob", bob, 0, null), "carol" to set("carol", carol, 0, null))
        val roster =
            mapOf(
                bob to RosterPeer(7, setOf("me"), byteArrayOf(9)),
                carol to RosterPeer(7, setOf("me"), byteArrayOf(1)),
            )
        assertEquals(listOf("carol", "bob"), SubscriptionPlan.order(all.values.toList(), PlanPeers(roster = roster)).labels(all))
    }

    @Test
    fun `the roster tier takes one peer per share each round until its room is full`() {
        // One voucher with 40 peers and another with one.
        val many = (0 until 40).map { "p%02d".format(it) + "x".repeat(23) }
        val lone = "lonely" + "x".repeat(20)
        val scopes = (many + lone).map { set(it, it, 0, null) }
        val roster =
            many.mapIndexed { i, p -> p to RosterPeer(1_000L - i, setOf("voucherA"), byteArrayOf(i.toByte())) }.toMap() +
                (lone to RosterPeer(null, setOf("voucherB"), byteArrayOf(0)))
        val kept = SubscriptionPlan.order(scopes, PlanPeers(accepted = emptySet(), roster = roster)).mapNotNull { it.peerId }.toSet()
        // Rounds: each names one peer per share; the lone voucher's peer is taken in the first, A's fill the rest of 32.
        assertEquals(32, kept.size)
        assertTrue(lone in kept)
        assertEquals(many.take(31).toSet(), kept - lone)
    }

    @Test
    fun `a roster peer with no voucher is left out`() {
        val all = linkedMapOf("bob" to set("bob", bob, 0, null))
        assertEquals(
            emptyList<String>(),
            SubscriptionPlan.order(
                all.values.toList(),
                PlanPeers(
                    accepted = emptySet(),
                    roster =
                        mapOf(bob to RosterPeer(1, emptySet(), byteArrayOf(0))),
                ),
            ),
        )
    }

    @Test
    fun `records carry at most maxScopes entries, in order`() {
        val scopes = (0 until 10).map { set("s$it", bob + it, 0, 100L - it) }
        val records = SubscriptionPlan.records(SubscriptionPlan.order(scopes), maxScopes = 4)
        assertEquals(listOf(4, 4, 2), records.map { it.size })
        assertEquals(SubscriptionPlan.order(scopes), records.flatten())
    }

    @Test
    fun `the roster tie is keyed`() {
        val a = SubscriptionPlan.rosterTie(ByteArray(32) { 1 }, bob)
        val b = SubscriptionPlan.rosterTie(ByteArray(32) { 2 }, bob)
        assertTrue(!a.contentEquals(b))
    }

    @Test
    fun `uneven shares take turns, and a peer two shares name is one turn for both`() {
        val p = (1..7).map { "p$it" + "x".repeat(24) }
        val scopes = p.map { set(it, it, 0, null) }
        val rank = { i: Int -> 100L - i }
        val roster =
            mapOf(
                p[0] to RosterPeer(rank(1), setOf("A", "C"), byteArrayOf(0)),
                p[1] to RosterPeer(rank(2), setOf("A"), byteArrayOf(0)),
                p[2] to RosterPeer(rank(3), setOf("A"), byteArrayOf(0)),
                p[3] to RosterPeer(rank(4), setOf("A"), byteArrayOf(0)),
                p[4] to RosterPeer(rank(5), setOf("A"), byteArrayOf(0)),
                p[5] to RosterPeer(rank(6), setOf("B"), byteArrayOf(0)),
                p[6] to RosterPeer(rank(7), setOf("C"), byteArrayOf(0)),
            )
        val kept =
            SubscriptionPlan
                .order(
                    scopes,
                    PlanPeers(accepted = emptySet(), roster = roster),
                    rosterRoom = 3,
                ).mapNotNull { it.peerId }
        // Round one: A and C both name p1, which is one turn for both; B names p6. Round two: A names p2 and C names p7, and
        // the one place left goes by rank, to p2. Had C kept its own turn in round one, p7 would have been taken.
        assertEquals(listOf(p[0], p[1], p[5]), kept)
    }

    @Test
    fun `a peer that is neither accepted nor on a roster gets no subscription`() {
        val all = linkedMapOf("bob" to set("bob", bob, 0, 5), "carol" to set("carol", carol, 0, 5), "pairOnly" to pair("pairOnly", dave))
        val order = SubscriptionPlan.order(all.values.toList(), PlanPeers(accepted = setOf(bob))).labels(all)
        assertEquals("an intro's pair scope stays; carol is out", listOf("bob", "pairOnly"), order)
    }

    @Test
    fun `a restore's carried anchor leads its peer's unit`() {
        val init = ByteArray(32) { 3 }
        val anchor =
            Scope(id("anchor"), keys(), ScopeRegistry.DEFAULT_BOUNDS, retiring = true, peerId = bob, resetInit = init, restoreAnchor = true)
        val all =
            linkedMapOf(
                "zzLive" to classical("zzLive", bob, resetInit = init),
                "aaDrained" to classical("aaDrained", bob, retiring = true, resetInit = init),
                "anchor" to anchor,
            )
        val order = SubscriptionPlan.order(all.values.toList()).labels(all)
        assertEquals(listOf("anchor", "zzLive"), order.take(2))
    }

    /**
     * Revision 152: a set peer whose unit is the declared session, while a restore's carried anchor waits, keeps the anchor at
     * the head of its unit, ahead of every other peer's second member and of the rest.
     */
    @Test
    fun `a restore's carried anchor leads a set peer's unit too`() {
        val init = ByteArray(32) { 3 }
        val anchor =
            Scope(id("anchor"), keys(), ScopeRegistry.DEFAULT_BOUNDS, retiring = true, peerId = bob, resetInit = init, restoreAnchor = true)
        val all =
            linkedMapOf(
                "declared" to set("declared", bob, 0, 9),
                "anchor" to anchor,
                "carolFirst" to set("carolFirst", carol, 0, 5),
                "carolSecond" to set("carolSecond", carol, 1, 5),
            )
        // Bob ranks by his declared session's activity, the newer, though his unit's head is the anchor.
        val order = SubscriptionPlan.order(all.values.toList()).labels(all)
        assertEquals(listOf("anchor", "carolFirst", "declared", "carolSecond"), order)
    }

    /**
     * The session-set contract §11, revision 156: before any declaration a restored set peer holds no session, so its
     * anchor-only scope (no init) is its whole unit, and a relay cap keeps it with the other peers' unit heads.
     */
    @Test
    fun `an anchor-only scope is its peer's unit, kept under a cap`() {
        val anchor =
            Scope(
                id("anchor"),
                keys(),
                ScopeRegistry.DEFAULT_BOUNDS,
                retiring = true,
                peerId = bob,
                restoreAnchor = true,
                anchorFrameIds = emptySet(),
            )
        val all =
            linkedMapOf(
                "carolFirst" to set("carolFirst", carol, 0, 5),
                "carolSecond" to set("carolSecond", carol, 1, 5),
                "anchor" to anchor,
            )
        val order = SubscriptionPlan.order(all.values.toList())
        assertEquals(listOf("carolFirst", "anchor", "carolSecond"), order.labels(all))
        val kept = SubscriptionPlan.records(order, maxScopes = 2).first()
        assertTrue("the cap keeps the anchor", kept.any { it.restoreAnchor })
    }
}
