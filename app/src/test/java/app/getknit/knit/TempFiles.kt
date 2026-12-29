package app.getknit.knit

import org.junit.rules.ExternalResource
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The temp directories and files one test makes, deleted once it ends, passed or failed. A rig that made its own
 * with `Files.createTempDirectory` and never deleted them left hundreds of thousands in `/tmp` over two weeks.
 * Unlike [org.junit.rules.TemporaryFolder] it takes a prefix and hands out as many dirs of one name as a test asks
 * for (a rig builds a node per id, a test can build two rigs). Thread-safe: a node can be built on a test's
 * background scope.
 */
class TempFiles : ExternalResource() {
    private val made = ConcurrentLinkedQueue<File>()

    /** A fresh directory under the system temp dir, named from [prefix], deleted with its contents after the test. */
    fun dir(prefix: String): File = Files.createTempDirectory(prefix).toFile().also { made += it }

    /** A fresh empty file under the system temp dir, deleted after the test. */
    fun file(
        prefix: String,
        suffix: String,
    ): File = Files.createTempFile(prefix, suffix).toFile().also { made += it }

    override fun after() {
        generateSequence { made.poll() }.forEach { it.deleteRecursively() }
    }
}
