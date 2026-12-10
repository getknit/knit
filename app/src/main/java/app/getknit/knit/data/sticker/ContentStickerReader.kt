package app.getknit.knit.data.sticker

import android.content.ContentResolver
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException

/**
 * Reads a sticker from the `content://` URI a request named, with the grant the caller gave, never more than the bound.
 * The request's shape was checked first (`StickerPackContract.parse` with `OutsideUris`), so the URI is on another app's
 * provider and is read with that provider's permissions. A provider that throws, answers nothing or runs past the bound
 * is a refusal, never a crash.
 */
class ContentStickerReader(
    private val resolver: ContentResolver,
    private val timeoutMs: Long = StickerPackContract.READ_TIMEOUT_MS,
) : StickerSourceReader {
    /**
     * The read runs detached and is awaited for at most [timeoutMs]. A provider's open and read are binder and pipe
     * calls into another app, and a coroutine's cancellation interrupts neither. So the import stops waiting and answers
     * [StickerSourceRead.Unreadable]. However the wait ends (an answer, the timeout, or the import itself cancelled by
     * Back or its deadline), it then lets the read go: the stream, once open, is closed, which on Android wakes a thread
     * blocked reading it (the stream's `ParcelFileDescriptor` closes its descriptor through libcore, which signals every
     * thread blocked on it), and a read that opens it later closes it unread. [Held] closes it exactly once, whichever
     * side gets there first. Until the provider lets go, a stuck open or read holds one of [READ_THREADS] threads of its own,
     * never one of the IO pool the database and the mesh share.
     */
    override suspend fun read(
        uri: String,
        max: Int,
    ): StickerSourceRead {
        val held = Held()
        val read = detached.async { readBounded(uri, max, held) }
        try {
            return withTimeoutOrNull(timeoutMs) { read.await() } ?: StickerSourceRead.Unreadable
        } finally {
            read.cancel()
            held.release()
        }
    }

    private fun readBounded(
        uri: String,
        max: Int,
        held: Held,
    ): StickerSourceRead =
        runCatching {
            val input = resolver.openInputStream(uri.toUri()) ?: return@runCatching null
            if (!held.hold(input)) return@runCatching null
            try {
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > max) return@runCatching StickerSourceRead.TooLarge
                }
                StickerSourceRead.Bytes(out.toByteArray())
            } finally {
                held.release()
            }
        }.getOrNull() ?: StickerSourceRead.Unreadable

    /**
     * What one read holds from the provider, and the one place it is closed. The read releases it when it is done; the
     * wait releases it when it gives up, which wakes a read still blocked on it. Whichever comes second finds nothing to
     * close: two threads closing one descriptor at once could each close its number, and the second would shut whatever
     * this process had just reused it for. A read that opens its stream after the wait gave up closes it unread.
     */
    private class Held {
        private var stream: Closeable? = null
        private var released = false

        /** Keeps [opened] for [release]; false, with it closed, when the wait has already given up. */
        @Synchronized
        fun hold(opened: Closeable): Boolean {
            if (released) {
                closeQuietly(opened)
                return false
            }
            stream = opened
            return true
        }

        /** Closes the stream if this is the first release; a later one is a no-op. */
        @Synchronized
        fun release() {
            released = true
            stream?.let(::closeQuietly)
            stream = null
        }
    }

    private companion object {
        const val BUFFER = 16 * 1024

        /** Closes a provider's stream we are letting go of; one that fails to close has nothing more to give. */
        fun closeQuietly(stream: Closeable) {
            try {
                stream.close()
            } catch (_: IOException) {
                // already broken: nothing to release
            }
        }

        /** Reads at once, across every import: what a stuck provider can hold until it lets go. */
        const val READ_THREADS = 2

        /**
         * Reads nobody awaits once they time out; their own scope, so no caller's scope waits on them either. A view of IO
         * limited to [READ_THREADS]: such a view is not counted against IO's own limit, so a stuck read never takes a
         * thread the database or the mesh would wait for.
         */
        val detached = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(READ_THREADS))
    }
}
