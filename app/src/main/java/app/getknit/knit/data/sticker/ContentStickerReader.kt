package app.getknit.knit.data.sticker

import android.content.ContentResolver
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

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
     * The read runs detached on [Dispatchers.IO] and is awaited for at most [timeoutMs]: a provider whose stream stalls
     * cannot be interrupted (a blocked pipe read ignores cancellation), so the import stops waiting and answers
     * [StickerSourceRead.Unreadable], and the stuck thread is left to the caller's provider to release. However the wait
     * ends (an answer, the timeout, or the import itself cancelled by Back or its deadline), the read is cancelled, so
     * one that unblocks later keeps nothing.
     */
    override suspend fun read(
        uri: String,
        max: Int,
    ): StickerSourceRead {
        val read = detached.async { readBounded(uri, max) }
        try {
            return withTimeoutOrNull(timeoutMs) { read.await() } ?: StickerSourceRead.Unreadable
        } finally {
            read.cancel()
        }
    }

    private fun readBounded(
        uri: String,
        max: Int,
    ): StickerSourceRead =
        runCatching {
            resolver.openInputStream(uri.toUri())?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > max) return@runCatching StickerSourceRead.TooLarge
                }
                StickerSourceRead.Bytes(out.toByteArray())
            }
        }.getOrNull() ?: StickerSourceRead.Unreadable

    private companion object {
        const val BUFFER = 16 * 1024

        /** Reads nobody awaits once they time out; their own scope, so no caller's scope waits on them either. */
        val detached = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
