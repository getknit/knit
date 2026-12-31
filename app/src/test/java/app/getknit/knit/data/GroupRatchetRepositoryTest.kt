package app.getknit.knit.data

import app.getknit.knit.data.ratchet.GroupRatchetRepository
import app.getknit.knit.mesh.crypto.ratchet.GroupRatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.GroupRatchetSessions
import app.getknit.knit.mesh.protocol.GroupRatchetHeader
import app.getknit.knit.mesh.protocol.GroupSeed
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [GroupRatchetRepository] over the real Room SQL (the [RoomDbTest] pattern): row mapping fidelity,
 * the applyOpen delta semantics (mint-era-keyed rows, skipped-key lifecycle), the seed outbox, and
 * the retention sweep that enforces the group PFS window (docs/GROUP_FORWARD_SECRECY.md §10).
 */
class GroupRatchetRepositoryTest : RoomDbTest() {
    private val repo by lazy { GroupRatchetRepository(db.groupRatchetDao(), clock = { NOW }) }

    private fun sendChain(
        epoch: Int = 1,
        mintedAt: Long = NOW,
        count: Int = 0,
    ) = GroupRatchetEngine.SendChain(
        groupId = GROUP,
        epoch = epoch,
        seed = ByteArray(32) { 1 },
        chainKey = ByteArray(32) { (2 + epoch).toByte() },
        count = count,
        mintedAt = mintedAt,
        export = ByteArray(32) { 3 },
    )

    private fun recvChain(
        senderId: String = SENDER,
        epoch: Int = 1,
        mintedAt: Long = NOW,
        next: Int = 0,
        lastUsedAt: Long = NOW,
    ) = GroupRatchetEngine.RecvChain(
        groupId = GROUP,
        senderId = senderId,
        epoch = epoch,
        mintedAt = mintedAt,
        chainKey = ByteArray(32) { 4 },
        next = next,
        lastUsedAt = lastUsedAt,
    )

    @Test
    fun sendChainRoundTripsAndNewestWins() =
        runTest {
            repo.commitSend(sendChain(epoch = 1, count = 7))
            repo.commitSend(sendChain(epoch = 2, mintedAt = NOW + 5))

            val newest = checkNotNull(repo.sendChain(GROUP))
            assertEquals(2, newest.epoch)
            assertEquals(NOW + 5, newest.mintedAt)
            assertEquals(listOf(2, 1), repo.sendChains(GROUP).map { it.epoch })

            val older = repo.sendChains(GROUP).last()
            assertEquals(7, older.count)
            assertArrayEquals(ByteArray(32) { 1 }, older.seed)
        }

    @Test
    fun aSealAdvanceUpdatesTheSameEpochRow() =
        runTest {
            repo.commitSend(sendChain(epoch = 1, count = 0))
            repo.commitSend(sendChain(epoch = 1, count = 1))

            assertEquals(1, repo.sendChains(GROUP).size)
            assertEquals(1, checkNotNull(repo.sendChain(GROUP)).count)
        }

    @Test
    fun recvChainsComeBackNewestMintFirst() =
        runTest {
            repo.insertRecvChain(recvChain(mintedAt = NOW - 10))
            repo.insertRecvChain(recvChain(mintedAt = NOW))

            val chains = repo.recvChains(GROUP, SENDER, epoch = 1)
            assertEquals(listOf(NOW, NOW - 10), chains.map { it.mintedAt })
        }

    @Test
    fun applyOpenUpsertsTheChainAndCyclesSkippedKeys() =
        runTest {
            repo.insertRecvChain(recvChain())
            val skipped =
                listOf(
                    GroupRatchetEngine.SkippedKey(epoch = 1, mintedAt = NOW, idx = 0, msgKey = ByteArray(32) { 9 }, createdAt = NOW),
                    GroupRatchetEngine.SkippedKey(epoch = 1, mintedAt = NOW, idx = 1, msgKey = ByteArray(32) { 8 }, createdAt = NOW),
                )
            repo.applyOpen(
                GROUP,
                SENDER,
                GroupRatchetEngine.OpenDelta(recvChain = recvChain(next = 3), skippedInserts = skipped),
                headerSe = 1,
                headerN = 2,
            )

            assertEquals(3, repo.recvChains(GROUP, SENDER, 1).single().next)
            assertArrayEquals(ByteArray(32) { 9 }, repo.skippedKeys(GROUP, SENDER, 1, 0).single().msgKey)

            // Consuming idx 0 deletes the named mint's row at that position and touches nothing else.
            repo.applyOpen(
                GROUP,
                SENDER,
                GroupRatchetEngine.OpenDelta(recvChain = null, consumedSkippedMintedAt = NOW),
                headerSe = 1,
                headerN = 0,
            )
            assertTrue(repo.skippedKeys(GROUP, SENDER, 1, 0).isEmpty())
            assertEquals(1, repo.skippedKeys(GROUP, SENDER, 1, 1).size)
        }

    /**
     * #177 over the real SQL: a receiver holding two mints of epoch 1 banks a key per mint at index 3, and spending
     * the new mint's must leave the old mint's. The delete used to ignore `mintedAt`, so the old era's n = 3 found no
     * key, both chains were past it, and it dropped as DUPLICATE on every re-serve.
     */
    @Test
    fun aSkippedKeyIsSpentByItsMintAndTheSiblingEraStillOpens() =
        runTest {
            val engine = GroupRatchetEngine()
            val receiver = GroupRatchetSessions(repo)
            val oldMint = engine.mint(GROUP, SENDER, prevEpoch = 0, now = NOW - 10)
            val newMint = engine.mint(GROUP, SENDER, prevEpoch = 0, now = NOW)

            fun frames(chain: GroupRatchetEngine.SendChain): List<GroupRatchetEngine.SealResult> {
                var at = chain
                return (0..5).map { checkNotNull(engine.seal(at, "${chain.mintedAt}:$it".toByteArray(), AAD)).also { r -> at = r.chain } }
            }
            val old = frames(oldMint)
            val new = frames(newMint)
            receiver.adoptSeeds(GROUP, SENDER, listOf(GroupSeed(1, oldMint.seed, oldMint.mintedAt)), now = NOW)
            receiver.adoptSeeds(GROUP, SENDER, listOf(GroupSeed(1, newMint.seed, newMint.mintedAt)), now = NOW)

            suspend fun open(frame: GroupRatchetEngine.SealResult): Boolean =
                receiver.commitOpen(
                    GROUP,
                    SENDER,
                    GroupRatchetHeader(frame.header.se, frame.header.n),
                    frame.nonce,
                    frame.ct,
                    AAD,
                    NOW,
                ) {}

            assertTrue(open(old[5]))
            assertTrue(open(new[5]))
            assertTrue(open(new[3]))
            assertEquals(listOf(NOW - 10), repo.skippedKeys(GROUP, SENDER, 1, 3).map { it.mintedAt })
            assertTrue("the old era's n = 3 opens on its own key", open(old[3]))
            assertTrue(repo.skippedKeys(GROUP, SENDER, 1, 3).isEmpty())
        }

    @Test
    fun theOutboxTracksSendsAndAcksMonotonically() =
        runTest {
            repo.markKeySent(GROUP, MEMBER, epoch = 1, at = NOW)
            repo.markKeySent(GROUP, MEMBER, epoch = 2, at = NOW + 1)

            var row = checkNotNull(repo.keySend(GROUP, MEMBER))
            assertEquals(2, row.sentEpoch)
            assertEquals(0, row.ackedEpoch)

            repo.markKeyAcked(GROUP, MEMBER, epoch = 2, at = NOW + 2)
            row = checkNotNull(repo.keySend(GROUP, MEMBER))
            assertEquals(2, row.ackedEpoch)
            assertEquals(NOW + 2, row.ackedAt)

            // A stale (older-epoch) ack never rewinds; an ack with no row is ignored.
            repo.markKeyAcked(GROUP, MEMBER, epoch = 1, at = NOW + 3)
            assertEquals(2, checkNotNull(repo.keySend(GROUP, MEMBER)).ackedEpoch)
            repo.markKeyAcked(GROUP, "stranger0", epoch = 9, at = NOW)
            assertNull(repo.keySend(GROUP, "stranger0"))

            repo.deleteKeySend(GROUP, MEMBER)
            assertNull(repo.keySend(GROUP, MEMBER))
        }

    @Test
    fun purgeGroupDropsEveryTable() =
        runTest {
            repo.commitSend(sendChain())
            repo.insertRecvChain(recvChain())
            repo.applyOpen(
                GROUP,
                SENDER,
                GroupRatchetEngine.OpenDelta(
                    recvChain = null,
                    skippedInserts =
                        listOf(GroupRatchetEngine.SkippedKey(epoch = 1, mintedAt = NOW, idx = 0, msgKey = ByteArray(32), createdAt = NOW)),
                ),
                headerSe = 1,
                headerN = 0,
            )
            repo.markKeySent(GROUP, MEMBER, epoch = 1, at = NOW)

            repo.purgeGroup(GROUP)

            // The send chain's keys go; its number stays on a retired row (ADR 2026-10.xgwj).
            assertTrue(checkNotNull(repo.sendChain(GROUP)).isRetired)
            assertTrue(repo.sendChains(GROUP).isEmpty())
            assertTrue(repo.recvChains(GROUP, SENDER, 1).isEmpty())
            assertTrue(repo.skippedKeys(GROUP, SENDER, 1, 0).isEmpty())
            assertNull(repo.keySend(GROUP, MEMBER))
        }

    @Test
    fun purgeGroupKeepingReceiveRetiresTheSendChainDropsTheOutboxAndKeepsTheReceiveSide() =
        runTest {
            // #386: a declined group request keeps its members' receive chains and skipped keys (the 48 h sweep bounds them).
            repo.commitSend(sendChain())
            repo.insertRecvChain(recvChain())
            repo.applyOpen(
                GROUP,
                SENDER,
                GroupRatchetEngine.OpenDelta(
                    recvChain = null,
                    skippedInserts =
                        listOf(GroupRatchetEngine.SkippedKey(epoch = 1, mintedAt = NOW, idx = 0, msgKey = ByteArray(32), createdAt = NOW)),
                ),
                headerSe = 1,
                headerN = 0,
            )
            repo.markKeySent(GROUP, MEMBER, epoch = 1, at = NOW)

            repo.purgeGroupKeepingReceive(GROUP)

            assertTrue(checkNotNull(repo.sendChain(GROUP)).isRetired)
            assertTrue(repo.sendChains(GROUP).isEmpty())
            assertNull(repo.keySend(GROUP, MEMBER))
            assertEquals(1, repo.recvChains(GROUP, SENDER, 1).size)
            assertEquals(1, repo.skippedKeys(GROUP, SENDER, 1, 0).size)

            // And the sweep still takes them once they go unused past the window.
            repo.sweep(NOW + GroupRatchetRepository.RECV_CHAIN_TTL_MS + 1)
            assertTrue(repo.recvChains(GROUP, SENDER, 1).isEmpty())
            assertTrue(repo.skippedKeys(GROUP, SENDER, 1, 0).isEmpty())
        }

    @Test
    fun sweepEnforcesTheRetentionWindows() =
        runTest {
            val old = NOW - GroupRatchetRepository.SKIPPED_TTL_MS - 1
            repo.insertRecvChain(recvChain(epoch = 1, lastUsedAt = old))
            repo.insertRecvChain(recvChain(epoch = 2))
            repo.applyOpen(
                GROUP,
                SENDER,
                GroupRatchetEngine.OpenDelta(
                    recvChain = null,
                    skippedInserts =
                        listOf(
                            GroupRatchetEngine.SkippedKey(epoch = 1, mintedAt = NOW, idx = 0, msgKey = ByteArray(32), createdAt = old),
                            GroupRatchetEngine.SkippedKey(epoch = 2, mintedAt = NOW, idx = 0, msgKey = ByteArray(32), createdAt = NOW),
                        ),
                ),
                headerSe = 1,
                headerN = 9,
            )

            repo.sweep(NOW)

            assertTrue(repo.recvChains(GROUP, SENDER, 1).isEmpty())
            assertEquals(1, repo.recvChains(GROUP, SENDER, 2).size)
            assertTrue(repo.skippedKeys(GROUP, SENDER, 1, 0).isEmpty())
            assertEquals(1, repo.skippedKeys(GROUP, SENDER, 2, 0).size)
        }

    @Test
    fun sweepRetiresSupersededSendChainsButDrainsThePreviousOne() =
        runTest {
            repo.commitSend(sendChain(epoch = 1, mintedAt = NOW - 10))
            repo.commitSend(sendChain(epoch = 2, mintedAt = NOW - 5))
            repo.commitSend(sendChain(epoch = 3, mintedAt = NOW))

            // The newest mint is fresh: keep it and the draining previous epoch, drop the rest.
            repo.sweep(NOW)
            assertEquals(listOf(3, 2), repo.sendChains(GROUP).map { it.epoch })

            // Once the newest mint is older than the drain window, only it survives.
            repo.sweep(NOW + GroupRatchetRepository.PREV_SEED_RETAIN_MS)
            assertEquals(listOf(3), repo.sendChains(GROUP).map { it.epoch })
            assertNotNull(repo.sendChain(GROUP))
        }

    /**
     * #167 (ADR 2026-10.xgwj): a departure or rejoin rekey retires the chains — keys gone, the newest number
     * kept — so the next seal mints the next number, never a second epoch 1 a receiver would hold as stale.
     */
    @Test
    fun aForcedRekeyRetiresTheChainsAndTheNextSealMintsPastThem() =
        runTest {
            val sessions = GroupRatchetSessions(repo)
            // An exhausted epoch 1, still draining, so the seal mints epoch 2 over it.
            repo.commitSend(sendChain(epoch = 1, mintedAt = NOW - 10, count = GroupRatchetEngine.MAX_EPOCH_MESSAGES))
            val first = sessions.sealed("one", "a", now = NOW)
            val firstEpoch = checkNotNull(first.minted).epoch
            assertEquals(listOf(2, 1), repo.sendChains(GROUP).map { it.epoch })

            repo.retireSendChains(GROUP)

            val retired = checkNotNull(repo.sendChain(GROUP))
            assertEquals(firstEpoch, retired.epoch)
            assertEquals(NOW, retired.mintedAt)
            assertTrue(retired.isRetired)
            assertEquals("no key byte survives", 0, retired.seed.size + retired.chainKey.size + retired.export.size)
            assertEquals(GroupRatchetEngine.MAX_EPOCH_MESSAGES, retired.count)
            assertEquals("the draining seed went too", 1, db.groupRatchetDao().sendChains(GROUP).size)
            assertTrue("a retired chain is never re-served", repo.sendChains(GROUP).isEmpty())
            assertTrue(sessions.currentSeeds(GROUP).isEmpty())

            val second = sessions.sealed("two", "b", now = NOW + 1)
            assertEquals(firstEpoch + 1, checkNotNull(second.minted).epoch)
            assertEquals(listOf(firstEpoch + 1), repo.sendChains(GROUP).map { it.epoch })
            assertEquals(listOf(firstEpoch + 1), sessions.currentSeeds(GROUP).map { it.epoch })
        }

    @Test
    fun retiringTwiceKeepsTheNumberAndRetiringNothingIsANoOp() =
        runTest {
            repo.retireSendChains(GROUP)
            assertNull(repo.sendChain(GROUP))
            assertTrue(db.groupRatchetDao().sendChainGroupIds().isEmpty())

            repo.commitSend(sendChain(epoch = 4))
            repo.retireSendChains(GROUP)
            repo.retireSendChains(GROUP)
            assertEquals(4, checkNotNull(repo.sendChain(GROUP)).epoch)
            assertTrue(checkNotNull(repo.sendChain(GROUP)).isRetired)
        }

    @Test
    fun anExhaustedLiveChainIsStillReServed() =
        runTest {
            // Rule 2 (count) keeps the seed; only a forced rekey's retired row is filtered out.
            repo.commitSend(sendChain(epoch = 2, count = GroupRatchetEngine.MAX_EPOCH_MESSAGES))
            assertEquals(listOf(2), repo.sendChains(GROUP).map { it.epoch })
        }

    @Test
    fun theSweepKeepsARetiredNewestAndDrainsItAfterTheNextMint() =
        runTest {
            repo.commitSend(sendChain(epoch = 1, mintedAt = NOW - GroupRatchetRepository.PREV_SEED_RETAIN_MS))
            repo.retireSendChains(GROUP)

            // Newest, older than any drain window: it holds the number the next mint must pass.
            repo.sweep(NOW)
            assertEquals(1, checkNotNull(repo.sendChain(GROUP)).epoch)

            repo.commitSend(sendChain(epoch = 2, mintedAt = NOW))
            repo.sweep(NOW + 1)
            assertEquals(listOf(2, 1), db.groupRatchetDao().sendChains(GROUP).map { it.epoch })
            assertEquals(listOf(2), repo.sendChains(GROUP).map { it.epoch })

            repo.sweep(NOW + GroupRatchetRepository.PREV_SEED_RETAIN_MS)
            assertEquals(listOf(2), db.groupRatchetDao().sendChains(GROUP).map { it.epoch })
        }

    /**
     * A local leave or delete (ADR 2026-10.xgwj): the same people re-created are the same group id, so the purge
     * keeps the epoch number the others hold, and the next mint numbers past it instead of reusing epoch 1.
     */
    @Test
    fun aPurgeKeepsAKeylessRetiredRowAndTheNextMintNumbersPastIt() =
        runTest {
            val sessions = GroupRatchetSessions(repo)
            val first = sessions.sealed("one", "a", now = NOW)
            val epoch = checkNotNull(first.minted).epoch

            repo.purgeGroup(GROUP)

            val retired = checkNotNull(repo.sendChain(GROUP))
            assertEquals(epoch, retired.epoch)
            assertEquals("no key byte survives", 0, retired.seed.size + retired.chainKey.size + retired.export.size)
            assertTrue(repo.sendChains(GROUP).isEmpty())

            val second = sessions.sealed("two", "b", now = NOW + 1)
            assertEquals(epoch + 1, checkNotNull(second.minted).epoch)
        }

    /**
     * ADR 2026-10.xgwj: a retired number is never dropped while it is the newest — numbering only rises, except
     * after a wipe. A left group keeps this one key-less row for good.
     */
    @Test
    fun aRetiredNewestRowKeepsItsNumberAndNoKeyForever() =
        runTest {
            repo.commitSend(sendChain(epoch = 3, mintedAt = NOW))
            repo.retireSendChains(GROUP)

            repo.sweep(NOW + THIRTY_DAYS)

            val retired = checkNotNull(repo.sendChain(GROUP))
            assertEquals(3, retired.epoch)
            assertTrue(retired.isRetired)
            assertEquals("no key byte", 0, retired.seed.size + retired.chainKey.size + retired.export.size)
            assertTrue(repo.sendChains(GROUP).isEmpty())

            val next = GroupRatchetSessions(repo).sealed("x", "a", now = NOW + THIRTY_DAYS)
            assertEquals(4, checkNotNull(next.minted).epoch)
        }

    @Test
    fun theSweepNeverDropsALiveNewestChain() =
        runTest {
            // Long past every window, but live: it is still the sealing epoch and the re-distribution source.
            repo.commitSend(sendChain(epoch = 5, mintedAt = NOW))
            repo.sweep(NOW + THIRTY_DAYS)
            assertEquals(listOf(5), repo.sendChains(GROUP).map { it.epoch })

            repo.commitSend(sendChain(epoch = 6, mintedAt = NOW, count = GroupRatchetEngine.MAX_EPOCH_MESSAGES))
            repo.sweep(NOW + THIRTY_DAYS)
            assertEquals("an exhausted chain is not a retired one", listOf(6), repo.sendChains(GROUP).map { it.epoch })
        }

    /**
     * The departure guard inside the seal (the crypto review of 2026-11-26): a group gone or left when the seal takes the
     * lock mints nothing and persists nothing, so a re-created group of the same id never inherits a keyed chain no seed
     * went out for, and a retired number stays retired; the roster the read answered rides out with a seal that runs.
     */
    @Test
    fun aSealWhoseRosterReadFindsTheGroupGoneMintsAndPersistsNothing() =
        runTest {
            val sessions = GroupRatchetSessions(repo)
            val gone = sessions.sealGroup(GROUP, SELF, "x".toByteArray(), "a".toByteArray(), now = NOW) { null }
            assertEquals(GroupRatchetSessions.GroupSeal.Gone, gone)
            assertNull("a gone group minted a chain", repo.sendChain(GROUP))

            val first = sessions.sealed("one", "a", now = NOW)
            repo.retireSendChains(GROUP)
            assertEquals(
                GroupRatchetSessions.GroupSeal.Gone,
                sessions.sealGroup(GROUP, SELF, "y".toByteArray(), "b".toByteArray(), NOW + 1) { null },
            )
            val retired = checkNotNull(repo.sendChain(GROUP))
            assertTrue("the retired row was keyed again", retired.isRetired)
            assertEquals(checkNotNull(first.minted).epoch, retired.epoch)

            val roster = listOf("bbbb", "cccc")
            val next = sessions.sealGroup(GROUP, SELF, "z".toByteArray(), "c".toByteArray(), NOW + 2) { roster }
            assertEquals(roster, (next as GroupRatchetSessions.GroupSeal.Sealed).roster)
        }

    // One seal whose roster read holds the group, as every seal here but the guard's own case.
    private suspend fun GroupRatchetSessions.sealed(
        text: String,
        aad: String,
        now: Long,
    ): GroupRatchetSessions.GroupSeal.Sealed =
        sealGroup(GROUP, SELF, text.toByteArray(), aad.toByteArray(), now) {
            emptyList()
        } as GroupRatchetSessions.GroupSeal.Sealed

    private companion object {
        const val SELF = "self0000"
        const val THIRTY_DAYS = 30 * 24 * 60 * 60_000L
        const val NOW = 1_700_000_000_000L
        const val GROUP = "g-0123456789abcdef01234567"
        const val SENDER = "sender00"
        const val MEMBER = "member00"
        val AAD = "frame|$GROUP".toByteArray()
    }
}
