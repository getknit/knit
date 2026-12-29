package app.getknit.knit.mesh.lab

import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.sha256Hex
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

/**
 * What a block hides stays hidden (ADR 2026-09.bts9's 2026-12-18 amendment, the session-set contract §4, revision 180),
 * with [LabNode.block] and [LabNode.unblock].
 *
 * Board-less in a boards sweep, as `TimeLabTest`'s [LabNode.block] case is. Each case ends on a thread every store
 * holds whole, so the custody oracle still checks that every store converged.
 */
@RunWith(RobolectricTestRunner::class)
class BlockHidesLabTest {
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

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenOne() = runBlocking { hiddenThenBothWays(postQuantum = false) }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenTwo() = runBlocking { hiddenThenBothWays(postQuantum = true) }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenThree() =
        runBlocking {
            val (alice, bob) = pair()
            bob.block(alice)
            lab.clock.advance(PAST_RESET_FLOOR_MS)
            assertNull("alice's reset went out", alice.resetSession(bob))
            assertTrue(alice.sendDm(bob, HIDDEN))
            val dm = alice.ownMessageId(alice.dmWith(bob), HIDDEN)
            reached(bob, alice)

            bob.unblock(alice)
            lab.clock.advance(PAST_INCIDENTAL_FLOOR_MS)
            assertTrue(alice.sendDm(bob, AFTER))
            lab.await(1) { bob.decrypted(bob.dmWith(alice)).count { it.second == AFTER } }
            reached(bob, alice)

            assertHidden(bob, alice, dm)
            roomConverges(alice, bob)
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenFour() = runBlocking { groupPostAfter(after = { bob -> bob.restart() }) }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenFive() =
        runBlocking {
            groupPostAfter(
                after = { bob ->
                    lab.clock.advance(PAST_HOURLY_PASS_MS)
                    bob.heal()
                },
            )
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenSix() =
        runBlocking {
            val (alice, bob) = pair()
            bob.block(alice)
            assertTrue(alice.sendDm(bob, HIDDEN))
            val dm = alice.ownMessageId(alice.dmWith(bob), HIDDEN)
            reached(bob, alice)

            bob.unblock(alice)
            val groupId = alice.createGroup(bob)
            assertTrue(alice.sendGroup(groupId, AFTER))
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { groupId }

            assertHidden(bob, alice, dm)
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenSeven() =
        runBlocking {
            val (alice, bob) = pair()
            lab.unlink(alice, bob)
            bob.block(alice)
            assertTrue(alice.sendDm(bob, AFTER))
            bob.unblock(alice)
            lab.link(alice, bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 3) { it.dmWith(if (it === alice) bob else alice) }
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenEight() =
        runBlocking {
            val (alice, bob) = pair()
            lab.unlink(alice, bob)
            assertTrue(alice.sendDm(bob, BEFORE_BLOCK))
            bob.restoreFromBackup()
            lab.link(alice, bob) { bob.transport.hold(alice.transport) }
            val dm = alice.ownMessageId(alice.dmWith(bob), BEFORE_BLOCK)
            lab.await(1) { if (dm in bob.custodyIds()) 1 else 0 }
            bob.transport.awaitInboundDrained()
            assertNull("unread so far", bob.row(dm))

            lab.clock.advance(MINUTE_MS)
            bob.block(alice)
            lab.clock.advance(MINUTE_MS)
            bob.unblock(alice)
            lab.clock.advance(PAST_SEEN_WINDOW_MS)
            bob.transport.release(alice.transport)

            lab.await(1) { bob.decrypted(bob.dmWith(alice)).count { it.second == BEFORE_BLOCK } }
            lab.assertConverged(listOf(alice, bob), atLeast = 3) { it.dmWith(if (it === alice) bob else alice) }
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenNine() =
        runBlocking {
            val alice = lab.node("alice", board = false).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", board = false).apply { setDisplayName("Bob") }
            val carol = lab.node("carol", board = false).apply { setDisplayName("Carol") }
            lab.linkAll(alice to bob, bob to carol, alice to carol)
            lab.awaitAcquainted(alice, bob, carol)
            val groupId = carol.createGroup(alice, bob)
            assertTrue(carol.sendGroup(groupId, BEFORE))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }
            alice.leaveGroup(groupId)
            lab.await(1) { if (bob.groupShape(groupId)?.departed == setOf(alice.nodeId)) 1 else 0 }

            bob.block(alice)
            lab.clock.advance(MINUTE_MS)
            alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, HIDDEN))
            lab.awaitCustodyParity(alice, bob, carol)
            bob.transport.awaitInboundDrained()
            bob.unblock(alice)
            lab.clock.advance(PAST_HOURLY_PASS_MS)
            bob.heal()
            lab.await(1) { if (bob.groupShape(groupId)?.departed?.isEmpty() == true) 1 else 0 }

            assertTrue(bob.sendGroup(groupId, AFTER))
            lab.await(1) { alice.decrypted(groupId).count { it.second == AFTER } }
            lab.await(1) { carol.decrypted(groupId).count { it.second == AFTER } }
            assertFalse("bob shows no line for it", MessageEntity.KIND_MEMBER_REJOINED in bob.notices(groupId))
            assertFalse("nor the post", bob.decrypted(groupId).any { it.second == HIDDEN })
            // Alice's thread restarted when she left, so the group's history differs by design: the room carries the oracle.
            assertTrue(carol.sendRoom(AFTER))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { Conversations.NEARBY }
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenTen() =
        runBlocking {
            val alice = lab.node("alice", board = false).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", board = false).apply { setDisplayName("Bob") }
            val carol = lab.node("carol", board = false).apply { setDisplayName("Carol") }
            val carolsProfile: (WireEnvelope) -> Boolean = { isProfileOf(it, carol) }
            // Lossy from the link's first frame: a profile pushed at link-up must not reach Bob either.
            lab.link(alice, carol)
            lab.link(alice, bob) { alice.transport.lossy(bob.transport, carolsProfile) }
            lab.link(bob, carol) { carol.transport.lossy(bob.transport, carolsProfile) }
            // Bob's custody can't match theirs while Carol's profile is kept from him, so the pins are awaited instead.
            lab.await(1) {
                val pinned = listOf(alice to bob, bob to alice, alice to carol, carol to alice, carol to bob)
                if (pinned.all { (holder, peer) -> holder.pinned(peer.nodeId) != null }) 1 else 0
            }
            bob.block(carol)
            assertNull("bob holds no key for carol", bob.pinned(carol.nodeId))

            val bytes = Random(PICTURE_SEED).nextBytes(PICTURE_BYTES)
            val hash = sha256Hex(bytes)
            assertTrue(carol.sendImage(bytes, HIDDEN, to = bob))
            val dm = carol.ownMessageId(carol.dmWith(bob), HIDDEN)
            lab.await(1) { carol.transport.sent.count { line -> dm in line } }
            bob.transport.awaitInboundDrained()

            bob.unblock(carol)
            carol.transport.lossy(bob.transport)
            alice.transport.lossy(bob.transport)
            lab.unlink(carol, bob)
            lab.link(carol, bob)
            lab.await(1) { if (bob.pinned(carol.nodeId) != null) 1 else 0 }
            bob.transport.awaitInboundDrained()

            lab.settle() // lab-lint: allow sleep-as-sync — a pause before checking nothing arrived
            assertNull("no row on bob", bob.row(dm))
            assertTrue("no ask for the picture", bob.transport.blobAsks.none { it.hash == hash })
            lab.awaitCustodyParity(alice, bob, carol)
            assertTrue("bob's custody holds the DM", dm in bob.custodyIds())
            assertTrue(carol.sendRoom(AFTER))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { Conversations.NEARBY }
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenEleven() =
        runBlocking {
            // A small bound, so the flood that passes it stays a lab's burst; the order it evicts in is the subject.
            val limits = LabLimits(blockedPerEntry = SMALL_BOUND)
            val alice = lab.node("alice", limits, board = false).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", limits, board = false).apply { setDisplayName("Bob") }
            val carol = lab.node("carol", limits, board = false).apply { setDisplayName("Carol") }
            // Dave hands the forger's frames to the others: a node's own flood never reaches its own store.
            val dave = lab.node("dave", limits, board = false).apply { setDisplayName("Dave") }
            lab.linkAll(alice to bob, bob to carol, alice to carol, dave to alice, dave to bob, dave to carol)
            lab.awaitAcquainted(alice, bob, carol, dave)
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, BEFORE))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }

            bob.block(alice)
            assertTrue(alice.sendGroup(groupId, HIDDEN))
            val post = alice.ownMessageId(groupId, HIDDEN)
            lab.awaitCustodyParity(alice, bob, carol)
            bob.transport.awaitInboundDrained()

            val sybil = LabSybil(seed = SYBIL_SEED, name = "sybil")
            dave.flood(sybil.profile(lab.clock.now()))
            lab.await(1) { if (listOf(alice, bob, carol).all { node -> node.pinned(sybil.nodeId) != null }) 1 else 0 }
            // A made-up roster of the forger and Bob, naming Alice as its creator.
            val members = listOf(sybil.nodeId, bob.nodeId)
            val forged = GroupInfo(id = Conversations.groupIdFor(members), members = members, createdBy = alice.nodeId)
            // Stamped before Alice's post, so [LabNode.unblock] writes hers first: only the order of eviction keeps it.
            val postSentAt = checkNotNull(alice.row(post)).sentAt
            dave.transport.sendBurst(bob.transport, (1..FLOOD_POSTS).map { sybil.groupPost(forged, postSentAt - it) })
            bob.transport.awaitInboundDrained()

            bob.unblock(alice)
            assertTrue("still held", bob.messages.isBlockRecorded(alice.nodeId, post))
            lab.clock.advance(PAST_HOURLY_PASS_MS)
            bob.heal()
            assertTrue("held after the hourly pass", bob.messages.isBlockRecorded(alice.nodeId, post))
            assertTrue(carol.sendGroup(groupId, AFTER))
            lab.await(1) { bob.decrypted(groupId).count { it.second == AFTER } }
            // Dave is the forger's radio, not a phone under test: its own flood never reaches its own store, so the stores
            // compared are the three phones'.
            lab.assertConverged(
                listOf(alice, carol),
                atLeast = 3,
                carriers = listOf(bob),
                custodyAcross = listOf(alice, bob, carol),
            ) { groupId }
            lab.settle() // lab-lint: allow sleep-as-sync — a pause before checking nothing arrived
            assertFalse("alice's hidden post showed on bob", bob.decrypted(groupId).any { it.second == HIDDEN })
            assertNull("bob holds a row for it", bob.row(post))
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenTwelve() =
        runBlocking {
            val alice = lab.node("alice", board = false).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", board = false).apply { setDisplayName("Bob") }
            val carol = lab.node("carol", board = false).apply { setDisplayName("Carol") }
            val carolsProfile: (WireEnvelope) -> Boolean = { isProfileOf(it, carol) }
            // Lossy from the link's first frame: a profile pushed at link-up must not reach Bob either.
            lab.link(alice, carol)
            lab.link(alice, bob) { alice.transport.lossy(bob.transport, carolsProfile) }
            lab.link(bob, carol) { carol.transport.lossy(bob.transport, carolsProfile) }
            lab.await(1) {
                val pinned = listOf(alice to bob, bob to alice, alice to carol, carol to alice, carol to bob)
                if (pinned.all { (holder, peer) -> holder.pinned(peer.nodeId) != null }) 1 else 0
            }
            bob.block(carol)
            assertTrue(carol.sendDm(bob, HIDDEN))
            val dm = carol.ownMessageId(carol.dmWith(bob), HIDDEN)
            lab.await(1) { carol.transport.sent.count { line -> dm in line } }
            bob.transport.awaitInboundDrained()

            bob.unblock(carol)
            bob.failMessageWrites = true
            carol.transport.lossy(bob.transport)
            alice.transport.lossy(bob.transport)
            lab.unlink(carol, bob)
            lab.link(carol, bob)
            lab.await(1) { if (bob.pinned(carol.nodeId) != null) 1 else 0 }
            bob.transport.awaitInboundDrained()
            bob.failMessageWrites = false

            assertTrue(carol.sendDm(bob, AFTER))
            lab.await(1) { bob.decrypted(bob.dmWith(carol)).count { it.second == AFTER } }
            bob.transport.awaitInboundDrained()
            lab.settle() // lab-lint: allow sleep-as-sync — a pause before checking nothing arrived
            assertFalse("the hidden DM showed on bob", bob.decrypted(bob.dmWith(carol)).any { it.second == HIDDEN })
            assertNull("bob holds a row for it", bob.row(dm))
            assertTrue(carol.sendRoom(AFTER))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { Conversations.NEARBY }
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenThirteen() =
        runBlocking {
            val (alice, bob) = pair()
            bob.block(alice)
            assertTrue(alice.sendDm(bob, HIDDEN))
            val dm = alice.ownMessageId(alice.dmWith(bob), HIDDEN)
            reached(bob, alice)

            bob.failMessageWrites = true
            assertFalse("tryUnblock answered false", bob.tryUnblock(alice))
            bob.failMessageWrites = false
            assertTrue("alice is still in blockedNodeIds", alice.nodeId in bob.settings.blockedNodeIds.first())
            assertTrue(alice.sendDm(bob, STILL_BLOCKED))
            reached(bob, alice)
            assertFalse(bob.decrypted(bob.dmWith(alice)).any { it.second == STILL_BLOCKED })

            bob.unblock(alice)
            assertHidden(bob, alice, dm)
            roomConverges(alice, bob)
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenFourteen() =
        runBlocking {
            val (alice, bob) = pair()
            bob.block(alice)
            alice.setDisplayName("Alicia")
            reached(bob, alice)

            bob.unblock(alice)
            lab.await(1) { if (bob.peer(alice)?.name == "Alicia") 1 else 0 }
            assertFalse("no rename line", MessageEntity.KIND_PEER_RENAMED in bob.notices(bob.dmWith(alice)))
            roomConverges(alice, bob)
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenFifteen() =
        runBlocking {
            val (alice, bob) = pair()
            bob.block(alice)
            val bytes = Random(FACE_SEED).nextBytes(PICTURE_BYTES)
            val hash = sha256Hex(bytes)
            alice.setAvatar(bytes)
            reached(bob, alice)

            // Alice pushes her new face to Bob, and Bob refuses it, keeping nothing: the baseline is taken once that
            // push is recorded and handled, so only what crosses after [LabNode.unblock] counts.
            val faceLine: (String) -> Boolean = { it.startsWith("${bob.nodeId} ") && it.endsWith(" $hash") }
            lab.await(1) { alice.transport.files.count(faceLine) }
            bob.transport.awaitInboundDrained()
            assertFalse("the push was refused", bob.holdsBlob(hash))
            val sentBefore = alice.transport.files.count(faceLine)
            bob.unblock(alice)
            lab.await(1) { if (bob.peer(alice)?.advertisedAvatar == hash) 1 else 0 }
            bob.reoffer()
            // The re-arm asks Alice first, as for any face; under load her own push may bring the bytes before any ask.
            lab.await(1) {
                val asked = bob.transport.blobAsks.any { it.hash == hash && it.to == alice.nodeId }
                if (asked || bob.holdsBlob(hash)) 1 else 0
            }
            val firstAsk = bob.transport.blobAsks.firstOrNull { it.hash == hash }
            assertTrue("the first ask went to alice", firstAsk == null || firstAsk.to == alice.nodeId)
            // The face shows within two re-arms. Before each one, every ask Bob sent Alice is answered: a copy that crossed
            // is awaited in Bob's store and the re-arm adopts it as it stands; only where none crossed does the clock move past
            // the serve memo's window first, so no answered ask is asked again.
            val shows: suspend () -> Boolean = { bob.peer(alice)?.avatarHash == hash }
            var shown = shows()
            repeat(FACE_ROUNDS) {
                if (!shown) {
                    alice.transport.awaitInboundDrained()
                    val asked = bob.transport.blobAsks.count { ask -> ask.to == alice.nodeId }
                    lab.await(1) { if (alice.metrics.files().blobAsksHandled >= asked) 1 else 0 }
                    if (alice.transport.files.count(faceLine) > sentBefore) {
                        lab.await(1) { if (bob.holdsBlob(hash)) 1 else 0 }
                    } else {
                        lab.clock.advance(PAST_SERVE_MEMO_MS)
                    }
                    bob.reoffer()
                    shown = lab.tryAwait(1) { if (shows()) 1 else 0 }
                }
            }
            assertTrue("the face never showed", shown)
            val sentAfter = alice.transport.files.count(faceLine)
            assertTrue("at most one copy over the link since the baseline", sentAfter - sentBefore <= 1)
            assertFalse("no face line", MessageEntity.KIND_PEER_AVATAR in bob.notices(bob.dmWith(alice)))
            roomConverges(alice, bob)
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenSixteen() =
        runBlocking {
            val alice = lab.node("alice", board = false).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", board = false).apply { setDisplayName("Bob") }
            val carol = lab.node("carol", board = false).apply { setDisplayName("Carol") }
            lab.linkAll(alice to bob, bob to carol, alice to carol)
            lab.awaitAcquainted(alice, bob, carol)
            bob.block(alice)
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, HIDDEN))
            lab.awaitCustodyParity(alice, bob, carol)
            bob.transport.awaitInboundDrained()
            assertNull("no group yet", bob.group(groupId))

            bob.unblock(alice)
            lab.await(1) { if (carol.group(groupId) != null) 1 else 0 }
            assertTrue(carol.sendGroup(groupId, BEFORE))
            lab.await(1) { bob.decrypted(groupId).count { it.second == BEFORE } }
            assertTrue(alice.sendGroup(groupId, AFTER))
            lab.await(1) { bob.decrypted(groupId).count { it.second == AFTER } }
            assertFalse(MessageEntity.KIND_MEMBER_REJOINED in bob.notices(groupId))
            assertFalse("the hidden post stays hidden", bob.decrypted(groupId).any { it.second == HIDDEN })
            lab.assertConverged(listOf(alice, carol), atLeast = 3, carriers = listOf(bob)) { groupId }
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenSeventeen() =
        runBlocking {
            val alice = lab.node("alice", board = false).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", board = false).apply { setDisplayName("Bob") }
            val carol = lab.node("carol", board = false).apply { setDisplayName("Carol") }
            lab.linkAll(alice to bob, bob to carol, alice to carol)
            lab.awaitAcquainted(alice, bob, carol)
            val groupId = carol.createGroup(alice, bob)
            assertTrue(carol.sendGroup(groupId, BEFORE))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }

            bob.block(alice)
            bob.failMessageWrites = true
            assertTrue(alice.sendDm(bob, HIDDEN))
            assertTrue(alice.sendGroup(groupId, HIDDEN))
            val dm = alice.ownMessageId(alice.dmWith(bob), HIDDEN)
            lab.awaitCustodyParity(alice, bob, carol)
            bob.transport.awaitInboundDrained()
            bob.failMessageWrites = false
            bob.reoffer()
            // A restart keeps only what is written, so the read below finds what the pass made durable. The start records
            // the post again, so only the DM's read tells a written record from a pending one.
            bob.restart()
            assertTrue("the DM is recorded", bob.messages.isBlockRecorded(alice.nodeId, dm))
            lab.linkAll(alice to bob, bob to carol)

            bob.unblock(alice)
            lab.clock.advance(PAST_HOURLY_PASS_MS)
            bob.heal()
            bob.restart()
            lab.linkAll(alice to bob, bob to carol)
            assertTrue(carol.sendGroup(groupId, AFTER))
            lab.await(1) { bob.decrypted(groupId).count { it.second == AFTER } }
            lab.settle() // lab-lint: allow sleep-as-sync — a pause before checking nothing arrived
            assertFalse(bob.decrypted(groupId).any { it.second == HIDDEN })
            assertNull(bob.row(dm))
            lab.assertConverged(listOf(alice, carol), atLeast = 3, carriers = listOf(bob)) { groupId }
        }

    /** What a block hides stays hidden ([LabNode.block], [LabNode.unblock], revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenEighteen() =
        runBlocking {
            val alice = lab.node("alice", board = false).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", board = false).apply { setDisplayName("Bob") }
            val carol = lab.node("carol", board = false).apply { setDisplayName("Carol") }
            lab.linkAll(alice to bob, bob to carol, alice to carol)
            lab.awaitAcquainted(alice, bob, carol)
            lab.befriend(alice, bob, carol)
            val groupId = carol.createGroup(alice, bob)
            assertTrue(carol.sendGroup(groupId, BEFORE))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }
            val shownBefore = bob.group(groupId)?.photoShownHash

            bob.block(alice)
            val bytes = Random(PHOTO_SEED).nextBytes(PICTURE_BYTES)
            val hash = sha256Hex(bytes)
            alice.setGroupPhoto(groupId, bytes)
            assertTrue(alice.sendGroup(groupId, HIDDEN))
            lab.await(1) { if (carol.group(groupId)?.photoShownHash == hash) 1 else 0 }
            lab.awaitCustodyParity(alice, bob, carol)
            bob.transport.awaitInboundDrained()

            bob.unblock(alice)
            lab.clock.advance(PAST_HOURLY_PASS_MS)
            bob.heal()
            bob.transport.awaitInboundDrained()
            lab.await(1) { if (bob.group(groupId)?.photoHash == hash) 1 else 0 }
            assertTrue(
                "shown: the old photo, or the new one if the re-arm fetched it",
                bob.group(groupId)?.photoShownHash in setOf(shownBefore, hash),
            )
            // Whether an ask goes out now is the authorless re-arm's to decide, an ordinary want; the hidden post's own path
            // asking nothing is `InboundPipelineTest`'s to show, where no re-arm runs.

            assertTrue(carol.sendGroup(groupId, AFTER))
            lab.await(1) { if (bob.group(groupId)?.photoShownHash == hash) 1 else 0 }
            for (holder in listOf(alice, carol)) {
                val copies = holder.transport.files.count { it.startsWith(bob.nodeId) && it.endsWith(hash) }
                assertTrue("${holder.name} sent bob $copies copies", copies <= 1)
            }
            lab.assertConverged(listOf(alice, carol), atLeast = 3, carriers = listOf(bob)) { groupId }
            assertFalse("alice's hidden post showed on bob", bob.decrypted(groupId).any { it.second == HIDDEN })
        }

    private fun isProfileOf(
        wire: WireEnvelope,
        author: LabNode,
    ): Boolean = WireCodec.decodeEnvelope(wire.signed)?.let { it.type == FrameType.PROFILE && it.senderId == author.nodeId } == true

    /** [LabNode.block], Alice writes, [LabNode.unblock]; then a DM each way. */
    private suspend fun hiddenThenBothWays(postQuantum: Boolean) {
        val (alice, bob) = pair(postQuantum)
        bob.block(alice)
        assertTrue(alice.sendDm(bob, HIDDEN))
        val dm = alice.ownMessageId(alice.dmWith(bob), HIDDEN)
        reached(bob, alice)

        lab.clock.advance(PAST_RESET_FLOOR_MS)
        // In the set `SetReset.inKeepSet` leaves out `blockedNodeIds` (revision 179), so there Bob's reset goes after
        // [LabNode.unblock].
        if (postQuantum) bob.unblock(alice)
        assertNull("bob's reset went out", bob.resetSession(alice))
        lab.settle() // lab-lint: allow sleep-as-sync — alice's side of the reset has no event bob can see
        reached(bob, alice)
        if (!postQuantum) bob.unblock(alice)
        lab.clock.advance(PAST_SEEN_WINDOW_MS)
        alice.reoffer()
        reached(bob, alice)
        assertHidden(bob, alice, dm)
        // The copy that comes again is awaited, not assumed.
        assertTrue(
            "no copy came again",
            lab.tryAwait(1) {
                alice.reoffer()
                if (bob.drops(DropReason.BLOCK_RECORDED) > 0) 1 else 0
            },
        )
        assertHidden(bob, alice, dm)

        assertTrue(alice.sendDm(bob, AFTER))
        lab.awaitReceipt(alice, alice.ownMessageId(alice.dmWith(bob), AFTER), bob)
        assertTrue(bob.sendDm(alice, BACK))
        lab.awaitReceipt(bob, bob.ownMessageId(bob.dmWith(alice), BACK), alice)
        assertHidden(bob, alice, dm)
        roomConverges(alice, bob)
    }

    /** Two acquainted nodes with a confirmed session: one DM each way, both shown. */
    private suspend fun pair(postQuantum: Boolean = false): Pair<LabNode, LabNode> {
        val limits = if (postQuantum) PQ_LIMITS else LabLimits()
        val alice = lab.node("alice", limits, board = false).apply { setDisplayName("Alice") }
        val bob = lab.node("bob", limits, board = false).apply { setDisplayName("Bob") }
        lab.link(alice, bob)
        lab.awaitAcquainted(alice, bob)
        if (postQuantum) lab.befriend(alice, bob)
        assertTrue(alice.sendDm(bob, BEFORE))
        assertTrue(bob.sendDm(alice, BEFORE))
        lab.assertConverged(listOf(alice, bob), atLeast = 2) { it.dmWith(if (it === alice) bob else alice) }
        return alice to bob
    }

    /** Waits until [bob] holds every frame [alice] custodies and has handled each: what was sent has reached him. */
    private suspend fun reached(
        bob: LabNode,
        alice: LabNode,
    ) {
        lab.awaitCustodyParity(alice, bob)
        bob.transport.awaitInboundDrained()
    }

    private suspend fun assertHidden(
        bob: LabNode,
        alice: LabNode,
        dm: String,
    ) {
        lab.settle() // lab-lint: allow sleep-as-sync — a pause before checking nothing arrived
        assertFalse("the hidden DM showed on bob", bob.decrypted(bob.dmWith(alice)).any { it.second == HIDDEN })
        assertNull("bob holds a row for it", bob.row(dm))
        assertFalse("alice got bob's ✓✓ for it", alice.receiptPlanes(dm).containsKey(bob.nodeId))
    }

    /** A room post after it all converges on both: the stores agree, whatever the hidden thread holds. */
    private suspend fun roomConverges(
        alice: LabNode,
        bob: LabNode,
    ) {
        assertTrue(alice.sendRoom(AFTER))
        lab.assertConverged(listOf(alice, bob), atLeast = 1) { Conversations.NEARBY }
    }

    /** Carol's group with Alice and Bob; [LabNode.block], Alice posts, [LabNode.unblock], then [after] runs on Bob. */
    private suspend fun groupPostAfter(after: suspend (LabNode) -> Unit) {
        val alice = lab.node("alice", board = false).apply { setDisplayName("Alice") }
        val bob = lab.node("bob", board = false).apply { setDisplayName("Bob") }
        val carol = lab.node("carol", board = false).apply { setDisplayName("Carol") }
        lab.linkAll(alice to bob, bob to carol, alice to carol)
        lab.awaitAcquainted(alice, bob, carol)
        val groupId = carol.createGroup(alice, bob)
        assertTrue(carol.sendGroup(groupId, BEFORE))
        lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }
        assertTrue(alice.sendGroup(groupId, BEFORE))
        lab.assertConverged(listOf(alice, bob, carol), atLeast = 2) { groupId }

        bob.block(alice)
        assertTrue(alice.sendGroup(groupId, HIDDEN))
        val post = alice.ownMessageId(groupId, HIDDEN)
        lab.awaitCustodyParity(alice, bob, carol)
        bob.transport.awaitInboundDrained()
        bob.unblock(alice)

        after(bob)
        lab.linkAll(alice to bob, bob to carol)
        assertTrue(carol.sendGroup(groupId, AFTER))
        lab.await(1) { bob.decrypted(groupId).count { it.second == AFTER } }
        lab.assertConverged(listOf(alice, carol), atLeast = 4, carriers = listOf(bob)) { groupId }
        lab.settle() // lab-lint: allow sleep-as-sync — a pause before checking nothing arrived
        assertFalse("the hidden post showed on bob", bob.decrypted(groupId).any { it.second == HIDDEN })
        assertNull("bob holds a row for it", bob.row(post))
    }

    private companion object {
        const val BEFORE = "before"
        const val BEFORE_BLOCK = "unread earlier"
        const val HIDDEN = "hidden"
        const val STILL_BLOCKED = "second"
        const val AFTER = "after"
        const val BACK = "back"
        const val MINUTE_MS = 60_000L

        /** Past the one-minute reset floor the pair's opening stamped. */
        const val PAST_RESET_FLOOR_MS = 2 * MINUTE_MS

        /** Past the 60 min incidental replacement floor. */
        const val PAST_INCIDENTAL_FLOOR_MS = 61 * MINUTE_MS

        /** Past the router's 10 min seen window and the pass a minute after it. */
        const val PAST_SEEN_WINDOW_MS = 12 * MINUTE_MS

        /** Past the hour between two of the maintenance passes. */
        const val PAST_HOURLY_PASS_MS = 61 * MINUTE_MS

        const val PICTURE_SEED = 1_800
        const val PICTURE_BYTES = 4_096
        const val SYBIL_SEED = 1_801
        const val PHOTO_SEED = 1_802
        const val FACE_SEED = 1_803
        const val FACE_ROUNDS = 2

        /** Past the 45 s window a holder serves one asker one hash in, and a second's grace. */
        const val PAST_SERVE_MEMO_MS = 46_000L

        /** The flood scenario's bound per bucket, and a flood past it. */
        const val SMALL_BOUND = 50
        const val FLOOD_POSTS = 60
    }
}
