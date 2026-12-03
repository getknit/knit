package app.getknit.knit.call

import app.getknit.knit.call.TalkQueue.Step
import app.getknit.knit.ui.call.TalkSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A group session's one numbering of its speakers' bursts ([SpeakerBursts]), and its play order through a [TalkQueue]. */
class SpeakerBurstsTest {
    @Test
    fun burstsAreNumberedInTheOrderEachBeganToArrive() {
        val bursts = SpeakerBursts()
        assertEquals(0, bursts.number("bob", 4, at = 0))
        assertEquals(1, bursts.number("carol", 0, at = 10))
        // A later chunk of a numbered burst keeps its number.
        assertEquals(0, bursts.number("bob", 4, at = 20))
        assertEquals(2, bursts.number("bob", 5, at = 30))
        assertEquals("bob", bursts.speakerOf(0))
        assertEquals("carol", bursts.speakerOf(1))
        assertNull(bursts.speakerOf(3))
    }

    @Test
    fun aSpeakersBurstBehindOneAlreadyNumberedIsLateUnlessTheyWereQuietLongEnough() {
        val bursts = SpeakerBursts(restartMs = 1_000)
        bursts.number("bob", 4, at = 0)
        bursts.number("bob", 5, at = 100)
        assertNull(bursts.number("bob", 3, at = 200))
        // A phone that left and joined again counts from 0: late until the window from Bob's last burst numbered runs
        // out, however many late chunks come meanwhile.
        assertNull(bursts.number("bob", 0, at = 1_099))
        assertEquals(2, bursts.number("bob", 0, at = 1_150))
        assertEquals(3, bursts.number("bob", 1, at = 1_300))
    }

    @Test
    fun aSpeakerWhoJoinedAgainIsNumberedAfreshUnderItsNewKeyAtOnce() {
        // #378: Bob's bursts 0-5 under his first key, then he leaves and joins the session again 50 ms later, mints a
        // new key and counts from 0. Each new burst is a new one at once, never his old burst of the same number.
        val bursts = SpeakerBursts()
        val old = (0..5).map { bursts.number("bob", it, at = it * 10L, kid = 1) }
        val fresh = (0..5).map { bursts.number("bob", it, at = 100L + it * 10, kid = 2) }
        assertTrue(fresh.all { it != null })
        assertTrue(fresh.none { it in old })
        assertEquals((6..11).toList(), fresh)
        // A later chunk of a new burst keeps its new number.
        assertEquals(fresh[0], bursts.number("bob", 0, at = 200, kid = 2))
    }

    @Test
    fun aLateChunkUnderASpeakersEarlierKeyKeepsItsBurstsNumber() {
        val bursts = SpeakerBursts()
        val old3 = bursts.number("bob", 3, at = 0, kid = 1)
        bursts.number("bob", 4, at = 10, kid = 1)
        bursts.number("bob", 0, at = 100, kid = 2)
        // Burst 3 under the old key, still in flight, lands on its old number, not as a new burst.
        assertEquals(old3, bursts.number("bob", 3, at = 110, kid = 1))
        // Under the old key, a burst never numbered and behind its newest is still late.
        assertNull(bursts.number("bob", 2, at = 120, kid = 1))
    }

    @Test
    fun onlyASpeakersNewestKeysAreRemembered() {
        val bursts = SpeakerBursts(kids = 2)
        val first = bursts.number("bob", 0, at = 0, kid = 1)!!
        bursts.number("bob", 0, at = 10, kid = 2)
        bursts.number("bob", 0, at = 20, kid = 3)
        // The first key's bursts are forgotten with it; the two newest keys' are kept.
        assertNull(bursts.speakerOf(first))
        assertEquals("bob", bursts.speakerOf(first + 1))
        assertEquals("bob", bursts.speakerOf(first + 2))
    }

    @Test
    fun onlyTheLatestBurstsAreRemembered() {
        val bursts = SpeakerBursts(keep = 2)
        bursts.number("bob", 0, at = 0)
        bursts.number("bob", 1, at = 1)
        bursts.number("bob", 2, at = 2)
        assertNull(bursts.speakerOf(0))
        assertEquals("bob", bursts.speakerOf(2))
        // Forgotten, and behind the speaker's newest: still late, never played again as new.
        assertNull(bursts.number("bob", 0, at = 3))
    }

    @Test
    fun aMemberOpeningBurstAfterBurstForgetsOnlyItsOwnNeverAnothersPlayingOne() {
        val bursts = SpeakerBursts(keep = 4)
        val bobs = bursts.number("bob", 4, at = 0)
        // Mallory floods one fresh burst number after another while Bob's burst plays.
        repeat(64) { bursts.number("mallory", it, at = 1L + it) }
        // Bob's next chunk is still his playing burst, and still his.
        assertEquals(bobs, bursts.number("bob", 4, at = 100))
        assertEquals("bob", bursts.speakerOf(bobs!!))
    }

    @Test
    fun twoSpeakersInterleavedPlayOneAfterTheOtherInArrivalOrder() {
        val bursts = SpeakerBursts()
        val queue = TalkQueue()

        fun offer(
            speaker: String,
            b: Int,
            q: Int,
            e: Boolean,
            at: Long,
        ) {
            val local = bursts.number(speaker, b, at) ?: error("burst $b of $speaker taken as late")
            queue.offer(TalkChunk(local, q, byteArrayOf(q.toByte()), e), at)
        }
        // Bob began first; Carol's chunks land between his.
        offer("bob", 7, 0, e = false, at = 0)
        offer("carol", 2, 0, e = false, at = 10)
        offer("bob", 7, 1, e = true, at = 20)
        offer("carol", 2, 1, e = true, at = 30)
        val played = mutableListOf<String>()
        while (true) {
            val step = queue.poll(40) as? Step.Play ?: break
            played += "${bursts.speakerOf(step.burst)}:${step.audio[0]}"
        }
        assertEquals(listOf("bob:0", "bob:1", "carol:0", "carol:1"), played)
    }

    @Test
    fun aGroupSessionNumbersAChunkUnderTheTalkKeyItCameUnder() {
        // The walkie's own step (#378): one speaker's burst 0 under two keys is two bursts, never the first played again.
        val session = TalkSession("s", listOf("bob"), group = "g")
        val numbering = SpeakerBursts()

        fun chunk(kid: Int) = TalkIn("s", TalkChunk(b = 0, q = 0, a = byteArrayOf(1)), at = 0, speaker = "bob", kid = kid)
        val first = session.numbered(chunk(kid = 1), numbering)!!
        val again = session.numbered(chunk(kid = 2), numbering)!!
        assertTrue(first.b != again.b)
    }
}
