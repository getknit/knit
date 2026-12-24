package app.getknit.knit.mesh.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.content.Context
import app.getknit.knit.mesh.MeshMetrics
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The side channel's scan and Android 10/11's location gate (GitHub #72, A1): `GattService` fixes a scan's location
 * verdict at `startScan` (android-11.0.0_r1 `GattService.java:2055`), so a side scan started while blocked stays deaf
 * until it is started again, up to its 25-minute periodic restart. Once the block lifts it is restarted, through the
 * shared 30 s start ration: a restart the ration refuses stays owed and is made on a later re-ask, never lost with the
 * edge. Robolectric for the framework's `ScanSettings` / `ScanFilter` builders; the adapter and the scanner are mocks.
 */
@RunWith(RobolectricTestRunner::class)
class BleSideScanBlockTest {
    private var clock = 100_000L
    private var starts = 0
    private var stops = 0
    private var duringStart: (() -> Unit)? = null

    private val scanner =
        mockk<BluetoothLeScanner>(relaxed = true).also { s ->
            every { s.startScan(any<List<ScanFilter>>(), any<ScanSettings>(), any<ScanCallback>()) } answers {
                starts++
                duringStart?.let { hook ->
                    duringStart = null
                    hook()
                }
            }
            every { s.stopScan(any<ScanCallback>()) } answers { stops++ }
        }

    private val adapter =
        mockk<BluetoothAdapter>(relaxed = true).also {
            every { it.isEnabled } returns true
            every { it.isLeExtendedAdvertisingSupported } returns true
            every { it.leMaximumAdvertisingDataLength } returns 1650
            every { it.bluetoothLeAdvertiser } returns mockk<BluetoothLeAdvertiser>(relaxed = true)
            every { it.bluetoothLeScanner } returns scanner
        }

    private val context =
        mockk<Context>(relaxed = true).also { ctx ->
            val manager = mockk<BluetoothManager>(relaxed = true).also { every { it.adapter } returns adapter }
            every { ctx.applicationContext } returns ctx
            every { ctx.getSystemService(BluetoothManager::class.java) } returns manager
        }

    private val lines = mutableListOf<String>()
    private val side =
        BleSideChannel(
            context,
            MeshMetrics(),
            TestScope(StandardTestDispatcher()),
            log = { lines += it },
            now = { clock },
            config = SideCarousel.Config(),
        )

    @Before
    fun setUp() {
        side.bringUp()
        assertTrue(side.live)
    }

    private fun tier(wanted: SideScanPolicy.Tier = SideScanPolicy.Tier.LowPower) = side.applyScanTier(wanted)

    @Test
    fun aScanStartedBlockedIsRestartedOnceUnblockedEvenWhenTheRationRefusesTheFirstTry() {
        side.setScanBlocked(true)
        tier()
        assertEquals("the scan still starts while blocked", 1, starts)
        clock += 10_000
        tier()
        assertEquals("still blocked: no restart", 1, starts)
        side.setScanBlocked(false)
        tier()
        assertEquals("10 s since the last start: the 30 s ration refuses it", 1, starts)
        clock += 10_000
        tier()
        assertEquals("still inside the ration", 1, starts)
        clock += 10_000
        tier()
        assertEquals("the owed restart is made at the ration's first opening", 2, starts)
        assertEquals("ble-side rx → LowPower (unblocked restart)", lines.last())
        assertTrue("the deaf scan was stopped first", stops >= 1)
        clock += 60_000
        tier()
        assertEquals("a scan started unblocked is not restarted again", 2, starts)
    }

    @Test
    fun aRunningScanThatABlockCaughtIsRestartedWhenItLifts() {
        tier()
        assertEquals(1, starts)
        clock += 40_000
        side.setScanBlocked(true)
        tier()
        assertEquals("blocked: nothing to gain from a restart yet", 1, starts)
        assertTrue(side.diag().contains("rxDeaf=true"))
        side.setScanBlocked(false)
        tier()
        assertEquals(2, starts)
        assertFalse(side.diag().contains("rxDeaf"))
    }

    @Test
    fun aBlockThatMovesWhileTheScanStartsLeavesItDeaf() {
        // The transport's word takes the block's own lock, never the channel's, so it lands while a start holds that.
        side.setScanBlocked(true)
        duringStart = { side.setScanBlocked(false) }
        tier()
        assertTrue("judged while the block stood: deaf, though it lifted during the start", side.diag().contains("rxDeaf=true"))
        clock += 30_000
        tier()
        assertEquals(2, starts)
        side.setScanBlocked(false)
        tier(SideScanPolicy.Tier.Off)
        duringStart = { side.setScanBlocked(true) }
        clock += 30_000
        tier()
        assertTrue("a block that came during the start marks it too", side.diag().contains("rxDeaf=true"))
    }

    @Test
    fun aStoppedScanOwesNothing() {
        side.setScanBlocked(true)
        tier()
        tier(SideScanPolicy.Tier.Off)
        side.setScanBlocked(false)
        clock += 40_000
        tier(SideScanPolicy.Tier.Off)
        assertEquals(1, starts)
        tier()
        assertEquals("a fresh start, not a restart", 2, starts)
        assertEquals("ble-side rx → LowPower", lines.last())
    }

    @Test
    fun thePolicyRestartsOnlyADeafScanWithNothingBlockingIt() {
        assertTrue(SideScanPolicy.restartsDeaf(deaf = true, blocked = false))
        assertFalse(SideScanPolicy.restartsDeaf(deaf = true, blocked = true))
        assertFalse(SideScanPolicy.restartsDeaf(deaf = false, blocked = false))
    }
}
