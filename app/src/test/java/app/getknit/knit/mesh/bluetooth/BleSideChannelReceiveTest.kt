package app.getknit.knit.mesh.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import app.getknit.knit.mesh.BleSideDrop
import app.getknit.knit.mesh.MeshMetrics
import app.getknit.knit.mesh.link.FastFrameCodec
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.ReceiptContent
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale
import kotlin.random.Random

/**
 * The side channel's receive path ([BleSideChannel]'s `onScanResult` / `onFrameBytes`; ADR 2026-09.sjaa): a page is
 * deduped per advertiser address (the same page repeats on every advertising event of its dwell), a frame is deduped
 * whatever address or hop it came by, and nothing that does not decode into a frame ever reaches the listener. A
 * reassembled fragment set must be a complete tagged frame (the anti-recursion check the Wi-Fi Aware plane has).
 *
 * The scan is started through `applyScanTier` on a live channel, as the transport's loop does, and its callback is the
 * one the stack would call. Robolectric for the framework's real `ScanSettings` / `ScanFilter` builders; the adapter,
 * the scanner and every result are mocks (`ScanRecord.parseFromBytes` is hidden). Every call here is synchronous on the
 * test thread, as the stack's binder delivery is to the channel.
 */
@RunWith(RobolectricTestRunner::class)
class BleSideChannelReceiveTest {
    private var scanCallback: ScanCallback? = null

    private val leScanner =
        mockk<BluetoothLeScanner>(relaxed = true).also { s ->
            every { s.startScan(any<List<ScanFilter>>(), any<ScanSettings>(), any<ScanCallback>()) } answers {
                scanCallback = arg(2)
            }
        }

    private val adapter =
        mockk<BluetoothAdapter>(relaxed = true).also {
            every { it.isEnabled } returns true
            every { it.isLeExtendedAdvertisingSupported } returns true
            every { it.leMaximumAdvertisingDataLength } returns 1650
            every { it.bluetoothLeScanner } returns leScanner
        }

    private val context =
        mockk<Context>(relaxed = true).also { ctx ->
            val manager = mockk<BluetoothManager>(relaxed = true).also { every { it.adapter } returns adapter }
            every { ctx.applicationContext } returns ctx
            every { ctx.getSystemService(BluetoothManager::class.java) } returns manager
        }

    private val metrics = MeshMetrics()
    private val heard = mutableListOf<RelayEnvelope>()

    private val side =
        BleSideChannel(
            context,
            metrics,
            TestScope(StandardTestDispatcher()),
            log = {},
            now = { 1_000L },
            config = SideCarousel.Config(),
        )

    @Before
    fun setUp() {
        side.bind(
            object : BleSideChannel.Listener {
                override fun onFrame(
                    wire: WireEnvelope,
                    env: RelayEnvelope,
                ) {
                    heard += env
                }

                override fun onAvailabilityChanged() = Unit

                override fun onAdvertRefused() = Unit
            },
        )
        side.bringUp()
        assertTrue("the channel must be live for the scan to start", side.live)
        side.applyScanTier(SideScanPolicy.Tier.Balanced)
        assertEquals(SideScanPolicy.Tier.Balanced, side.scanTier)
        assertNotNull("the side scan registered a callback with the stack", scanCallback)
    }

    // --- Rig ---

    private fun hear(
        page: ByteArray,
        from: String = ADDRESS_A,
    ) {
        val record = mockk<ScanRecord>().also { every { it.getServiceData(BleConstants.SIDE_SERVICE_UUID) } returns page }
        val device = mockk<BluetoothDevice>().also { every { it.address } returns from }
        val result =
            mockk<ScanResult>().also {
                every { it.scanRecord } returns record
                every { it.device } returns device
            }
        checkNotNull(scanCallback).onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, result)
    }

    private fun bt() = metrics.snapshot().bluetooth

    private fun drops(reason: BleSideDrop): Long = bt().bleSideDropsByReason[reason] ?: 0L

    /** One small receipt as a wire frame; [id] makes it a distinct frame. */
    private fun frame(id: String = "AAAAAAAAAAAAAAAAAAAAAA"): Pair<WireEnvelope, RelayEnvelope> {
        val env =
            RelayEnvelope(
                type = FrameType.RECEIPT,
                id = id,
                senderId = "abcdefghijklmnopqrstuvwxy2",
                sentAt = 1_755_700_000_000L,
                payload = WireCodec.encodePayload(ReceiptContent(ackId = "BBBBBBBBBBBBBBBBBBBBBB")),
            )
        val wire = WireEnvelope(sig = Random(id.hashCode()).nextBytes(FastFrameCodec.SIG_BYTES), signed = WireCodec.encodeEnvelope(env))
        return wire to env
    }

    /** [id]'s frame as one `0x03` page. */
    private fun page(id: String = "AAAAAAAAAAAAAAAAAAAAAA"): ByteArray = checkNotNull(FastFrameCodec.encodeCompact(frame(id).first))

    /** [bytes] cut into two `0x04` parts under fragment id [fragId]. */
    private fun twoParts(
        bytes: ByteArray,
        fragId: Int,
    ): List<ByteArray> {
        val parts = checkNotNull(FastFrameCodec.fragment(bytes, bytes.size / 2 + FastFrameCodec.FRAG_HEADER_BYTES + 1, fragId))
        assertEquals("the rig cuts exactly two parts", 2, parts.size)
        return parts
    }

    // --- What never reaches the listener ---

    @Test
    fun aPageWithATagThisBuildDoesNotKnowCountsUnknownTagAndReachesNoOne() {
        hear(byteArrayOf(UNKNOWN_TAG, 0x01, 0x02, 0x03))
        assertEquals(1L, drops(BleSideDrop.UNKNOWN_TAG))
        assertEquals(0L, drops(BleSideDrop.DECODE_FAILED))
        // Control: the same scan, a real frame, is heard — so the silence above was the tag's, not a dead rig.
        hear(page(), from = ADDRESS_B)
        assertEquals("only the control frame reached the listener", listOf("AAAAAAAAAAAAAAAAAAAAAA"), heard.map { it.id })
    }

    @Test
    fun aMalformedFragmentCountsDecodeFailedAndReachesNoOne() {
        // A 0x04 with count 1: no fragment set has fewer than two parts, so parseFragment refuses it.
        hear(byteArrayOf(FastFrameCodec.TAG_FRAG, 0x00, 0x01, 0x01, 0x55, 0x55))
        assertEquals(1L, drops(BleSideDrop.DECODE_FAILED))
        assertEquals(0L, bt().bleSideReassembled)
        hear(page(), from = ADDRESS_B)
        assertEquals(listOf("AAAAAAAAAAAAAAAAAAAAAA"), heard.map { it.id })
    }

    @Test
    fun aFragmentSetThatAssemblesIntoNoTaggedFrameIsDroppedBeforeItCountsAsReassembled() {
        // The anti-recursion check: what two parts assemble into must start with a frame tag (0x03/0x05), never a
        // fragment of its own or anything else.
        val notAFrame = ByteArray(40) { (it + 1).toByte() }.also { it[0] = FastFrameCodec.TAG_FRAG }
        val parts = twoParts(notAFrame, fragId = 7)
        hear(parts[0], from = ADDRESS_A)
        hear(parts[1], from = ADDRESS_B) // each part airs on its own slot, so its own address
        assertEquals(1L, drops(BleSideDrop.DECODE_FAILED))
        assertEquals("a set that is not a frame never counts as reassembled", 0L, bt().bleSideReassembled)
        // Control: a real frame cut the same way does reassemble and reach the listener.
        val good = twoParts(page(), fragId = 8)
        hear(good[0], from = ADDRESS_A)
        hear(good[1], from = ADDRESS_B)
        assertEquals(1L, bt().bleSideReassembled)
        assertEquals(listOf("AAAAAAAAAAAAAAAAAAAAAA"), heard.map { it.id })
    }

    @Test
    fun aTaggedPageThatDoesNotDecodeCountsDecodeFailedAndReachesNoOne() {
        hear(GARBAGE_COMPACT)
        assertEquals(1L, drops(BleSideDrop.DECODE_FAILED))
        assertEquals(0L, bt().bleSideHeard)
        hear(page(), from = ADDRESS_B)
        assertEquals(1L, bt().bleSideHeard)
        assertEquals(listOf("AAAAAAAAAAAAAAAAAAAAAA"), heard.map { it.id })
    }

    // --- Dedupe ---

    @Test
    fun aPageRepeatedByTheSameAdvertiserIsDedupedNotDecodedAgain() {
        // A page that never decodes, so the frame-level window cannot be what drops the repeat: only lastPage can.
        hear(GARBAGE_COMPACT)
        hear(GARBAGE_COMPACT)
        assertEquals("decoded once", 1L, drops(BleSideDrop.DECODE_FAILED))
        assertEquals("the repeat was deduped by address", 1L, bt().bleSideDeduped)
        // Neighbour: the same page from another advertiser is a new page there, and is decoded.
        hear(GARBAGE_COMPACT, from = ADDRESS_B)
        assertEquals(2L, drops(BleSideDrop.DECODE_FAILED))
    }

    @Test
    fun aFrameHeardFromASecondAddressIsDedupedAndReachesTheListenerOnce() {
        // The same frame by another hop or slot: its page is new to that address, the frame is not.
        hear(page(), from = ADDRESS_A)
        hear(page(), from = ADDRESS_B)
        assertEquals(1L, bt().bleSideHeard)
        assertEquals(1L, bt().bleSideDeduped)
        assertEquals(listOf("AAAAAAAAAAAAAAAAAAAAAA"), heard.map { it.id })
        // Control: a different frame from the same address is heard.
        hear(page("CCCCCCCCCCCCCCCCCCCCCC"), from = ADDRESS_B)
        assertEquals(listOf("AAAAAAAAAAAAAAAAAAAAAA", "CCCCCCCCCCCCCCCCCCCCCC"), heard.map { it.id })
    }

    @Test
    fun theLastPageTableForgetsItsEldestAddressPastSixtyFourAdvertisers() {
        // LAST_PAGE_MAX (64) bounds an LRU of per-address page hashes, not a per-address cap: the 65th address evicts
        // the eldest, whose repeat is then processed again (decoded, here failing) rather than deduped.
        repeat(LAST_PAGE_MAX + 1) { hear(GARBAGE_COMPACT, from = address(it)) }
        assertEquals((LAST_PAGE_MAX + 1).toLong(), drops(BleSideDrop.DECODE_FAILED))
        hear(GARBAGE_COMPACT, from = address(0))
        assertEquals("the evicted address's repeat is decoded again", (LAST_PAGE_MAX + 2).toLong(), drops(BleSideDrop.DECODE_FAILED))
        assertEquals(0L, bt().bleSideDeduped)
    }

    @Test
    fun theLastPageTableStillHoldsItsEldestAddressAtSixtyFourAdvertisers() {
        // The neighbour of the eviction: 64 addresses fit, so the eldest's repeat is still deduped.
        repeat(LAST_PAGE_MAX) { hear(GARBAGE_COMPACT, from = address(it)) }
        hear(GARBAGE_COMPACT, from = address(0))
        assertEquals(LAST_PAGE_MAX.toLong(), drops(BleSideDrop.DECODE_FAILED))
        assertEquals(1L, bt().bleSideDeduped)
    }

    private companion object {
        const val ADDRESS_A = "5A:00:00:00:00:0A"
        const val ADDRESS_B = "5A:00:00:00:00:0B"
        const val UNKNOWN_TAG: Byte = 0x7F

        // BleSideChannel.LAST_PAGE_MAX (private): the contract this pins.
        const val LAST_PAGE_MAX = 64

        /** A 0x03 page too short to hold a frame: always DECODE_FAILED. */
        val GARBAGE_COMPACT = byteArrayOf(FastFrameCodec.TAG_COMPACT, 0x01)

        fun address(i: Int) = String.format(Locale.ROOT, "5A:00:00:00:%02X:%02X", i shr 8, i and 0xFF)
    }
}
