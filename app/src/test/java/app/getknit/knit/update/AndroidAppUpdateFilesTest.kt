package app.getknit.knit.update

import app.getknit.knit.mesh.protocol.AppPin
import app.getknit.knit.mesh.protocol.FrameId
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.security.MessageDigest

/**
 * The staging sink a peer update's bytes are written into (ADR 2026-11.29m7): the gate between what a contact sent
 * and what `UpdateInstaller` will ever hand the platform. Its check passes only bytes that hash to the offer's pin
 * **and** an archive the platform reads as a newer build of this package from this install's signers; a transfer id
 * already staged is never written over. The real [UpdateStaging] over a temporary directory; only this phone's own
 * build and the platform's archive parser are stood in for.
 */
class AndroidAppUpdateFilesTest {
    private val root = Files.createTempDirectory("update-files").toFile()
    private val staging = UpdateStaging(root) { NOW }
    private val build = mockk<AndroidAppBuild>()
    private val files = AndroidAppUpdateFiles(build, staging, updates = { error("the sink never asks the coordinator") }, ownPackage = OWN)

    private val bytes = ByteArray(4096) { (it * 31 + 7).toByte() }
    private val pin = AppPin(requestId = FrameId.new(), versionCode = NEWER, sha256 = sha256(bytes))

    init {
        coEvery { build.local() } returns LocalBuild(INSTALLED, canServe = false, canInstall = true)
        coEvery { build.signers() } returns setOf(SIGNER)
        every { build.inspect(any()) } returns ArchiveFacts(OWN, NEWER, NEWER_NAME, setOf(SIGNER))
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    /** The neighbour of every refusal below: the pinned bytes of the build asked for pass and stay staged. */
    @Test
    fun thePinnedBytesOfTheBuildAskedForPassAndStayStaged() =
        runTest {
            val id = FrameId.new()
            val sink = sinkFor(id)

            sink.stream().write(bytes)

            assertTrue("the pinned bytes of a newer build from our signer pass", sink.check())
            sink.commit()
            val staged = requireNotNull(staging.stagedApk(id)) { "a committed sink is installable" }
            assertArrayEquals(bytes, staged.readBytes())
        }

    /**
     * One byte off and the check fails, before the platform's archive parser ever reads the file: the parser is not
     * run over bytes nobody pinned.
     */
    @Test
    fun bytesThatDoNotHashToThePinFailBeforeTheParserReadsThem() =
        runTest {
            val sink = sinkFor(FrameId.new())
            val tampered = bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }

            sink.stream().write(tampered)

            assertFalse("bytes that do not hash to the pin must fail the check", sink.check())
            verify(exactly = 0) { build.inspect(any()) }
        }

    @Test
    fun anArchiveFromAnotherSignerFailsTheCheckDespiteItsPin() =
        runTest {
            every { build.inspect(any()) } returns ArchiveFacts(OWN, NEWER, NEWER_NAME, setOf("someone-else"))
            val sink = sinkFor(FrameId.new())

            sink.stream().write(bytes)

            assertFalse("a pinned archive signed by another key must fail the check", sink.check())
        }

    @Test
    fun anArchiveForAnotherPackageFailsTheCheckDespiteItsPin() =
        runTest {
            every { build.inspect(any()) } returns ArchiveFacts("com.example.other", NEWER, NEWER_NAME, setOf(SIGNER))
            val sink = sinkFor(FrameId.new())

            sink.stream().write(bytes)

            assertFalse(sink.check())
        }

    @Test
    fun anArchiveThePlatformCannotReadFailsTheCheck() =
        runTest {
            every { build.inspect(any()) } returns null
            val sink = sinkFor(FrameId.new())

            sink.stream().write(bytes)

            assertFalse(sink.check())
        }

    /** A transfer id is the sender's: one already staged here, checked or not, is never opened for writing again. */
    @Test
    fun aTransferIdAlreadyStagedIsNeverWrittenOver() =
        runTest {
            val id = FrameId.new()
            val earlier = checkNotNull(staging.incomingApk(id)).apply { parentFile!!.mkdirs() }
            earlier.writeBytes(byteArrayOf(1, 2, 3))

            assertNull("a second sink for a staged id must be refused", files.sink(id, pin, bytes.size.toLong()))
            assertArrayEquals("what was staged first is untouched", byteArrayOf(1, 2, 3), earlier.readBytes())
        }

    @Test
    fun aTransferIdThatIsNotCanonicalGetsNoSinkAndNoDirectory() =
        runTest {
            assertNull(files.sink("../outside", pin, bytes.size.toLong()))
            assertEquals("nothing was created under the staging root", 0, root.listFiles().orEmpty().size)
        }

    @Test
    fun noSinkWhileThisPhonesOwnBuildCannotBeRead() =
        runTest {
            coEvery { build.local() } returns null

            assertNull(files.sink(FrameId.new(), pin, bytes.size.toLong()))
            assertEquals("nothing was created under the staging root", 0, root.listFiles().orEmpty().size)
        }

    @Test
    fun discardRemovesEverythingTheSinkWrote() =
        runTest {
            val id = FrameId.new()
            val sink = sinkFor(id)
            sink.stream().write(bytes)

            sink.discard()

            assertNull(staging.stagedApk(id))
            assertFalse("the transfer's directory is gone", checkNotNull(staging.dirFor(id)).exists())
        }

    // The sink a pinned transfer the person asked for is given; every test of its check starts from one.
    private suspend fun sinkFor(id: String) = requireNotNull(files.sink(id, pin, bytes.size.toLong())) { "the transfer was refused a sink" }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val OWN = "app.getknit.knit"
        const val SIGNER = "c0ffee"
        const val INSTALLED_NAME = "2.13.0"
        const val NEWER_NAME = "2.14.0"
        val NEWER: Long = checkNotNull(VersionNames.codeOf(NEWER_NAME))
        val INSTALLED =
            AppBuild(
                versionCode = checkNotNull(VersionNames.codeOf(INSTALLED_NAME)),
                versionName = INSTALLED_NAME,
                certPin = 1L,
                size = 1L,
                minSdk = 29,
                slim = false,
            )

        fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    }
}
