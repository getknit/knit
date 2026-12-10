package app.getknit.knit.data.sticker

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

/**
 * A sticker pack another app handed Knit through the import (`docs/STICKER_PACKS.md`, ADR 2026-12.xhy9). Keyed by
 * [packKey], `<callerPackage>/<packId>`: the caller's package as Android named it, never as the request did, so one app
 * can never replace another's pack. [callerCertSha256] is the caller's current signing certificate at the last import
 * that kept the pack: an update must come from a certificate whose rotation history holds it, and each one moves it to
 * that update's current certificate, so a key the caller rotated away from cannot update the pack later. [callerLabel]
 * is that app's name as Android gave it at the last import, kept so Settings can say where a pack came from after the
 * app is gone.
 *
 * [title] and [publisher] are the caller's words, cleaned and bounded at import; the tray and Settings show them as the
 * pack's own. [addedAt] and [updatedAt] are this phone's wall clock.
 *
 * In the encrypted database, never in `blobs`: a blob is served to any peer that asks for it by hash, so a pack kept
 * there would answer whether this phone holds it. Carried in a backup with its items (`BackupTables.CARRIED`).
 */
@Entity(tableName = "sticker_packs")
data class StickerPackEntity(
    @PrimaryKey val packKey: String,
    val callerPackage: String,
    val callerCertSha256: String,
    val callerLabel: String,
    val packId: String,
    val version: Int,
    val title: String,
    val publisher: String,
    val addedAt: Long,
    val updatedAt: Long,
)

/**
 * One sticker of a [StickerPackEntity], [ord] its place in the pack. [bytes] are what Knit's sticker door made of what
 * the caller handed over (`AttachmentStore.stickerBytes`), so a send passes them through unchanged. [label] is what
 * TalkBack reads for it, the caller's words.
 *
 * Not a data class: generated equality on a [ByteArray] compares identities, which reads as a value and is not.
 */
@Entity(tableName = "sticker_pack_items", primaryKeys = ["packKey", "stickerId"])
class StickerPackItemEntity(
    val packKey: String,
    val stickerId: String,
    val ord: Int,
    val label: String,
    val mime: String,
    val animated: Boolean,
    val bytes: ByteArray,
)

/** A pack's row without its stickers, as the tray and Settings list it. */
data class StickerPackRow(
    val packKey: String,
    val callerPackage: String,
    val callerLabel: String,
    val packId: String,
    val version: Int,
    val title: String,
    val publisher: String,
)

/** A pack sticker without its bytes, as the tray draws it. */
data class StickerPackItemRow(
    val packKey: String,
    val stickerId: String,
    val label: String,
    val mime: String,
    val animated: Boolean,
)

/** Row-level reads and writes of the imported packs. Thin by rule: the repository holds the transaction. */
@Dao
interface StickerPackDao {
    /** Every pack held, in the order added; a same-millisecond tie is broken by key. */
    @Query(
        "SELECT packKey, callerPackage, callerLabel, packId, version, title, publisher FROM sticker_packs " +
            "ORDER BY addedAt, packKey",
    )
    fun observePacks(): Flow<List<StickerPackRow>>

    /** Every pack sticker without its bytes, each pack's in its own order. */
    @Query("SELECT packKey, stickerId, label, mime, animated FROM sticker_pack_items ORDER BY packKey, ord")
    fun observeItems(): Flow<List<StickerPackItemRow>>

    @Query("SELECT * FROM sticker_packs WHERE packKey = :packKey")
    suspend fun pack(packKey: String): StickerPackEntity?

    @Query("SELECT bytes FROM sticker_pack_items WHERE packKey = :packKey AND stickerId = :stickerId")
    suspend fun bytes(
        packKey: String,
        stickerId: String,
    ): ByteArray?

    @Query("SELECT mime FROM sticker_pack_items WHERE packKey = :packKey AND stickerId = :stickerId")
    suspend fun mime(
        packKey: String,
        stickerId: String,
    ): String?

    @Query("SELECT COUNT(*) FROM sticker_packs WHERE packKey != :except")
    suspend fun countExcept(except: String): Int

    /** The bytes every other pack keeps, for the import's quota. */
    @Query("SELECT COALESCE(SUM(LENGTH(bytes)), 0) FROM sticker_pack_items WHERE packKey != :except")
    suspend fun storedBytesExcept(except: String): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPack(pack: StickerPackEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertItems(items: List<StickerPackItemEntity>)

    @Query("DELETE FROM sticker_pack_items WHERE packKey = :packKey")
    suspend fun deleteItems(packKey: String): Int

    @Query("DELETE FROM sticker_packs WHERE packKey = :packKey")
    suspend fun deletePack(packKey: String): Int
}
