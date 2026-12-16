package app.getknit.knit.mesh.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * [BoardGatt.connect] closes the channel on every exit but the one [BoardGatt.Outcomes.keepsOpen] accepts (ADR
 * 2026-11.gsqu, Stage 3c): a connect left registered holds one of the stack's client slots (32 per device) and keeps
 * dialing — for a background dial until the board next comes into range, reconnecting a session nobody owns. The
 * channel's close is the kind's [BoardGatt.Link.close], which disconnects and unregisters apart, so a dead stack
 * refusing the disconnect still unregisters.
 *
 * Plain JVM: the device and its client are mocks, the connect wait (`awaitConnected`, a `withTimeoutOrNull` that
 * stretches) runs on virtual time, and a callback fired inside `connectGatt` is the stack answering at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BoardGattConnectTest {
    private val arbiter = BleConnectArbiter()

    private val adapter = mockk<BluetoothAdapter>(relaxed = true).also { every { it.isEnabled } returns true }

    private val context =
        mockk<Context>(relaxed = true).also { ctx ->
            val manager = mockk<BluetoothManager>(relaxed = true).also { every { it.adapter } returns adapter }
            every { ctx.applicationContext } returns ctx
            every { ctx.getSystemService(BluetoothManager::class.java) } returns manager
        }

    private val core = BoardGatt(context, arbiter, SPEC)

    private val gatt = mockk<BluetoothGatt>(relaxed = true)

    /** A device whose `connectGatt` hands back [gatt] and, when [state] is set, reports it at once. */
    @Suppress("DEPRECATION") // the overload BoardGatt.connect calls
    private fun device(
        state: Int? = null,
        status: Int = BluetoothGatt.GATT_SUCCESS,
    ): BluetoothDevice =
        mockk<BluetoothDevice>().also { d ->
            every { d.connectGatt(any(), any(), any(), any<Int>()) } answers {
                state?.let { s -> arg<BluetoothGattCallback>(2).onConnectionStateChange(gatt, status, s) }
                gatt
            }
        }

    /** The kind's channel: its close is the link's, as `MeshtasticGatt`'s and `MeshcoreGatt`'s are. */
    private class Channel(
        val link: BoardGatt.Link,
    ) : BoardGatt.Route {
        var closes = 0
        val reads = mutableListOf<Pair<UUID, List<Byte>>>()

        override fun onRead(
            characteristic: UUID,
            value: ByteArray,
        ) {
            reads += characteristic to value.toList()
        }

        override fun completesWrite(characteristic: UUID) = false

        override fun completesDescriptorWrite(descriptor: UUID) = false

        override fun completesRead(characteristic: UUID) = false

        override fun onNotified(
            characteristic: UUID,
            value: ByteArray,
        ) = Unit

        override fun onDisconnected(status: Int) = Unit

        override fun close() {
            closes++
            link.close()
        }
    }

    private object Words : BoardGatt.Outcomes<String> {
        override fun notStarted(answered: Boolean) = "not-started"

        override fun refused(status: Int) = "refused $status"

        override val timedOut = "timed-out"

        override val adapterOff = "adapter-off"

        override val droppedByStack = "dropped"

        override fun keepsOpen(result: String) = result == OPEN
    }

    private var channel: Channel? = null

    private fun TestScope.watch() = AclDropWatch({ testScheduler.currentTime }, awake = { testScheduler.currentTime })

    private suspend fun connect(
        device: BluetoothDevice,
        drops: AclDropWatch? = null,
        setup: suspend (Channel) -> String = { OPEN },
    ): String =
        core.connect(
            device = device,
            autoConnect = false,
            timeoutMs = TIMEOUT_MS,
            channel = { link -> Channel(link).also { channel = it } },
            outcomes = Words,
            drops = drops,
            setup = setup,
        )

    @Test
    fun aConnectThatTimesOutDisconnectsAndClosesTheClient() =
        runTest {
            assertEquals("timed-out", connect(device()))
            assertEquals("waited the whole window on virtual time", TIMEOUT_MS, testScheduler.currentTime)
            verify(exactly = 1) { gatt.disconnect() }
            verify(exactly = 1) { gatt.close() }
        }

    @Test
    fun aConnectCancelledMidWaitDisconnectsAndClosesTheClient() =
        runTest {
            val dial = launch { connect(device()) }
            runCurrent()
            // Barrier: the client exists and the wait is running, nothing closed yet.
            assertTrue("the dial is still waiting", dial.isActive)
            assertEquals("not closed while it waits", 0, checkNotNull(channel).closes)
            verify(exactly = 0) { gatt.close() }
            dial.cancel() // a stop() or a board swap inside the wait
            dial.join()
            assertEquals(1, checkNotNull(channel).closes)
            verify(exactly = 1) { gatt.disconnect() }
            verify(exactly = 1) { gatt.close() }
        }

    @Test
    fun aSetupThatThrowsDisconnectsAndClosesTheClient() =
        runTest {
            val thrown = runCatching { connect(device(BluetoothProfile.STATE_CONNECTED)) { error("setup blew up") } }.exceptionOrNull()
            assertTrue("the throw reaches the caller: $thrown", thrown is IllegalStateException)
            verify(exactly = 1) { gatt.disconnect() }
            verify(exactly = 1) { gatt.close() }
        }

    @Test
    fun aConnectRefusedByTheStackClosesTheClient() =
        runTest {
            assertEquals("refused 133", connect(device(BluetoothProfile.STATE_DISCONNECTED, status = 133)))
            verify(exactly = 1) { gatt.close() }
        }

    @Test
    fun aDisconnectTheDeadStackRefusesStillUnregistersTheClient() =
        runTest {
            every { gatt.disconnect() } throws RuntimeException("DeadObjectException")
            assertEquals("timed-out", connect(device()))
            verify(exactly = 1) { gatt.disconnect() }
            verify(exactly = 1) { gatt.close() }
        }

    @Test
    fun theOneExitTheKindKeepsOpenIsNotClosed() =
        runTest {
            var setupRan = false
            val result =
                connect(device(BluetoothProfile.STATE_CONNECTED)) {
                    setupRan = true
                    OPEN
                }
            // Positive control first: the link came up and setup ran to the result the kind keeps.
            assertTrue(setupRan)
            assertEquals(OPEN, result)
            assertEquals(0, checkNotNull(channel).closes)
            verify(exactly = 0) { gatt.disconnect() }
            verify(exactly = 0) { gatt.close() }
        }

    @Test
    fun aSetupResultTheKindDoesNotKeepClosesTheClient() =
        runTest {
            // The neighbour of the open exit: connected, but setup answered something the kind closes on.
            assertEquals("mtu too small", connect(device(BluetoothProfile.STATE_CONNECTED)) { "mtu too small" })
            verify(exactly = 1) { gatt.close() }
        }

    @Test
    fun aConnectReportedAfterTheLinkClosedIsLetGo() =
        runTest {
            val dial = launch { connect(device()) }
            runCurrent()
            val link = checkNotNull(channel).link
            dial.cancel() // a disarm or a stop inside the wait: the client is closed once
            dial.join()
            verify(exactly = 1) { gatt.close() }
            // Android 12: the close came before onClientRegistered and did nothing; the late registration connects.
            link.callback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            verify(exactly = 2) { gatt.disconnect() }
            verify(exactly = 2) { gatt.close() }
        }

    @Test
    fun aSuccessfulReadReachesTheRouteAndAFailedOneDoesNot() =
        runTest {
            val dial = launch { connect(device()) }
            runCurrent()
            val ch = checkNotNull(channel)
            val uuid = UUID.randomUUID()
            val characteristic = mockk<BluetoothGattCharacteristic>().also { every { it.uuid } returns uuid }
            val value = byteArrayOf(1, 0)
            ch.link.callback.onCharacteristicRead(gatt, characteristic, value, BluetoothGatt.GATT_SUCCESS)
            value[0] = 9 // the stack reusing its array must not reach what the route kept
            ch.link.callback.onCharacteristicRead(gatt, characteristic, byteArrayOf(7), 5)
            assertEquals(listOf(uuid to listOf<Byte>(1, 0)), ch.reads)
            dial.cancel()
        }

    @Test
    fun aRefusalWhoseEdgeTrailsItIsADrop() =
        runTest {
            val drops = watch()
            val dial = async { connect(device(BluetoothProfile.STATE_DISCONNECTED, status = 133), drops) }
            runCurrent()
            assertTrue("the verdict is held for the edge", dial.isActive)
            advanceTimeBy(27)
            drops.edge(up = false)
            assertEquals("dropped", dial.await())
            verify(exactly = 1) { gatt.close() }
        }

    @Test
    fun aRefusalWithNoEdgeStaysARefusal() =
        runTest {
            val drops = watch()
            assertEquals("refused 133", connect(device(BluetoothProfile.STATE_DISCONNECTED, status = 133), drops))
        }

    @Test
    fun aDropTheStackNeverReportedEndsTheWait() =
        runTest {
            val drops = watch()
            val dial = async { connect(device(), drops) }
            runCurrent()
            drops.edge(up = false)
            assertEquals("dropped", dial.await())
            assertEquals(AclDropWatch.GRACE_MS, testScheduler.currentTime)
            verify(exactly = 1) { gatt.close() }
        }

    @Test
    fun anEdgeFromAStackGoingDownIsTheAdapters() =
        runTest {
            val drops = watch()
            val dial = async { connect(device(), drops) }
            runCurrent()
            drops.edge(up = false)
            every { adapter.isEnabled } returns false // its broadcast has not come yet
            assertEquals("adapter-off", dial.await())
        }

    @Test
    fun aConnectInsideTheGraceIsALink() =
        runTest {
            val drops = watch()
            val dial = async { connect(device(), drops) }
            runCurrent()
            drops.edge(up = true)
            advanceTimeBy(AclDropWatch.GRACE_MS - 1)
            checkNotNull(channel).link.callback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            assertEquals(OPEN, dial.await())
        }

    @Test
    fun aClosedLinksTrailingDisconnectIsNotTheNextDialsDrop() =
        runTest {
            // The button's ordinary sleep: no edge up was heard, so only the connect says there was an ACL to come down.
            val drops = watch()
            assertEquals(OPEN, connect(device(BluetoothProfile.STATE_CONNECTED), drops))
            checkNotNull(channel).close()
            val next = launch { connect(device(), drops) }
            runCurrent()
            advanceTimeBy(535)
            assertEquals(AclDropWatch.Edge.SWALLOWED, drops.edge(up = false))
            advanceTimeBy(AclDropWatch.GRACE_MS + 1)
            assertTrue("the registration stands", next.isActive)
            next.cancel()
        }

    @Test
    fun aDisconnectHeardWhileTheLinkClosesIsItsOwn() =
        runTest {
            val drops = watch()
            assertEquals(OPEN, connect(device(BluetoothProfile.STATE_CONNECTED), drops))
            var heard: AclDropWatch.Edge? = null
            every { gatt.disconnect() } answers { heard = drops.edge(up = false) }
            checkNotNull(channel).close()
            assertEquals(AclDropWatch.Edge.SWALLOWED, heard)
        }

    @Test
    fun aHoldReleasedTwiceEndsOnlyItsOwnArbiterHold() {
        val first = core.hold(TAG)
        core.hold(TAG) // a second hold under the same tag, still live
        first.release()
        first.release() // idempotent: must not end the second hold
        assertTrue("the second hold still holds the arbiter", arbiter.busy.value)
        // Control: the arbiter does go idle once the last hold ends.
        arbiter.end(TAG)
        assertFalse(arbiter.busy.value)
    }

    private companion object {
        const val OPEN = "open"
        const val TAG = "test-dial"
        const val TIMEOUT_MS = 30_000L

        val SPEC =
            BoardGatt.Spec(
                tag = "BoardGattConnectTest",
                what = "test",
                requestMtu = 512,
                minMtu = 23,
                settleMs = 0,
                mtuRetryMs = 0,
                mtuAttempts = 1,
                mtuTimeoutMs = 1_000,
                discoverTimeoutMs = 1_000,
                stackThrew = -2,
            )
    }
}
