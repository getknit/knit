package app.getknit.knit.ptt

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.settings.PttPreferenceStore
import app.getknit.knit.data.settings.PttTarget
import app.getknit.knit.data.settings.PttTargetKind
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** GitHub #71: the chat menu's push-to-talk item, and the chat it sets. */
class PttPinsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** What the gate answers for every chat; a new answer is a change it reports. */
    private val answer = MutableStateFlow<PttPin>(PttPin.Dm(PEER))
    private val gate =
        mockk<PttPinGate> {
            coEvery { check(any()) } answers { answer.value }
            every { changes(any()) } returns answer.map { }
        }

    private fun TestScope.store() =
        PttPreferenceStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s.preferences_pb") })

    private suspend fun PttPreferenceStore.pair() = setDevice(PttDeviceRef("00:11:22:33:44:55", addressType = 0, profile = "hm10"))

    @Test
    fun nothingIsOfferedUntilAButtonIsChosen() =
        runTest {
            val store = store()
            val pins = PttPins(store, gate, backgroundScope)
            assertEquals(PttOffer.NONE, pins.offer(PEER).first())
            store.pair()
            assertEquals(PttOffer.USE, pins.offer(PEER).first())
        }

    @Test
    fun aRoomIsNeverOfferedNorPinned() =
        runTest {
            val store = store()
            store.pair()
            store.setTarget(PttTarget(PEER, PttTargetKind.DM))
            val pins = PttPins(store, gate, backgroundScope)
            for (room in listOf(Conversations.NEARBY, Conversations.MESHTASTIC, Conversations.COMMONS_PREFIX + "x")) {
                assertEquals(room, PttOffer.NONE, pins.offer(room).first())
                pins.use(room)
            }
            testScheduler.runCurrent()
            assertEquals(PttTarget(PEER, PttTargetKind.DM), store.target.first())
        }

    @Test
    fun usingAChatPinsItByItsKindAndStoppingLetsOnlyThatOneGo() =
        runTest {
            val store = store()
            store.pair()
            val pins = PttPins(store, gate, backgroundScope)
            val group = Conversations.groupIdFor(listOf("me", PEER))

            pins.use(PEER)
            assertEquals(PttTarget(PEER, PttTargetKind.DM), store.target.first { it != null })
            assertEquals(PttOffer.IN_USE, pins.offer(PEER).first())
            assertEquals(PttOffer.USE, pins.offer(group).first())

            pins.use(group)
            assertEquals(PttTarget(group, PttTargetKind.GROUP), store.target.first { it?.id == group })
            pins.stop(PEER)
            testScheduler.runCurrent()
            assertEquals("a chat chosen since stays", group, store.target.first()?.id)
            pins.stop(group)
            assertEquals(null, store.target.first { it == null })
        }

    /** The rule that would refuse the note is the one that hides the item: blocked, a request, a group left. */
    @Test
    fun aChatNoNoteMayGoToIsNotOfferedAndIsAgainOnceItMay() =
        runTest {
            val store = store()
            store.pair()
            val offer = PttPins(store, gate, backgroundScope).offer(PEER)
            for (refused in listOf(PttPin.Gone, PttPin.Unknown)) {
                answer.value = refused
                assertEquals("$refused", PttOffer.NONE, offer.first())
            }
            answer.value = PttPin.Dm(PEER)
            assertEquals(PttOffer.USE, offer.first())
        }

    private companion object {
        const val PEER = "peer"
    }
}
