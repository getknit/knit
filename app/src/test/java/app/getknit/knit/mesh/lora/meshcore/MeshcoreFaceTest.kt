package app.getknit.knit.mesh.lora.meshcore

import app.getknit.knit.mesh.TransportHealth
import app.getknit.knit.mesh.lora.BoardAddr
import app.getknit.knit.mesh.lora.BoardBattery
import app.getknit.knit.mesh.lora.BoardSetupState
import app.getknit.knit.mesh.lora.BoardState
import app.getknit.knit.mesh.lora.MeshcoreBoardFace
import app.getknit.knit.mesh.lora.RadioParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which board the radio screen's facts may come from ([meshcoreFaceOf]): the bound one, and nothing another one said. */
class MeshcoreFaceTest {
    private val boardKey = ByteArray(32) { (0xA0 + it).toByte() }

    private fun ready(
        dialled: String? = BOUND,
        name: String = MeshcoreNames.forKey(boardKey),
    ) = BoardState.Ready(
        own = BoardAddr.MeshCore(boardKey.copyOf(MeshcoreProto.PREFIX_BYTES)),
        payloadCap = MeshcoreProto.CHANNEL_DATA_CAP,
        radio = RadioParams(spreadFactor = 8, bandwidthHz = 62_500, codingRate = 5),
        channel = 1,
        detail =
            MeshcoreDetail(
                publicKey = boardKey,
                versionCode = 11,
                version = "v1.18.0\n",
                defaultScope = true,
                multiAcks = 1,
                clientRepeat = false,
                freqKhz = 869_525,
                contactCapacity = 100,
                slots = emptyList(),
                manualAdd = 1,
                dialled = dialled,
                advertName = name.encodeToByteArray(),
            ),
    )

    private fun face(
        bound: String? = BOUND,
        state: BoardState = ready(),
        view: MeshcoreSetupView? = MeshcoreSetupView(BOUND, BoardSetupState.SET_UP),
        lastShares: Pair<String, Boolean>? = BOUND to true,
    ) = meshcoreFaceOf(bound, state, BoardBattery(percent = null, voltage = 3.987f, powered = false), view, lastShares)

    @Test
    fun theReadyBoardOnTheBoundAddressShowsEverything() {
        val face = face()
        assertEquals("cleaned for one line", "v1.18.0", face.firmware)
        assertEquals(869_525L, face.freqKhz)
        assertEquals(listOf(8, 62_500, 5), listOf(face.spreadFactor, face.bandwidthHz, face.codingRate))
        assertEquals(true, face.defaultScope)
        assertEquals(3_987, face.batteryMv)
        assertEquals(true, face.sharesPosition)
        assertEquals(BoardSetupState.SET_UP, face.setup)
        assertEquals("Knit a0a1", face.handle?.text)
        assertEquals("Knit a0a1", face.defaultName)
        assertTrue(face.namedDefault)
        assertFalse(face.handleUnpostable)
    }

    /** A late Ready from the board the user has since replaced, and a Ready with nothing bound at all. */
    @Test
    fun aReadyBoardAtAnotherAddressShowsNoneOfItsFacts() {
        val setUp = MeshcoreBoardFace(sharesPosition = true, setup = BoardSetupState.SET_UP)
        assertEquals("the bound board's own record still shows", setUp, face(state = ready(dialled = OTHER)))
        assertEquals(MeshcoreBoardFace(), face(bound = null))
        assertEquals("nor when nothing says what it dialled", MeshcoreBoardFace(), face(bound = null, state = ready(dialled = null)))
    }

    @Test
    fun aBoardThatIsAwayKeepsItsSetupAndItsLastPositionFlag() {
        val away = BoardState.Down(TransportHealth.Unavailable, detail = Unit)
        assertEquals(MeshcoreBoardFace(sharesPosition = true, setup = BoardSetupState.SET_UP), face(state = away))
    }

    @Test
    fun aRecordOrAPositionFlagOfAnotherBoardIsNotThisOnes() {
        val face = face(view = MeshcoreSetupView(OTHER, BoardSetupState.SET_UP), lastShares = OTHER to true)
        assertEquals(BoardSetupState.UNKNOWN, face.setup)
        assertNull(face.sharesPosition)
        assertEquals("the board itself is still the bound one", "v1.18.0", face.firmware)

        val unread = face(view = null, lastShares = null)
        assertEquals(BoardSetupState.UNKNOWN, unread.setup)
        assertNull(unread.sharesPosition)
    }

    @Test
    fun aNameAnotherAppWroteIsShownAsItsOwnAndCheckedForPosting() {
        val renamed = face(state = ready(name = "Ana's node"))
        assertEquals("Ana's node", renamed.handle?.text)
        assertFalse(renamed.namedDefault)
        assertFalse(renamed.handleUnpostable)
        assertEquals("what the rename would go back to", "Knit a0a1", renamed.defaultName)

        assertTrue("it would split a post early", face(state = ready(name = "Ana: node")).handleUnpostable)
    }

    private companion object {
        const val BOUND = "AA:1"
        const val OTHER = "BB:2"
    }
}
