package app.getknit.knit.call

import app.getknit.knit.call.GroupCallAlerts.Notice
import org.junit.Assert.assertEquals
import org.junit.Test

/** [GroupCallAlerts]: one heads-up per group call, never for one this phone was in, sound at most once a floor. */
class GroupCallAlertsTest {
    private var now = 1_000L
    private val alerts = GroupCallAlerts()

    private fun offer(
        sid: String,
        group: String = "g1",
    ) = GroupCallOffer(group, sid, setOf("bob"))

    private fun update(
        vararg offers: GroupCallOffer,
        session: GroupCallState? = null,
        silenced: Set<String> = emptySet(),
    ) = alerts.update(offers.associateBy { it.groupId }, session, { it in silenced }, now)

    @Test
    fun aCallOfferedIsAnnouncedOnceAndTakenDownWhenItEnds() {
        assertEquals(listOf(Notice.Post(offer("s1"), alert = true)), update(offer("s1")))
        assertEquals(emptyList<Notice>(), update(offer("s1")))
        assertEquals(listOf(Notice.Clear("g1")), update())
        assertEquals(emptyList<Notice>(), update())
    }

    @Test
    fun aSessionThisPhoneJoinedIsNeverAnnouncedEvenOnceItLeft() {
        update(offer("s1"))
        val joined = GroupCallState(id = "s1", groupId = "g1", members = listOf("bob"), joinedAt = now)
        assertEquals(listOf(Notice.Clear("g1")), update(session = joined))
        // Left, and the call goes on without us: no news.
        assertEquals(emptyList<Notice>(), update(offer("s1")))
        // Another group's call is announced meanwhile.
        assertEquals(listOf(Notice.Post(offer("s9", group = "g2"), alert = true)), update(offer("s1"), offer("s9", group = "g2")))
    }

    @Test
    fun aMutedGroupsCallIsNeitherPostedNorLeftUp() {
        assertEquals(emptyList<Notice>(), update(offer("s1"), silenced = setOf("g1")))
        assertEquals(listOf(Notice.Post(offer("s1"), alert = true)), update(offer("s1")))
        assertEquals(listOf(Notice.Clear("g1")), update(offer("s1"), silenced = setOf("g1")))
    }

    @Test
    fun aGroupSoundsAtMostOncePerFloorWhateverItsSessionIds() {
        assertEquals(listOf(Notice.Post(offer("s1"), alert = true)), update(offer("s1")))
        // A member grinding fresh ids, or starting call after call, replaces the heads-up silently.
        now += GroupCallAlerts.ALERT_FLOOR_MS - 1
        assertEquals(listOf(Notice.Post(offer("s2"), alert = false)), update(offer("s2")))
        update()
        assertEquals(listOf(Notice.Post(offer("s3"), alert = false)), update(offer("s3")))
        now += 1
        assertEquals(listOf(Notice.Post(offer("s4"), alert = true)), update(offer("s4")))
    }
}
