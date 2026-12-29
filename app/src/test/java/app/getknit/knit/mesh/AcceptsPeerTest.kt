package app.getknit.knit.mesh

import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.message.Conversations
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [AcceptanceSnapshot.acceptsPeer], the quiet test's acceptance (ADR 2026-12.ajfq, #377), must stay equal to the intro
 * answer gate's acceptance half (ADR 2026-11.sc3w): one that accepted where the gate refuses would seal a tick, and the
 * seal opens the gate's sealed-before clause. `MeshManager`'s `mayAnswer` makes the gate's two acceptance reads through
 * [AcceptanceSnapshot.isAccepted] and [AcceptanceSnapshot.isAcceptedGroupMember], the same two [AcceptanceSnapshot.acceptsPeer]
 * makes, so the halves are one rule by construction. This table pins that rule: each row is judged by
 * [IntroSync.answerGate] with its group clause spelled out as sc3w states it (not blocked, nothing sealed before), over
 * the same snapshot and the same active groups, and both must give the row's expected answer.
 */
class AcceptsPeerTest {
    private val me = "me"
    private val peer = "peer"
    private val carol = "carol"
    private val pair = Conversations.groupIdFor(listOf(me, peer))
    private val trio = Conversations.groupIdFor(listOf(me, peer, carol))

    private class Row(
        val name: String,
        val expected: Boolean,
        val accepted: Set<String> = emptySet(),
        val verified: Set<String> = emptySet(),
        val authored: Set<String> = emptySet(),
        val senders: Map<String, List<String>> = emptyMap(),
        val groups: List<GroupEntity> = emptyList(),
    )

    private fun group(
        id: String,
        members: List<String>,
        left: Boolean = false,
    ) = GroupEntity(
        groupId = id,
        name = "",
        members = GroupMembersStore.encode(members),
        createdBy = members.last(),
        createdAt = 0L,
        left = left,
    )

    private val rows =
        listOf(
            Row("a stranger", expected = false),
            Row("the DM accepted", expected = true, accepted = setOf(peer)),
            // `SettingsStore.acceptFromCommons` writes the same accepted set, so a commons accept reads as this row.
            Row("a commons accept", expected = true, accepted = setOf(peer)),
            Row("verified", expected = true, verified = setOf(peer)),
            Row("written to", expected = true, authored = setOf(peer)),
            Row(
                "a co-member of a group accepted explicitly",
                expected = true,
                accepted = setOf(pair),
                groups = listOf(group(pair, listOf(me, peer))),
            ),
            Row(
                "a co-member of a group a known sender made accepted",
                expected = true,
                verified = setOf(carol),
                senders = mapOf(trio to listOf(carol)),
                groups = listOf(group(trio, listOf(me, peer, carol))),
            ),
            Row("a co-member of a request group", expected = false, groups = listOf(group(pair, listOf(me, peer)))),
            Row(
                "a co-member of a group we left, though accepted",
                expected = false,
                accepted = setOf(pair),
                groups = listOf(group(pair, listOf(me, peer), left = true)),
            ),
            Row(
                "an accepted group the peer is not in",
                expected = false,
                accepted = setOf(Conversations.groupIdFor(listOf(me, carol))),
                groups = listOf(group(Conversations.groupIdFor(listOf(me, carol)), listOf(me, carol))),
            ),
        )

    @Test
    fun acceptsPeerEqualsTheAnswerGatesAcceptanceHalfOnEveryRow() =
        runTest {
            for (row in rows) {
                // As `GroupRepository.active`: a left group is not among them.
                val active = suspend { row.groups.filter { !it.left } }

                fun snapshot() =
                    AcceptanceSnapshot({ row.accepted }, { row.verified }, { row.authored }, { id -> row.senders[id].orEmpty() })
                val quiet = snapshot().acceptsPeer(peer, active)
                // `MeshManager`'s `mayAnswer`, with the block and sealed-before clauses held false.
                val gateSnapshot = snapshot()
                val gate =
                    IntroSync.answerGate(
                        blocked = false,
                        sealedBefore = { false },
                        dmAccepted = { gateSnapshot.isAccepted(peer) },
                        acceptedGroupMember = {
                            active().any { peer in GroupMembersStore.decode(it.members) && gateSnapshot.isAccepted(it.groupId) }
                        },
                    )
                assertEquals("${row.name}: the gate", row.expected, gate)
                assertEquals("${row.name}: acceptsPeer equals the gate", gate, quiet)
            }
        }

    /**
     * [AcceptanceSnapshot.admitsSetExport], a set peer's export gate (the session-set contract §11, revision 113): every
     * row [acceptsPeer][AcceptanceSnapshot.acceptsPeer] accepts exports and no other, and `blockedNodeIds` holds back
     * even an accepted peer.
     */
    @Test
    fun theSetExportGateIsAcceptsPeerMinusItsSecondArgument() =
        runTest {
            for (row in rows) {
                val active = suspend { row.groups.filter { !it.left } }
                val snapshot = AcceptanceSnapshot({ row.accepted }, { row.verified }, { row.authored }, { id -> row.senders[id].orEmpty() })
                assertEquals(
                    row.name,
                    if (row.expected) setOf(peer) else emptySet<String>(),
                    snapshot.admitsSetExport(listOf(peer), emptySet(), active),
                )
                assertEquals("${row.name}, listed", emptySet<String>(), snapshot.admitsSetExport(listOf(peer), setOf(peer), active))
            }
        }
}
