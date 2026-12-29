package app.getknit.knit.mesh

import org.junit.Assert.assertEquals
import org.junit.Test

/** [KeepSetEntry.entered]: what waited on consent goes only for a peer the act just brought in (contract §8, revision 173). */
class KeepSetEntryTest {
    private fun entered(
        candidates: Set<String>,
        keptNow: Set<String> = candidates,
        blockedBefore: Set<String> = emptySet(),
        addedBefore: Set<String> = emptySet(),
        writtenTo: Set<String> = emptySet(),
        coMembersBefore: Set<String> = emptySet(),
    ) = KeepSetEntry.entered(candidates, keptNow, blockedBefore, addedBefore, writtenTo, coMembersBefore)

    @Test
    fun aPeerNowKeptEntersWhateverElseHeldIt() {
        assertEquals(setOf("p"), entered(setOf("p"), blockedBefore = setOf("p"), addedBefore = setOf("p"), writtenTo = setOf("p")))
    }

    @Test
    fun aStrangerStillOutsideDoesNotEnter() {
        assertEquals(emptySet<String>(), entered(setOf("p"), keptNow = emptySet(), blockedBefore = setOf("p")))
    }

    @Test
    fun anAcceptedRequestEnters() {
        assertEquals(setOf("p"), entered(setOf("p")))
    }

    @Test
    fun aPeerAlreadyKeptDoesNotEnterAgain() {
        assertEquals(emptySet<String>(), entered(setOf("p"), addedBefore = setOf("p")))
        assertEquals(emptySet<String>(), entered(setOf("p"), writtenTo = setOf("p")))
        assertEquals(emptySet<String>(), entered(setOf("p"), coMembersBefore = setOf("p")))
    }

    @Test
    fun aNewlyAcceptedGroupsCoMembersEnterOnlyIfOutsideBefore() {
        assertEquals(
            setOf("new"),
            entered(setOf("new", "contact", "other-group"), addedBefore = setOf("contact"), coMembersBefore = setOf("other-group")),
        )
    }
}
