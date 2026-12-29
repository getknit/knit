package app.getknit.knit.data.crypto

import android.content.Context
import android.util.Log
import java.io.File

/**
 * When this phone last deleted its database for a lost key (the session-set contract §3, revision 176): [DatabaseKey]
 * records the time here, outside the database it is about to delete, before it deletes anything. The loss keeps
 * `identity.key`, and with it option (d)'s record of the inits this phone answered. The first start after it reads this
 * mark before the transport (`MeshManager.markLostKeyIfPending`), marks that record's ids per peer as a restore marks
 * them, and only then [clear]s it. A crash anywhere between the delete and the marks' commit leaves the mark for the next
 * start, so the marks are never lost to one.
 *
 * One file under `noBackupFilesDir`, beside the wrap [KeystoreSecret.keepAside] keeps there: a backup never carries it,
 * so a restore can't bring back a loss from another phone. Written atomically ([writeBytesAtomically]). A second loss
 * before a start has read the first replaces it: the record then holds what was answered up to the later loss.
 */
class DatabaseLossMark(
    private val file: File,
) {
    /** Records a loss at [at] (this phone's clock), replacing any earlier one. Throws when the file can't be written. */
    @Synchronized
    fun record(at: Long) {
        file.parentFile?.mkdirs()
        file.writeBytesAtomically(at.toString().toByteArray())
    }

    /**
     * The last recorded loss's time, or null when none waits. A file that doesn't parse (no build writes one) reads as its
     * own modification time: a loss is still owed its marks, and the cutoff then counts from when it was written.
     */
    @Synchronized
    fun lostAt(): Long? {
        if (!file.exists()) return null
        return runCatching { file.readText().trim().toLongOrNull() }.getOrNull() ?: file.lastModified()
    }

    /** Clears the mark once its marks are written. A file that won't delete is logged, and the next start marks again. */
    @Synchronized
    fun clear() {
        if (file.exists() && !file.delete()) Log.w(TAG, "could not clear the database loss mark")
    }

    companion object {
        private const val TAG = "DatabaseLossMark"

        /** The mark's file name under `noBackupFilesDir`. */
        const val FILE = "knit.db.lost"

        /** The app's one mark, which [DatabaseKey] writes and the mesh's start reads. */
        fun of(context: Context): DatabaseLossMark = DatabaseLossMark(File(context.noBackupFilesDir, FILE))
    }
}
