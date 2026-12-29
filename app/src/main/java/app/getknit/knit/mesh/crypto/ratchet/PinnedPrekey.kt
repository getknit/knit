package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.data.peer.PeerEntity
import app.getknit.knit.mesh.crypto.b64d

/**
 * The signed prekey [peer]'s row pins, as a set seal reads it under the ratchet lock (the session-set contract §5,
 * revision 175: `RatchetSessions`' `pinnedPrekey`), or null with no id or no decodable pub. `MeshManager.ratchetPrekeyOf`
 * reads the same two columns before the lock.
 */
internal fun pinnedPrekeyOf(peer: PeerEntity): RatchetEngine.PeerPrekey? {
    val id = peer.prekeyId ?: return null
    val pub = peer.prekeyPub?.let { runCatching { b64d(it) }.getOrNull() } ?: return null
    return RatchetEngine.PeerPrekey(id = id, pub = pub)
}
