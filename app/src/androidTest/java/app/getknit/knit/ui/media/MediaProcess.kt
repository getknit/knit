package app.getknit.knit.ui.media

import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import java.io.BufferedReader

/**
 * Freezes the platform's `mediaserver`, so that every call a `MediaPlayer` makes into it goes unanswered: the hang
 * behind the 2.14.0 ANR, made on purpose. Nothing gentler does it. A clip whose source stops answering leaves a
 * `release()` waiting on some runs and not on others.
 *
 * It takes root, so it is for an emulator with a rootable image (the managed devices are) and [assumeFreezable] skips
 * everywhere else. The freeze lasts as long as the root shell that made it: [close], or the death of the test process,
 * ends the shell, whose exit trap thaws the process. No later test can meet it frozen.
 */
internal class MediaProcess private constructor(
    private val input: ParcelFileDescriptor.AutoCloseOutputStream,
    private val output: BufferedReader,
) : AutoCloseable {
    private var frozen = true

    /** Thaws the process, and returns once it runs again. */
    override fun close() {
        if (!frozen) return
        frozen = false
        input.close()
        // Nothing more to read but the end, which comes once the trap has run.
        val _ = output.use { it.readText() }
    }

    companion object {
        /** Skips the calling test on a device whose media process cannot, or must not, be frozen. */
        fun assumeFreezable() {
            assumeTrue("freezes a system process, so only on an emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
            assumeTrue("a Play image gives no root shell", Build.TYPE != "user")
            assumeTrue("the shell's input needs API 31", Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        }

        /** Freezes the process, and returns once it has stopped. */
        fun freeze(): MediaProcess {
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            val (stdout, stdin) = automation.executeShellCommandRw("su 0 sh")
            val input = ParcelFileDescriptor.AutoCloseOutputStream(stdin)
            val output = ParcelFileDescriptor.AutoCloseInputStream(stdout).bufferedReader()
            val process = MediaProcess(input, output)
            input.write(FREEZE.toByteArray())
            input.flush()
            // T is a stopped process's state letter. Anything else is what went wrong, in the shell's own words.
            val answer = output.readLine()
            if (answer != FROZEN) process.close()
            assertEquals("freezing mediaserver", FROZEN, answer)
            return process
        }

        private const val FROZEN = "state=T"

        /** A stop lands a moment after `kill` returns, so the state is read until it has, for 5 s at most. */
        private val FREEZE =
            $$"""
            exec 2>&1
            pid=$(pidof mediaserver)
            [ -n "$pid" ] || { echo "no mediaserver"; exit 1; }
            trap "kill -CONT $pid" EXIT
            kill -STOP $pid
            i=0
            while s=$(cut -d ' ' -f 3 /proc/$pid/stat); [ "$s" != T ] && [ $i -lt 100 ]; do sleep 0.05; i=$((i+1)); done
            echo "state=$s"

            """.trimIndent()
    }
}
