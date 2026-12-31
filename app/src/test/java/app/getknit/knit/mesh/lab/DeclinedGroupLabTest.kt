package app.getknit.knit.mesh.lab

import app.getknit.knit.data.group.toGroupInfo
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.spool.FakeSpool
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A group request the user deleted stays deleted (#386): no frame a member's app sends by itself brings it back, only the
 * user creating the group or a contact writing in it after the decline.
 *
 * Before the fix the delete remembered nothing, and every member re-sends the roster by itself (the root-only seed after
 * each restart, the start and heal replays of custody), so the next one re-created the request. The crypto design pass
 * added two rules the lab holds here: the members' receive chains outlive the decline, since a contact's seed adopted
 * while the group was a request is acked and never sent again; and a contact's post lifts only if it first arrived after
 * the decline on this phone's clock, or a contact whose clock runs ahead undoes the decline on every replay.
 *
 * A decline is what `MessageRequestsViewModel.delete` does: the record first, then `GroupRepository.decline`.
 */
@RunWith(RobolectricTestRunner::class)
class DeclinedGroupLabTest {
    private lateinit var lab: MeshLab

    @get:Rule
    val chaos = LabChaos.rule()

    @Before
    fun setUp() {
        lab = MeshLab()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    /**
     * Alice, a stranger to both, puts Bob and Carol in a group and posts. Carol accepts it, Bob deletes the request, and
     * Carol restarts: her root gossip after the restart (a root needs the Internet plane, hence the relay) reaches Bob
     * carrying the roster, and he holds no row afterwards.
     */
    @Test
    fun aStrangersGroupBobDeclinedStaysGoneWhenAMembersRestartGossipsItsRoot() =
        runBlocking {
            val (alice, bob, carol) = trio(FakeSpool())
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "hello"))
            awaitRead(bob, groupId, "hello")
            awaitRead(carol, groupId, "hello")
            carol.accept(groupId)
            lab.await(1) {
                if (carol.db
                        .groupRootDao()
                        .find(groupId)
                        ?.root != null
                ) {
                    1
                } else {
                    0
                }
            }

            // Her tick of Alice's post went out on the accept before she restarts: what a restart does to a tick still owed
            // is not this scenario's subject (chaos seed 768475266).
            awaitTicked(alice, groupId, "hello", carol)

            bob.declineGroup(groupId)
            val heldBefore = bob.metrics.groups().groupSeedsHeld
            carol.restart()
            lab.linkAll(carol to alice, carol to bob)
            lab.awaitAcquainted(alice, bob, carol)
            // Carol's gossip reached Bob: parked unopened under the decline, or (before the fix) the row it re-created.
            lab.await(1) { if (bob.metrics.groups().groupSeedsHeld > heldBefore || bob.groups.find(groupId) != null) 1 else 0 }

            assertNull("bob's deleted request came back", bob.groups.find(groupId))
            lab.assertConverged(listOf(alice, carol), atLeast = 1, custodyAcross = listOf(alice, bob, carol)) { groupId }
        }

    /**
     * Bob adopted Carol's seed while the group was Alice's request to him (pinned from her seed's roster), and acked it,
     * since Carol is his contact, so Carol never sends that seed again. The posts reach Bob only once he has deleted the
     * request: stamped before the decline, they bring nothing back. Carol's next post, written after it, does: Bob reads it
     * under the chain the decline kept, and the lift's replay of his own custody reads the posts he refused as well.
     */
    @Test
    fun aContactsOnePostAfterTheDeclineIsReadUnderTheSeedAdoptedWhileTheGroupWasARequest() =
        runBlocking {
            val (alice, bob, carol) = trio()
            val (groupId, declinedAt) = adoptedWhileARequestThenDeclined(alice, bob, carol)

            lab.await(1) { if (carol.now() > declinedAt) 1 else 0 }
            assertTrue(carol.sendGroup(groupId, "after"))
            awaitRead(bob, groupId, "after")
            awaitRead(bob, groupId, "hello")
            awaitRead(bob, groupId, "before")
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 3) { groupId }
        }

    /**
     * Bob read Alice's first post before he deleted her request, and refuses her next one: she is a stranger, whatever its
     * stamp. Carol, his contact, then posts, and the lift's replay of his custody opens the refused post at once, with no
     * heal or restart. The post he had read is replayed with it: its key is spent, so it drops as a duplicate, leaves no
     * row, and asks nobody for a key.
     */
    @Test
    fun theLiftReadsAPostRefusedMeanwhileAndDropsTheOneReadBeforeTheDecline() =
        runBlocking {
            val (alice, bob, carol) = trio()
            lab.befriend(bob, carol)
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "read"))
            awaitRead(bob, groupId, "read")
            awaitRead(carol, groupId, "read")

            val declinedAt = bob.declineGroup(groupId)
            lab.await(1) { if (alice.now() > declinedAt && carol.now() > declinedAt) 1 else 0 }
            assertTrue(alice.sendGroup(groupId, "refused"))
            awaitRead(carol, groupId, "refused")
            val refused = alice.idOf(groupId, "refused")
            lab.await(1) { if (refused in bob.custodyIds()) 1 else 0 }
            // Handled, not only custodied: every frame each node was handed has run through its pipeline.
            lab.awaitAcquainted(alice, bob, carol)
            assertNull("a stranger's post brought the deleted request back", bob.groups.find(groupId))

            val duplicatesBefore = bob.drops(DropReason.GROUP_RATCHET_DUPLICATE)
            assertTrue(carol.sendGroup(groupId, "lifts"))
            awaitRead(bob, groupId, "lifts")
            awaitRead(bob, groupId, "refused")
            lab.await(1) { if (bob.drops(DropReason.GROUP_RATCHET_DUPLICATE) > duplicatesBefore) 1 else 0 }
            assertEquals(setOf("refused", "lifts"), bob.decrypted(groupId).mapTo(HashSet()) { it.second })
            assertEquals("bob asked for a key", 0L, bob.metrics.groups().groupKeyRequestsSent)

            val read = alice.idOf(groupId, "read")
            listOf(alice, carol).forEach { it.messages.delete(read) }
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 2) { groupId }
        }

    /**
     * Carol's epoch rotates while the group is declined: a day on, her post mints a new one, and its seed parks on Bob
     * unopened (no row). Her post then lifts the decline, the parked seed is adopted as the row lands, and the post opens
     * with no key request.
     */
    @Test
    fun aContactsPostOnARotatedEpochOpensFromTheSeedParkedWhileDeclined() = runBlocking { rotatedEpochThenOnePost(restartBetween = false) }

    /**
     * As [aContactsPostOnARotatedEpochOpensFromTheSeedParkedWhileDeclined], with Bob restarting between the new seed's
     * arrival and the post: the park dies with the process, and the lift's first-sight replay of his own custody's seed
     * DMs adopts the seed instead.
     */
    @Test
    fun aContactsPostOnARotatedEpochOpensAfterARestartLostTheParkedSeed() = runBlocking { rotatedEpochThenOnePost(restartBetween = true) }

    /**
     * A forger outside the group's founding set floods signed posts naming the declined group's id with its true roster:
     * the roster refuses them as before ([DropReason.GROUP_ROSTER_REFUSED]), Bob holds no row and the decline stands.
     */
    @Test
    fun aNonMembersPostsNamingADeclinedGroupMakeNoRowAndLiftNothing() =
        runBlocking {
            val (alice, bob, carol) = trio()
            val dave = lab.node("dave")
            lab.link(dave, bob)
            lab.awaitAcquainted(dave, bob)
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "hello"))
            awaitRead(bob, groupId, "hello")
            awaitRead(carol, groupId, "hello")
            carol.accept(groupId)
            awaitTicked(alice, groupId, "hello", carol)
            bob.declineGroup(groupId)
            val roster = checkNotNull(alice.groups.find(groupId)).toGroupInfo()

            val sybil = LabSybil(seed = SYBIL_SEED, name = "sybil")
            dave.flood(sybil.profile(lab.clock.now()))
            lab.await(1) { if (bob.pinned(sybil.nodeId) != null) 1 else 0 }
            // Bob is the subject. His relay could bring Alice or Carol a post ahead of the forger's profile, which would park
            // there for a key with nothing left to replay it, so the posts stop at him (chaos seeds 731004, 731050).
            losing(bob to alice, bob to carol) { it.isGroupFrame() && it.senderId() == sybil.nodeId }
            val refusedBefore = bob.drops(DropReason.GROUP_ROSTER_REFUSED)
            dave.transport.sendBurst(bob.transport, (1..FORGED_POSTS).map { sybil.groupPost(roster, lab.clock.now() + it) })
            lab.await(FORGED_POSTS) { (bob.drops(DropReason.GROUP_ROSTER_REFUSED) - refusedBefore).toInt() }

            assertNull("a forger's post brought the deleted request back", bob.groups.find(groupId))
            assertTrue("the decline was lifted", groupId in bob.settings.declinedGroups.first())
            // Dave is the forger's radio, not a phone under test: its own flood never reaches its own store.
            lab.assertConverged(listOf(alice, carol), atLeast = 1, custodyAcross = listOf(alice, bob, carol)) { groupId }
        }

    /**
     * Carol's clock runs three minutes ahead. Her post reaches Bob ahead of her seed, so it opens nothing and leaves the
     * group a request; Bob then deletes it, on his clock before her post's stamp. Neither the heal's custody replay nor a
     * restart's brings it back: the post first arrived before the decline.
     */
    @Test
    fun aFastClockedContactsPostThatArrivedBeforeTheDeclineNeverBringsItBack() =
        runBlocking {
            lab.clock.skew("carol", CAROL_AHEAD_MS)
            val (alice, bob, carol) = trio()
            lab.befriend(bob, carol)
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "hello"))
            awaitRead(bob, groupId, "hello")
            awaitRead(carol, groupId, "hello")

            holdInto(bob, alice, carol)
            val noKeyBefore = bob.drops(DropReason.GROUP_RATCHET_NO_KEY)
            assertTrue(carol.sendGroup(groupId, "early"))
            // Her post overtakes her seed and lands unreadable, so the thread gains no sender and stays a request.
            lab.await(1) {
                releaseInto(bob, alice, carol) { it.isGroupFrame() }
                if (bob.drops(DropReason.GROUP_RATCHET_NO_KEY) > noKeyBefore) 1 else 0
            }

            bob.declineGroup(groupId)
            openInto(bob, alice, carol)
            lab.clock.advance(REPLAY_PAST_MS)
            bob.heal()
            assertNull("the heal's replay brought the deleted request back", bob.groups.find(groupId))

            bob.restart()
            lab.linkAll(bob to alice, bob to carol)
            lab.awaitAcquainted(alice, bob, carol)
            // The start's custody replay runs in a job of its own, which no wait above covers.
            lab.await(1) { if (bob.manager.profileSeedDone) 1 else 0 }
            assertNull("the restart brought the deleted request back", bob.groups.find(groupId))
            lab.assertConverged(listOf(alice, carol), atLeast = 2, custodyAcross = listOf(alice, bob, carol)) { groupId }
        }

    /**
     * Bob deletes Alice's request (pinned from her seed's roster, her post still on its way), then creates the same group
     * himself: it is a group again, the members' posts open, and after a restart his replay reads the post he refused.
     */
    @Test
    fun theUserCreatingTheGroupHimselfBringsItBackAndTheMembersPostsOpen() =
        runBlocking {
            val (alice, bob, carol) = trio()
            val groupId = alice.createGroup(bob, carol)
            holdInto(bob, alice, carol)
            assertTrue(alice.sendGroup(groupId, "hello"))
            awaitRead(carol, groupId, "hello")
            carol.accept(groupId)
            lab.await(1) {
                releaseInto(bob, alice, carol) { !it.isGroupFrame() }
                if (bob.db.groupRatchetDao().newestMintEpoch(groupId, alice.nodeId) != null) 1 else 0
            }
            bob.declineGroup(groupId)
            openInto(bob, alice, carol)
            lab.awaitAcquainted(alice, bob, carol)
            assertNull("a stranger's post brought the deleted request back", bob.groups.find(groupId))

            bob.createGroup(alice, carol)
            assertTrue(alice.sendGroup(groupId, "again"))
            assertTrue(carol.sendGroup(groupId, "me too"))
            awaitRead(bob, groupId, "again")
            awaitRead(bob, groupId, "me too")
            awaitTicked(alice, groupId, "again", bob)
            awaitTicked(carol, groupId, "me too", bob)

            bob.restart()
            lab.linkAll(bob to alice, bob to carol)
            lab.awaitAcquainted(alice, bob, carol)
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 3) { groupId }
        }

    /**
     * The shared opening: Bob and Carol are contacts, Alice a stranger to both. Alice makes the group and posts, Carol
     * posts, and only the seeds reach Bob: Alice's pins the group as a request, he adopts both and acks Carol's (his ack to
     * Alice is held). He then deletes the request, and the posts, stamped before it, reach him and bring nothing back.
     * Bob reads nothing before the decline on purpose: a post he read then has its key spent and can never be read again.
     * Returns the group and the decline's time.
     */
    private suspend fun adoptedWhileARequestThenDeclined(
        alice: LabNode,
        bob: LabNode,
        carol: LabNode,
    ): Pair<String, Long> {
        lab.befriend(bob, carol)
        val groupId = alice.createGroup(bob, carol)
        holdInto(bob, alice, carol)
        assertTrue(alice.sendGroup(groupId, "hello"))
        awaitRead(carol, groupId, "hello")
        assertTrue(carol.sendGroup(groupId, "before"))
        lab.await(1) {
            releaseInto(bob, alice, carol) { !it.isGroupFrame() }
            val dao = bob.db.groupRatchetDao()
            val adopted = dao.newestMintEpoch(groupId, alice.nodeId) != null && dao.newestMintEpoch(groupId, carol.nodeId) != null
            if (adopted && carol.seedAckedBy(groupId, bob) > 0) 1 else 0
        }

        val declinedAt = bob.declineGroup(groupId)
        val posts = listOf(alice.idOf(groupId, "hello"), carol.idOf(groupId, "before"))
        openInto(bob, alice, carol)
        lab.await(1) { if (bob.custodyIds().containsAll(posts)) 1 else 0 }
        // Handled, not only custodied: every frame each node was handed has run through its pipeline.
        lab.awaitAcquainted(alice, bob, carol)
        assertNull("a post stamped before the decline brought the group back", bob.groups.find(groupId))
        return groupId to declinedAt
    }

    private suspend fun rotatedEpochThenOnePost(restartBetween: Boolean) {
        val (alice, bob, carol) = trio()
        val (groupId, _) = adoptedWhileARequestThenDeclined(alice, bob, carol)
        val carolEpoch = checkNotNull(bob.db.groupRatchetDao().newestMintEpoch(groupId, carol.nodeId))
        // A relay still in its jitter would outlive the jump, and past it every node takes the copy for a new frame and
        // passes it on, so Bob could read a pre-decline post (chaos seed 731026). No phone lives a day in 150 ms: lose
        // every frame from before the jump.
        val old = setOf(alice.idOf(groupId, "hello"), carol.idOf(groupId, "before"))
        val pairs = listOf(alice, bob, carol).let { all -> all.flatMap { a -> all.filter { it !== a }.map { b -> a to b } } }
        val jumpedAt = lab.clock.now() + EPOCH_PAST_MS
        losing(*pairs.toTypedArray()) { it.sentAt() < jumpedAt }
        listOf(alice, bob, carol).forEach { it.transport.awaitInboundDrained() }
        // Past the epoch's day: Carol's next post mints a new one. The pre-decline posts' custody lapses with it.
        lab.clock.advance(EPOCH_PAST_MS)
        listOf(alice, bob, carol).forEach { it.sweepExpired() }
        // A seed that reached Bob after the decline (Alice's, unacked, goes again) parked, and its hour ended in the jump
        // (chaos seed 731086). A restart takes the count with the process.
        val lapsed = if (restartBetween) 0L else bob.parkedSeeds()

        val heldBefore = bob.metrics.groups().groupSeedsHeld
        val carolsDmsBefore = bob.custodiedDmsFrom(carol)
        holdInto(bob, alice, carol)
        assertTrue(carol.sendGroup(groupId, "after"))
        // The new seed reaches Bob ahead of the post, and parks: the group is still declined.
        lab.await(1) {
            releaseInto(bob, alice, carol) { !it.isGroupFrame() }
            val seedIn = (bob.custodiedDmsFrom(carol) - carolsDmsBefore).isNotEmpty()
            if (seedIn && bob.metrics.groups().groupSeedsHeld > heldBefore) 1 else 0
        }
        assertNull(bob.groups.find(groupId))
        if (restartBetween) {
            // The links, the held post and the park go with the process; custody brings the post back on the link-up.
            bob.restart()
            lab.linkAll(bob to alice, bob to carol)
        } else {
            openInto(bob, alice, carol)
        }
        awaitRead(bob, groupId, "after")
        assertTrue(
            "carol's post was not on a new epoch",
            checkNotNull(bob.db.groupRatchetDao().newestMintEpoch(groupId, carol.nodeId)) > carolEpoch,
        )
        assertEquals("bob asked for a key", 0L, bob.metrics.groups().groupKeyRequestsSent)
        assertTrue("the decline was not lifted", groupId !in bob.settings.declinedGroups.first())
        awaitTicked(carol, groupId, "after", bob)
        // The posts from before the decline left every custody with their day, so Bob never reads them. They leave the others'
        // threads, and the oracle compares what a member back after a day can hold.
        assertEquals("bob read a post whose day had passed", listOf("after"), bob.decrypted(groupId).map { it.second })
        listOf(alice, carol).forEach { node -> old.forEach { node.messages.delete(it) } }
        lab.assertConverged(listOf(alice, bob, carol), atLeast = 1, lapsedSeeds = { if (it === bob) lapsed else 0L }) { groupId }
    }

    /** The ids of the DMs [sender] addressed to this node that its custody holds. */
    private suspend fun LabNode.custodiedDmsFrom(sender: LabNode): Set<String> =
        custodiedTo(this).mapNotNullTo(HashSet()) { w -> WireCodec.decodeEnvelope(w.signed)?.takeIf { it.senderId == sender.nodeId }?.id }

    /** The epoch [member] has acknowledged of this node's seed for [groupId], as its outbox records it (0: none). */
    private suspend fun LabNode.seedAckedBy(
        groupId: String,
        member: LabNode,
    ): Int =
        db
            .groupRatchetDao()
            .keySend(groupId, member.nodeId)
            ?.ackedEpoch ?: 0

    /** Three strangers, every pair linked and acquainted; on [spool] too when one is given. */
    private suspend fun trio(spool: FakeSpool? = null): Triple<LabNode, LabNode, LabNode> {
        val alice = lab.node("alice", spool = spool)
        val bob = lab.node("bob", spool = spool)
        val carol = lab.node("carol", spool = spool)
        lab.linkAll(alice to bob, alice to carol, bob to carol)
        lab.awaitAcquainted(alice, bob, carol)
        return Triple(alice, bob, carol)
    }

    /** The decline as Message Requests' Delete makes it: the record first, then the group goes. Returns its time. */
    private suspend fun LabNode.declineGroup(groupId: String): Long {
        val at = now()
        settings.declined.decline(groupId, at)
        groups.decline(groupId)
        return at
    }

    private suspend fun awaitRead(
        node: LabNode,
        groupId: String,
        body: String,
    ) = lab.await(1) { if (node.decrypted(groupId).any { it.second == body }) 1 else 0 }

    /** Waits until [author] holds [acker]'s delivery tick of its own post [body] in [groupId]. */
    private suspend fun awaitTicked(
        author: LabNode,
        groupId: String,
        body: String,
        acker: LabNode,
    ) = lab.await(1) { if (author.missingAcks(groupId, listOf(acker))[body] == null) 1 else 0 }

    private fun WireEnvelope.isGroupFrame(): Boolean = WireCodec.decodeEnvelope(signed)?.group != null

    private fun WireEnvelope.sentAt(): Long = WireCodec.decodeEnvelope(signed)?.sentAt ?: 0L

    private fun WireEnvelope.senderId(): String? = WireCodec.decodeEnvelope(signed)?.senderId

    /** The id of this node's own post [body] in [groupId]. */
    private suspend fun LabNode.idOf(
        groupId: String,
        body: String,
    ): String = decrypted(groupId).single { it.second == body }.first

    /** From now on each (from, to) of [pipes] loses the frames [drop] picks, until the pair is linked again. */
    private fun losing(
        vararg pipes: Pair<LabNode, LabNode>,
        drop: (WireEnvelope) -> Boolean,
    ) = pipes.forEach { (from, to) -> from.transport.lossy(to.transport, drop) }

    private fun holdInto(
        to: LabNode,
        vararg from: LabNode,
    ) = from.forEach { it.transport.hold(to.transport) }

    private suspend fun releaseInto(
        to: LabNode,
        vararg from: LabNode,
        pick: (WireEnvelope) -> Boolean,
    ) = from.forEach { it.transport.releaseWhere(to.transport, pick) }

    private suspend fun openInto(
        to: LabNode,
        vararg from: LabNode,
    ) = from.forEach { it.transport.release(to.transport) }

    private companion object {
        /** Carol's clock ahead of the lab's: inside the five-minute skew `clampFuture` and custody allow. */
        const val CAROL_AHEAD_MS = 3 * 60_000L

        /** Past the heal's group-replay floor (`HealFloors.GROUP_REPLAY_MS`, an hour). */
        const val REPLAY_PAST_MS = 61 * 60_000L

        /** Past a group epoch's day (`GroupRatchetEngine.MAX_EPOCH_AGE_MS`), well inside the 48 h ratchet sweep. */
        const val EPOCH_PAST_MS = 25 * 60 * 60_000L

        const val SYBIL_SEED = 3_861

        /** The forger's posts: enough that one slipping past the roster would show. */
        const val FORGED_POSTS = 5
    }
}
