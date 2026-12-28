@file:OptIn(ExperimentalCoroutinesApi::class) // currentTime / runCurrent / advanceTimeBy are experimental kotlinx APIs

package app.getknit.knit.mesh.spool

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * When [ScopeConfigIssuer]'s loop sweeps: at once for a change of an input or a moved DM root, and otherwise when the
 * last sweep said something falls due. What one sweep issues is [ScopeConfigIssuerTest]'s. Wholly on virtual time, the
 * clock included, over a journal in memory.
 */
class ScopeConfigIssuerLoopTest {
    private class Journal : HomeJournal {
        override val home = MutableStateFlow<String?>(PublicSpools.LEGACY_HOST)
        override val directory = MutableStateFlow(PublicSpools.BAKED)
        private val owes = mutableSetOf<String>()

        override suspend fun owed(): Set<String> = owes.toSet()

        override suspend fun owe(conversationId: String) {
            owes += conversationId
        }

        override suspend fun paid(conversationId: String) {
            owes -= conversationId
        }

        override suspend fun directoryReadAt(): Long = 0L

        override suspend fun settle(nodeId: String): Pair<String?, String>? = null

        override suspend fun putDirectory(
            entries: List<PublicSpool>,
            at: Long,
        ) = Unit

        override suspend fun markDirectoryRead(at: Long) = Unit
    }

    private val journal = Journal()
    private val winners = MutableStateFlow<Map<String, ScopeConfig>>(emptyMap())
    private val groups = MutableStateFlow<List<IssuerGroup>>(emptyList())
    private val roots = MutableSharedFlow<String>(extraBufferCapacity = 1)
    private var peers = setOf(PEER)
    private var sealable = true

    /** Every send tried: whose conversation, and at what virtual time. */
    private val tries = mutableListOf<Pair<String, Long>>()

    private fun TestScope.issuer() =
        ScopeConfigIssuer(
            journal = journal,
            selfId = { ME },
            active = MutableStateFlow(setOf(PublicSpools.LEGACY_URL)),
            winners = winners,
            peerOwn = { _, _ -> null },
            groups = groups,
            rootChanges = roots,
            dmPeers = { peers },
            send = { id, config ->
                tries += id to currentTime
                // A config that went out stands as the winner, as `ScopeConfigRepository.reserve` leaves it.
                if (sealable) {
                    winners.value +=
                        id to
                        ScopeConfig(id, config.groupId, ME, config.spools, config.maxFrames, config.ttlMs, config.maxBlob, config.version)
                }
                sealable
            },
            clock = { START + currentTime },
            jitter = { 0L },
        )

    @Test
    fun aHomeThatMovesOffPublicOneIsToldAtOnce() =
        runTest {
            issuer().start(backgroundScope)
            advanceTimeBy(MINUTE_MS)
            assertEquals("homed on public-1 there is nothing to tell", emptyList<Pair<String, Long>>(), tries)

            journal.home.value = P2
            runCurrent()
            assertEquals(listOf(PEER to MINUTE_MS), tries)

            advanceTimeBy(2 * ScopeConfigIssuer.SWEEP_INTERVAL_MS)
            assertEquals("told once", 1, tries.size)
        }

    @Test
    fun aSendThatSealedNothingIsTriedAgainWhenItsWaitEnds() =
        runTest {
            journal.home.value = P2
            sealable = false
            issuer().start(backgroundScope)
            advanceTimeBy(ScopeConfigIssuer.RETRY_MS)
            assertEquals(listOf(PEER to 0L), tries)
            runCurrent()
            assertEquals(listOf(PEER to 0L, PEER to ScopeConfigIssuer.RETRY_MS), tries)
        }

    @Test
    fun aMovedRootEndsTheWaitEarly() =
        runTest {
            journal.home.value = P2
            sealable = false
            issuer().start(backgroundScope)
            advanceTimeBy(MINUTE_MS)
            assertEquals(listOf(PEER to 0L), tries)

            sealable = true
            roots.emit(PEER)
            runCurrent()
            assertEquals(listOf(PEER to 0L, PEER to MINUTE_MS), tries)
        }

    @Test
    fun aGroupCreatedWhileItRunsIsToldAndOneCreatedWhileItWasStoppedIsNot() =
        runTest {
            journal.home.value = P2
            peers = emptySet()
            val issuer = issuer()
            issuer.start(backgroundScope)
            runCurrent()
            groups.value += IssuerGroup("while-running", setOf(ME, PEER), ME)
            runCurrent()
            assertEquals(listOf("while-running"), tries.map { it.first })

            issuer.stop()
            groups.value += IssuerGroup("while-stopped", setOf(ME, PEER), ME)
            runCurrent()
            issuer.start(backgroundScope)
            runCurrent()
            assertEquals("a start takes what it finds as known", listOf("while-running"), tries.map { it.first })

            groups.value += IssuerGroup("running-again", setOf(ME, PEER), ME)
            runCurrent()
            assertEquals(listOf("while-running", "running-again"), tries.map { it.first })
        }

    @Test
    fun aSecondStartRunsNoSecondLoopAndAStoppedOneTellsNobody() =
        runTest {
            val issuer = issuer()
            issuer.start(backgroundScope)
            issuer.start(backgroundScope)
            runCurrent()
            assertEquals("one loop listens for roots", 1, roots.subscriptionCount.value)

            issuer.stop()
            runCurrent()
            assertEquals(0, roots.subscriptionCount.value)
            journal.home.value = P2
            advanceTimeBy(2 * ScopeConfigIssuer.SWEEP_INTERVAL_MS)
            assertEquals(emptyList<Pair<String, Long>>(), tries)
        }

    private companion object {
        const val ME = "aaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val PEER = "bbbbbbbbbbbbbbbbbbbbbbbbbb"
        const val P2 = "public-2.spool.getknit.app"

        // 2026-10-23T12:00Z.
        const val START = 1_792_756_800_000L
        const val MINUTE_MS = 60_000L
    }
}
