package app.getknit.knit.wear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.getknit.knit.wearstatus.MeshState
import app.getknit.knit.wearstatus.Plane
import app.getknit.knit.wearstatus.WearExtra
import app.getknit.knit.wearstatus.WearStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** The watch's record of readings: how a burst is merged, how far back it goes, and what a restart reads back. */
@RunWith(RobolectricTestRunner::class)
class StatusHistoryTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val file get() = File(context.filesDir, "status_history.v1")

    /** [StatusHistory] is one object for the process: forgetting that it loaded makes the next call read the file again. */
    private fun restart() {
        StatusHistory::class.java
            .getDeclaredField("loaded")
            .apply { isAccessible = true }
            .setBoolean(StatusHistory, false)
    }

    @Before
    fun setUp() {
        file.delete()
        restart()
    }

    @After
    fun tearDown() {
        file.delete()
        restart()
    }

    private fun record(
        atMs: Long,
        nearby: Int = 1,
        extra: WearExtra? = null,
    ) = StatusHistory.record(
        context,
        Snapshot(
            WearStatus(
                state = MeshState.Linked,
                nearby = nearby,
                ble = Plane.Live,
                nan = Plane.Absent,
                lora = Plane.Absent,
                spool = Plane.Absent,
                relayed = 7L,
                stampSec = atMs / 1_000,
                extra = extra,
            ),
            atMs,
        ),
    )

    private fun samples() = StatusHistory.samples(context).value

    @Test
    fun `a reading within half a minute of the last replaces it`() {
        record(NOW, nearby = 1)
        record(NOW + MERGE_MS - 1, nearby = 2)
        assertEquals(listOf(NOW + MERGE_MS - 1 to 2), samples().map { it.atMs to it.nearby })
        record(NOW + 2 * MERGE_MS - 1, nearby = 3)
        assertEquals(listOf(2, 3), samples().map { it.nearby })
    }

    @Test
    fun `readings are kept for thirty-six hours`() {
        record(NOW)
        record(NOW + MERGE_MS)
        record(NOW + KEEP_MS)
        assertEquals("the oldest is exactly that old", listOf(NOW + MERGE_MS, NOW + KEEP_MS), samples().map { it.atMs })
    }

    @Test
    fun `a restart reads back what was recorded`() {
        record(NOW, extra = WearExtra(carrying = 4, far = 2, links = emptyList()))
        record(NOW + MERGE_MS)
        val before = samples()
        assertEquals("a phone that does not say is not a phone that carries none", listOf(4, null), before.map { it.carrying })
        restart()
        assertEquals(before, samples())
        assertEquals(Sample(NOW, MeshState.Linked, nearby = 1, far = 2, relayed = 7L, carrying = 4), samples().first())
    }

    @Test
    fun `a line that cannot be read costs that reading alone`() {
        file.writeText(
            listOf(
                "${NOW + 60_000},Alone,0,0,9,-1",
                "",
                "$NOW,Linked,1",
                "$NOW,NoSuchState,1,0,5,-1",
                "soon,Linked,1,0,5,-1",
                "$NOW,Linked,1,0,5,3",
            ).joinToString("\n"),
        )
        assertEquals(
            "oldest first, whatever the file's order",
            listOf(
                Sample(NOW, MeshState.Linked, nearby = 1, far = 0, relayed = 5L, carrying = 3),
                Sample(NOW + 60_000, MeshState.Alone, nearby = 0, far = 0, relayed = 9L, carrying = null),
            ),
            samples(),
        )
    }

    @Test
    fun `with nothing recorded there is no history and no file`() {
        assertTrue(samples().isEmpty())
        assertTrue(!file.exists())
    }

    private companion object {
        const val NOW = 1_790_000_000_000L
        const val MERGE_MS = 30_000L
        const val KEEP_MS = 36 * 60 * 60_000L
    }
}
