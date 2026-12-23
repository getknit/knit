package app.getknit.knit.mesh.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * [CborItems] on its own: where an item ends, and that nothing malformed is given an end. [FrameTranscoderTest] drives
 * it through whole frames; these are the edges a frame does not reach. The encodings are RFC 8949's, written out by hand.
 */
class CborItemsTest {
    @Test
    fun everyArgumentWidthIsReadAndWrittenInItsShortestForm() {
        // RFC 8949 Appendix A, and the value on each side of every width change.
        val encodings =
            mapOf(
                0L to "00",
                23L to "17",
                24L to "1818",
                255L to "18ff",
                256L to "190100",
                65_535L to "19ffff",
                65_536L to "1a00010000",
                4_294_967_295L to "1affffffff",
                4_294_967_296L to "1b0000000100000000",
                1_000_000_000_000L to "1b000000e8d4a51000",
                Long.MAX_VALUE to "1b7fffffffffffffff",
            )
        encodings.forEach { (value, hex) ->
            val bytes = hex.hexToByteArray()
            val header = checkNotNull(CborItems.header(bytes, 0)) { "$hex did not parse" }
            assertEquals(hex, CborItems.MAJOR_UINT, header.major)
            assertEquals(hex, value, header.arg)
            assertEquals(hex, bytes.size, header.contentStart)
            val out = ByteArrayOutputStream()
            CborItems.writeHeader(out, CborItems.MAJOR_UINT, value)
            assertArrayEquals("$value", bytes, out.toByteArray())
        }
    }

    @Test
    fun anItemEndsAfterAllItHolds() {
        val items =
            listOf(
                "20", // -1
                "f5", // true
                "fb3ff199999999999a", // 1.1
                "40", // an empty byte string
                "4401020304",
                "6449455446", // "IETF"
                "80", // []
                "8301820203820405", // [1, [2, 3], [4, 5]]
                "a0", // {}
                "a26161016162820203", // {"a": 1, "b": [2, 3]}
                "c11a514b67b0", // a tagged epoch time
            )
        items.forEach { hex ->
            val item = hex.hexToByteArray()
            // Between other bytes, so the end is the item's own and not the buffer's.
            assertEquals(hex, 1 + item.size, CborItems.itemEnd(byteArrayOf(0) + item + byteArrayOf(0, 0), 1))
        }
    }

    @Test
    fun anItemCutShortAnywhereHasNoEnd() {
        val items =
            listOf(
                "1818",
                "190100",
                "1a00010000",
                "1b0000000100000000",
                "4401020304",
                "6449455446",
                "8301820203820405",
                "a26161016162820203",
            )
        items.forEach { hex ->
            val item = hex.hexToByteArray()
            assertEquals(hex, item.size, CborItems.itemEnd(item, 0))
            for (length in item.indices) {
                assertNull("$hex cut to $length bytes", CborItems.itemEnd(item.copyOf(length), 0))
            }
        }
    }

    @Test
    fun aPositionOutsideTheBytesHasNoHeader() {
        assertNull(CborItems.header(byteArrayOf(0), -1))
        assertNull(CborItems.header(byteArrayOf(0), 1))
    }

    @Test
    fun reservedAndIndefiniteFormsAreRefusedForEveryMajorType() {
        for (major in CborItems.MAJOR_UINT..CborItems.MAJOR_SIMPLE) {
            for (info in 28..31) {
                val bytes = byteArrayOf((major shl 5 or info).toByte()) + ByteArray(16)
                assertNull("major $major, info $info", CborItems.header(bytes, 0))
            }
        }
    }

    @Test
    fun containersNestToTheBoundAndNoDeeper() {
        // Arrays of one around an integer, and tags around it: a tag nests as a container does.
        for (wrapper in listOf(0x81, 0xC1)) {
            fun nested(depth: Int) = ByteArray(depth) { wrapper.toByte() } + 0x01
            assertEquals(CborItems.MAX_DEPTH + 1, CborItems.itemEnd(nested(CborItems.MAX_DEPTH), 0))
            assertNull(CborItems.itemEnd(nested(CborItems.MAX_DEPTH + 1), 0))
        }
    }

    /**
     * A length or count of 2^63 or more reads as a negative `Long`. A map's was doubled before it was checked, so 2^63
     * pairs became 0 and the header alone passed for a whole map, and 2^63 + 1 pairs passed for one.
     */
    @Test
    fun aLengthOrCountPastTheInputIsRefusedHoweverLarge() {
        val counts =
            listOf("0000000000000100", "4000000000000000", "7fffffffffffffff", "8000000000000000", "8000000000000001", "ffffffffffffffff")
        val filler = ByteArray(16) // sixteen zeros, each a whole item, so only the count can be at fault
        for (major in listOf(CborItems.MAJOR_BSTR, CborItems.MAJOR_TSTR, CborItems.MAJOR_ARRAY, CborItems.MAJOR_MAP)) {
            val head = byteArrayOf((major shl 5 or CborItems.INFO_EIGHT_BYTES).toByte())
            assertNotNull("major $major holding 2", CborItems.itemEnd(head + "0000000000000002".hexToByteArray() + filler, 0))
            counts.forEach { count ->
                assertNull("major $major holding 0x$count", CborItems.itemEnd(head + count.hexToByteArray() + filler, 0))
            }
        }
    }
}
