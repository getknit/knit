package app.getknit.knit.mesh.bluetooth

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothProfile
import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * [BleLinkTuner]'s loop end (its `finally`; ADR 2026-10.b8yf, #142 / #150): the client is let go with `disconnect()`
 * and `close()` apart, so a dead stack refusing the first still unregisters; a client that never attached is closed a
 * second time [SECOND_CLOSE_MS] later on the elapsed clock (Android 12 ignores a `close()` that beats
 * `onClientRegistered`), and a client that registers after the loop let go is let go again (`released`); a loop that
 * made no client at all says so through `onNeverRegistered` rather than `onEnded`, and only one of the two runs, so an
 * arm's slot is freed once and at once (#150); and every ask still queued completes, so a bridge `tune` never waits out
 * its own give-up.
 *
 * The tuner launches its loop on a hard-coded `Dispatchers.IO` (testing.md flake shape 10), so this is real-thread
 * code: every wait is on an effect the loop signals or on the loop's own end ([awaitLoopEnd]), under [AWAIT_MS] sized
 * for the one-vCPU runner, never a sleep. The elapsed clock moves only when read, [STEP_MS] per read (less than
 * [SECOND_CLOSE_MS], so the second close takes several reads), and a test can stop it.
 */
class BleLinkTunerEndTest {
    private val scope = CoroutineScope(SupervisorJob())
    private val context = mockk<Context>(relaxed = true)
    private val gatt = mockk<BluetoothGatt>(relaxed = true)

    // The elapsed clock: each read is [step] after the one before.
    private val elapsed = AtomicLong(1_000L)

    @Volatile
    private var step = STEP_MS

    private fun now(): Long = elapsed.addAndGet(step)

    private fun peek(): Long = elapsed.get()

    private val ended = CompletableDeferred<String>()
    private val endings = AtomicInteger()

    // Every `connectGatt` the tuner made: on a dead ACL that call would dial, and the loop's `runCatching` swallows a
    // throw, so a rig that throws there cannot catch a dial. Count it instead.
    private val dials = AtomicInteger()

    @After
    fun tearDown() {
        scope.cancel()
    }

    /** A device whose `connectGatt` answers [answer]: [gatt] reporting [state] at once, or null, or a throw. */
    @Suppress("DEPRECATION") // the overload BleLinkTuner calls
    private fun device(answer: (BluetoothGattCallback) -> BluetoothGatt?): BluetoothDevice =
        mockk<BluetoothDevice>(relaxed = true).also { d ->
            every { d.address } returns "5A:00:00:00:00:01"
            every { d.connectGatt(any(), any(), any(), any<Int>()) } answers {
                dials.incrementAndGet()
                answer(arg(2))
            }
        }

    private fun reporting(state: Int): (BluetoothGattCallback) -> BluetoothGatt? =
        { cb ->
            cb.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, state)
            gatt
        }

    private fun tuner(
        device: BluetoothDevice,
        isLive: () -> Boolean = { true },
        neverRegistered: Boolean = true,
    ) = BleLinkTuner(
        context = context,
        device = device,
        nodeId = "node",
        scope = scope,
        isLive = isLive,
        now = ::now,
        onEnded = { attached ->
            endings.incrementAndGet()
            ended.complete("ended attached=$attached")
        },
        onNeverRegistered =
            if (neverRegistered) {
                {
                    endings.incrementAndGet()
                    ended.complete("never registered")
                }
            } else {
                null
            },
        label = "bt acl arm",
    )

    /**
     * Waits until the tuner's coroutines on [scope] have ended: the loop, past both hooks, and a second close it
     * scheduled. `ended` completes inside the first hook, while the rest of the `finally` may still be running.
     */
    private fun awaitLoopEnd() =
        await("the loop's coroutines to end") {
            scope.coroutineContext.job.children
                .toList()
                .joinAll()
        }

    private fun <T> await(
        what: String,
        block: suspend () -> T,
    ): T =
        runBlocking {
            runCatching { withTimeout(AWAIT_MS) { block() } }.getOrElse { throw AssertionError("$what: not within ${AWAIT_MS}ms", it) }
        }

    // --- disconnect and close apart ---

    @Test
    fun aDisconnectTheStackRefusesStillUnregistersTheClient() {
        every { gatt.disconnect() } throws RuntimeException("DeadObjectException")
        val t = tuner(device(reporting(BluetoothProfile.STATE_CONNECTED)))
        t.start()
        t.finish(LinkTuneRequest(node = "node")) // asks nothing; the loop then ends through its finally
        assertEquals("ended attached=true", await("the loop's end") { ended.await() })
        verify(exactly = 1) { gatt.disconnect() }
        verify(exactly = 1) { gatt.close() }
    }

    // --- a client that never attached ---

    @Test
    fun aClientThatNeverAttachedIsClosedAgainOnceTheElapsedClockHasPassedTheWait() {
        val closedAt = mutableListOf<Long>()
        val secondClose = CompletableDeferred<Unit>()
        every { gatt.close() } answers {
            synchronized(closedAt) {
                closedAt += peek()
                if (closedAt.size == 2) secondClose.complete(Unit)
            }
        }
        // A client made but never attached: the loop cannot tell whether it registered, so it closes it again later.
        tuner(device(reporting(BluetoothProfile.STATE_DISCONNECTED)), neverRegistered = false).start()
        assertEquals("ended attached=false", await("the loop's end") { ended.await() })
        await("the second close") { secondClose.await() }
        verify(exactly = 2) { gatt.disconnect() }
        val (first, second) = synchronized(closedAt) { closedAt.toList() }
        // The wait's first read (its deadline) is one step past the first close, and its last read overshoots the
        // deadline by less than a step: the gap is SECOND_CLOSE_MS plus one to two steps, never less, never a minute.
        val waited = second - first - STEP_MS
        assertTrue(
            "the second close waits SECOND_CLOSE_MS on the elapsed clock: waited ${waited}ms (closes at $first, $second)",
            waited in SECOND_CLOSE_MS..SECOND_CLOSE_MS + STEP_MS,
        )
    }

    @Test
    fun aClientThatRegistersAfterTheLoopLetGoIsLetGoAgain() {
        // The b8yf race on Android 12: connectGatt returned a client, no callback came inside the attach window, the
        // loop let go — and the registration lands after, connecting to the link. Its connect must be let go at once.
        step = 0L // the elapsed clock stands still, so the scheduled second close cannot be what closes it
        var callback: BluetoothGattCallback? = null
        tuner(
            device { cb ->
                callback = cb
                gatt
            },
        ).start()
        assertEquals("ended attached=false", await("the loop's end, past the attach window") { ended.await() })
        verify(exactly = 1) { gatt.disconnect() }
        verify(exactly = 1) { gatt.close() }
        checkNotNull(callback).onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        verify(exactly = 2) { gatt.disconnect() }
        verify(exactly = 2) { gatt.close() }
    }

    // --- onNeverRegistered rather than onEnded ---

    @Test
    fun aLinkGoneBeforeTheDialMakesNoClientAndSaysNeverRegistered() {
        tuner(device { null }, isLive = { false }).start()
        assertEquals("never registered", await("the loop's end") { ended.await() })
        awaitLoopEnd()
        assertEquals("onEnded was not called as well", 1, endings.get())
        assertEquals("dialed a dead ACL: isLive is re-checked before connectGatt", 0, dials.get())
    }

    @Test
    fun aRefusedConnectGattMakesNoClientAndSaysNeverRegistered() {
        tuner(device { null }).start()
        assertEquals("never registered", await("the loop's end") { ended.await() })
        awaitLoopEnd()
        assertEquals("onEnded was not called as well", 1, endings.get())
        assertEquals("a live link is dialed, once", 1, dials.get())
    }

    @Test
    fun aClientMadeButNeverAttachedEndsThroughOnEndedNotNeverRegistered() {
        // The neighbour: a client exists, so a late registration can still hold its slot — not "never registered".
        tuner(device(reporting(BluetoothProfile.STATE_DISCONNECTED))).start()
        assertEquals("ended attached=false", await("the loop's end") { ended.await() })
        awaitLoopEnd() // past the second close too, a few elapsed reads away
        assertEquals("onNeverRegistered was not called as well", 1, endings.get())
    }

    @Test
    fun withNoNeverRegisteredHookTheLoopEndsThroughOnEnded() {
        tuner(device { null }, neverRegistered = false).start()
        assertEquals("ended attached=false", await("the loop's end") { ended.await() })
    }

    // --- queued asks ---

    @Test
    fun anAskQueuedBeforeTheLoopEndedCompletesWithoutItsOwnGiveUp() {
        val t = tuner(device { null }, isLive = { false })
        // Queued before the loop runs: the ask is in the channel when the finally drains it.
        val asked =
            scope.async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                t.tune(LinkTuneRequest(node = "node", read = true))
            }
        assertFalse("the ask waits on the loop", asked.isCompleted)
        t.start()
        // Under AWAIT_MS, half the tune's own 20 s give-up: only the drain can answer it this soon.
        val status = await("the queued ask") { asked.await() }
        assertFalse("never attached", status.attached)
        assertEquals("never registered", await("the loop's end") { ended.await() })
        awaitLoopEnd()
        assertEquals("dialed a dead ACL: isLive is re-checked before connectGatt", 0, dials.get())
    }

    private companion object {
        // Under SECOND_CLOSE_MS, so the elapsed wait takes several reads. ElapsedWait looks every 2 s of real time, so
        // a second close costs about 3 s of real time here.
        const val STEP_MS = 2_000L

        // BleLinkTuner.SECOND_CLOSE_MS (private): the contract this pins.
        const val SECOND_CLOSE_MS = 5_000L

        // Sized for the one-vCPU runner, and under the tune's own 20 s give-up.
        const val AWAIT_MS = 10_000L
    }
}
