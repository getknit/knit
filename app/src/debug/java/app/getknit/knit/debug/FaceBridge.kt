package app.getknit.knit.debug

import android.content.Intent
import android.net.Uri
import app.getknit.knit.data.AvatarStore
import app.getknit.knit.data.MeshBlobStore
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.blob.BlobDao
import app.getknit.knit.identity.Identity
import app.getknit.knit.mesh.MeshManager
import app.getknit.knit.ui.util.computeAvatarCrop
import kotlinx.coroutines.delay
import org.json.JSONObject
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import java.io.File

/**
 * `…debug.FACE`: the photo the user gives a peer on this phone (ADR 2026-12.zffz) with no profile on screen, and the
 * probe that it never leaves the phone.
 *
 * - `state --es peer <nodeId>`: `local` (the user gave them a photo), `theirs` (they advertise one this phone holds),
 *   and for the local photo `inBlobs` (its hash is in `blobs`) and `servable` (the mesh would serve it to an asker); both
 *   must stay false. The hash itself only with `--ez reveal true`, for a trial that hands it to another phone's `ask`.
 * - `set --es peer <nodeId> --es path <file in app storage>`: the profile's Add photo with the picture centre-cropped,
 *   through the same decode and encode. `clear --es peer <nodeId>`: its Remove photo.
 * - `ask --es peer <holderId> --es hash <hash> [--ei waitMs <ms>]` (default 5 s, at most 8 s, inside a receiver's
 *   time): want the hash from the mesh naming the holder, as a tap would, and report `held` (the bytes reached this
 *   phone's `blobs`) when they land or the wait ends. `held --es hash <hash>` reads it again later, so a trial can wait
 *   longer than a broadcast may. Asking another phone for its local photo's hash must stay `held: false`; a hash that
 *   phone holds in `blobs` is the positive control.
 */
internal object FaceBridge : KoinComponent {
    private const val DEFAULT_WAIT_MS = 5_000

    // A receiver's goAsync allows about 10 s; the rest of a longer wait is `held` polled from the shell.
    private const val MAX_WAIT_MS = 8_000
    private const val POLL_MS = 500L

    @Suppress("ReturnCount") // a flat dispatch over the ops, each refusing its own missing extras
    suspend fun handle(intent: Intent): JSONObject {
        val op = intent.getStringExtra("op") ?: "state"
        if (op == "held") {
            val hash = intent.getStringExtra("hash") ?: return reply("error", "missing --es hash <hash>")
            return reply("ok", "held here?").put("held", get<BlobDao>().bytes(hash) != null)
        }
        val peer =
            intent.getStringExtra("peer")?.trim()?.takeIf { it.isNotEmpty() }
                ?: return reply("error", "missing --es peer <nodeId>")
        if (peer == get<Identity>().nodeId()) return reply("error", "that is this phone")
        val peers = get<PeerRepository>()
        return when (op) {
            "state" -> {
                state(peer, intent.getBooleanExtra("reveal", false))
            }

            "set" -> {
                set(peer, intent.getStringExtra("path") ?: return reply("error", "missing --es path <file>"))
            }

            "clear" -> {
                peers.clearLocalPhoto(peer)
                state(peer, reveal = false)
            }

            "ask" -> {
                ask(peer, intent.getStringExtra("hash") ?: return reply("error", "missing --es hash <hash>"), intent)
            }

            else -> {
                reply("error", "unknown op '$op' (state, set, clear, ask, held)")
            }
        }
    }

    private suspend fun state(
        peer: String,
        reveal: Boolean,
    ): JSONObject {
        val peers = get<PeerRepository>()
        val local = peers.localPhotoHash(peer)
        val theirs = peers.find(peer)?.avatarHash
        return reply("ok", "face of $peer").apply {
            put("local", local != null)
            put("theirs", theirs != null && get<BlobDao>().bytes(theirs) != null)
            if (local != null) {
                put("inBlobs", get<BlobDao>().bytes(local) != null)
                put("servable", get<MeshBlobStore>().servable(listOf(local)).isNotEmpty())
                put("bytes", peers.localPhotoBytes(local)?.size ?: 0)
                if (reveal) put("hash", local)
            }
        }
    }

    private suspend fun set(
        peer: String,
        path: String,
    ): JSONObject {
        val file = File(path)
        if (!file.canRead()) return reply("error", "can't read $path (stage it in the app's own storage)")
        val avatars = get<AvatarStore>()
        val source = avatars.loadForCrop(Uri.fromFile(file)) ?: return reply("error", "$path did not decode")
        val side = minOf(source.width, source.height).toFloat()
        val face = avatars.encodeLocalFace(source, computeAvatarCrop(source.width, source.height, side, 1f, 0f, 0f))
        get<PeerRepository>().setLocalPhoto(peer, face.hash, face.bytes)
        return state(peer, reveal = false)
    }

    private suspend fun ask(
        holder: String,
        hash: String,
        intent: Intent,
    ): JSONObject {
        val blobs = get<BlobDao>()
        if (blobs.bytes(hash) != null) return reply("error", "already held here: not a probe")
        val wait = intent.getIntExtra("waitMs", DEFAULT_WAIT_MS).coerceIn(0, MAX_WAIT_MS)
        get<MeshManager>().debugWantBlob(hash, holder)
        val start = System.currentTimeMillis()
        var held = false
        while (!held && System.currentTimeMillis() - start < wait) {
            delay(POLL_MS)
            held = blobs.bytes(hash) != null
        }
        return reply("ok", "asked $holder").apply {
            put("held", held)
            put("waitedMs", System.currentTimeMillis() - start)
        }
    }

    private fun reply(
        status: String,
        message: String,
    ) = JSONObject().put("status", status).put("message", message)
}
