package app.getknit.knit.mesh.bluetooth

import app.getknit.knit.mesh.bluetooth.SlotShedPolicy.Choice
import app.getknit.knit.mesh.bluetooth.SlotShedPolicy.Held
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** [SlotShedPolicy]: which link goes for the push-to-talk button, and which never does (ADR 2026-12.9f2t). */
class SlotShedPolicyTest {
    private fun held(
        id: String,
        score: Double = -60.0,
        ageMs: Long = 60_000,
        busy: Boolean = false,
        spared: Boolean = false,
        doorbell: Boolean = false,
        elsewhere: Boolean = false,
    ) = Held(id, score, ageMs, busy, doorbell, elsewhere, spared)

    /** The id that goes, or the choice itself when none does. */
    private fun choose(vararg links: Held): Any = went(SlotShedPolicy.choose(links.toList()))

    private fun went(choice: Choice): Any = if (choice is Choice.Shed) choice.link.nodeId else choice

    @Test
    fun aPeerAnotherPlaneReachesGoesBeforeAWeakerOne() {
        assertEquals("aware", choose(held("aware", -50.0, elsewhere = true), held("weak", -95.0)))
    }

    @Test
    fun withNoneReachedElsewhereTheWeakestGoes() {
        assertEquals("weak", choose(held("near", -50.0), held("weak", -95.0)))
    }

    @Test
    fun aDoorbellLinkGoesOnlyWhenNothingElseMay() {
        val phone = held("iphone", -95.0, doorbell = true, elsewhere = true)
        assertEquals("near", choose(phone, held("near", -50.0)))
        assertEquals("iphone", choose(phone, held("caller", spared = true)))
        assertEquals("a young link is waited for first", Choice.Wait(5_000), choose(phone, held("young", ageMs = 15_000)))
    }

    @Test
    fun aSparedPeerABusyLinkAndAYoungOneNeverGo() {
        assertEquals(Choice.None, choose(held("caller", spared = true), held("photo", busy = true)))
        assertEquals("free", choose(held("caller", -99.0, spared = true), held("photo", -99.0, busy = true), held("free")))
        assertEquals("old", choose(held("young", -99.0, ageMs = 19_999), held("old", ageMs = 20_000)))
        assertEquals("the first to ripen", Choice.Wait(1), choose(held("a", ageMs = 0), held("b", ageMs = 19_999)))
    }

    @Test
    fun theLastLinkNeverGoes() {
        assertEquals(Choice.None, choose(held("only", -99.0, elsewhere = true)))
        assertEquals(Choice.None, choose())
    }

    @Test
    fun anAskIsAnsweredInOrderAndStopsAtTheFirstAnswer() =
        runTest {
            val steps = mutableListOf<String>()

            suspend fun answer(
                connecting: Boolean = false,
                orphansTried: Boolean = false,
                orphan: Boolean = false,
                spares: Set<String>? = setOf("caller"),
            ): Any {
                steps.clear()
                return went(
                    SlotShedPolicy.answer(
                        connecting,
                        orphansTried,
                        fromOrphans = { orphan.also { steps += "orphans" } },
                        spares = { spares.also { steps += "spares" } },
                        links = { listOf(held("caller", -99.0), held("weak", -90.0), held("near")).also { steps += "links" } },
                    ),
                )
            }
            assertEquals(Choice.None, answer(connecting = true))
            assertEquals("nothing is touched under a dial or a read", emptyList<String>(), steps)
            assertEquals("an orphan costs no link", Choice.None, answer(orphan = true))
            assertEquals(listOf("orphans"), steps)
            assertEquals("spares unread: none goes", Choice.None, answer(spares = null))
            assertEquals(listOf("orphans", "spares"), steps)
            assertEquals("the caller is weaker, and stays", "weak", answer())
            assertEquals(listOf("orphans", "spares", "links"), steps)
            assertEquals("weak", answer(orphansTried = true, orphan = true))
            assertEquals("orphans once per ask", listOf("spares", "links"), steps)
        }
}
