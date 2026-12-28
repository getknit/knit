package app.getknit.knit.fieldlog

import android.app.Application
import android.content.Context
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.message.DeliveryPlane
import app.getknit.knit.data.message.MessageDao
import app.getknit.knit.data.message.PlaneDelay
import app.getknit.knit.identity.Identity
import app.getknit.knit.mesh.MeshMetrics
import app.getknit.knit.mesh.power.PowerState
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.io.File

/**
 * The field log as the file a user hands over ([FieldLogExport]), over a real journal and the app's own FileProvider.
 * How the lines read is [FieldLogDocumentTest]'s, and what the latency queries pick is `MessageDaoTest`'s.
 */
@RunWith(AndroidJUnit4::class)
class FieldLogExportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val dao = mockk<MessageDao>()
    private val identity = mockk<Identity> { coEvery { nodeId() } returns ME }
    private val shared = File(context.cacheDir, FIELD_LOG_SHARE_DIR)

    private val log by lazy {
        FieldLog(
            journal = FieldJournal(tmp.root),
            metrics = MeshMetrics()::snapshot,
            power = flowOf(PowerState(interactive = true)),
            enabled = flowOf(true),
            versionCode = 31,
            clock = { NOW },
        )
    }

    private fun export(context: Context = this.context) = FieldLogExport(context, log, dao, identity, clock = { NOW })

    @Before
    fun setUp() {
        coEvery { dao.inboundDelays(ME, NOW - FieldJournal.KEEP_MS) } returns listOf(PlaneDelay(DeliveryPlane.Bluetooth.code, 700L))
        coEvery { dao.receiptDelays(ME, NOW - FieldJournal.KEEP_MS) } returns listOf(PlaneDelay(DeliveryPlane.LoRa.code, 9_000L))
        // FileProvider remembers its folders per process, and each Robolectric test has a cache folder of its own.
        // Attaching the provider again, as a new process does, makes it read them afresh.
        val authority = "${context.packageName}.fileprovider"
        Robolectric.buildContentProvider(FileProvider::class.java).create(context.packageManager.resolveContentProvider(authority, 0))
    }

    @Test
    fun theDocumentEndsOnBothLatencySummaries() =
        runTest {
            log.record(FieldEvent.MeshOff)

            val doc = export().render()

            val (inbound, ack) =
                doc.text
                    .trimEnd()
                    .lines()
                    .takeLast(2)
            assertTrue(doc.text, inbound.contains(""""e":"latency","dir":"IN","plane":"Bluetooth","n":1,"p50":700"""))
            assertTrue(doc.text, ack.contains(""""e":"latency","dir":"ACK","plane":"LoRa","n":1,"p50":9000"""))
            assertTrue(doc.text, doc.text.contains(""""e":"mesh_off""""))
        }

    @Test
    fun aLatencyQueryThatFailsCostsOnlyTheSummaries() =
        runTest {
            coEvery { dao.receiptDelays(any(), any()) } throws IllegalStateException("database closed")
            log.record(FieldEvent.MeshOff)

            val doc = export().render()

            assertTrue(doc.text, doc.text.contains(""""e":"mesh_off""""))
            assertFalse(doc.text, doc.text.contains(""""e":"latency""""))
        }

    @Test
    fun aStagedCopyIsTheOnlyOneThereAndItsUriOpensIt() =
        runTest {
            shared.mkdirs()
            File(shared, "knit-fieldlog-older.log").writeText("older")
            log.record(FieldEvent.MeshOff)

            val uri = checkNotNull(export().stage()) { "not staged" }

            val staged = shared.listFiles().orEmpty().single()
            assertEquals(staged.name, uri.lastPathSegment)
            assertEquals("${context.packageName}.fileprovider", uri.authority)
            val opened = checkNotNull(context.contentResolver.openInputStream(uri)).use { it.reader().readText() }
            assertTrue(opened, opened.contains(""""e":"mesh_off""""))
        }

    @Test
    fun aCopyThatCannotBeWrittenStagesNothing() =
        runTest {
            shared.parentFile!!.mkdirs()
            shared.writeText("a file where the folder goes")

            assertNull(export().stage())
        }

    /** `.github/workflows/needs-info.yml` looks for the stem, and GitHub refuses a `.jsonl` attachment. */
    @Test
    fun theFileIsNamedForTheBugForm() {
        val name = export().fileName()
        assertTrue(name, Regex("""knit-fieldlog-\d+\.\d+\.\d+.*-\d{8}-\d{4}\.log""").matches(name))
    }

    private companion object {
        const val ME = "me"
        const val NOW = 1_759_830_000_000L // 2025-10-07T09:40:00Z
    }
}
