package app.getknit.knit.data.sticker

import androidx.room3.withWriteTransaction
import app.getknit.knit.data.KnitDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** One sticker of a pack, as the tray draws and sends it: its bytes are read only when it is sent or drawn. */
data class PackStickerItem(
    val packKey: String,
    val stickerId: String,
    val label: String,
    val mime: String,
    val animated: Boolean,
)

/** A pack this phone holds (ADR 2026-12.xhy9), its [stickers] in the pack's own order. */
data class HeldStickerPack(
    val packKey: String,
    val callerPackage: String,
    val callerLabel: String,
    val packId: String,
    val version: Int,
    val title: String,
    val publisher: String,
    val stickers: List<PackStickerItem>,
)

/** What the tray and the chat read of the packs held: the packs, and a sticker's bytes when it is sent. */
interface StickerPackSource {
    fun observePacks(): Flow<List<HeldStickerPack>>

    suspend fun bytes(
        packKey: String,
        stickerId: String,
    ): ByteArray?
}

/** How a [StickerPackStore.replace] ended. */
sealed interface Replaced {
    /** Stored, in place of [previous] when the key held a pack. */
    data class Stored(
        val previous: StickerPackEntity?,
    ) : Replaced

    /** The check turned the held pack's replacement down with [outcome]; nothing was stored. */
    data class Vetoed(
        val outcome: StickerPackImporter.Outcome,
    ) : Replaced

    /** Storing it would pass [StickerPackContract.MAX_PACKS] or [StickerPackContract.MAX_TOTAL_BYTES]; nothing was stored. */
    data object Full : Replaced
}

/** What the import reads and writes: the pack held under a key, and a pack stored in its place. */
interface StickerPackStore {
    suspend fun held(packKey: String): StickerPackEntity?

    /**
     * In one transaction: reads the pack [pack]'s key holds, asks [veto] whether it may be replaced (null: it may), and
     * stores [pack] with [items] in its place when that keeps within the bounds. The check and the write see the same
     * row, so two imports of one pack that race each other cannot both pass and leave the lower version. An update keeps
     * the held pack's `addedAt`.
     */
    suspend fun replace(
        pack: StickerPackEntity,
        items: List<StickerPackItemEntity>,
        veto: (held: StickerPackEntity?) -> StickerPackImporter.Outcome?,
    ): Replaced
}

/**
 * The sticker packs other apps handed Knit (`docs/STICKER_PACKS.md`, ADR 2026-12.xhy9): the import stores them, the tray
 * draws and sends them, Settings removes them. A pack keeps its own bytes in its rows, outside `blobs`, so nothing here
 * is ever served to a peer, counted by the blob collection or swept with a conversation.
 */
class StickerPackRepository(
    private val db: KnitDatabase,
    private val dao: StickerPackDao = db.stickerPackDao(),
) : StickerPackSource,
    StickerPackStore {
    /** The packs held, in the order added, each with its stickers; a pack with none is left out. */
    override fun observePacks(): Flow<List<HeldStickerPack>> =
        combine(dao.observePacks(), dao.observeItems()) { packs, items ->
            val byPack = items.groupBy { it.packKey }
            packs.mapNotNull { row ->
                val stickers =
                    byPack[row.packKey].orEmpty().map {
                        PackStickerItem(it.packKey, it.stickerId, it.label, it.mime, it.animated)
                    }
                if (stickers.isEmpty()) {
                    null
                } else {
                    HeldStickerPack(
                        packKey = row.packKey,
                        callerPackage = row.callerPackage,
                        callerLabel = row.callerLabel,
                        packId = row.packId,
                        version = row.version,
                        title = row.title,
                        publisher = row.publisher,
                        stickers = stickers,
                    )
                }
            }
        }

    override suspend fun bytes(
        packKey: String,
        stickerId: String,
    ): ByteArray? = dao.bytes(packKey, stickerId)

    override suspend fun held(packKey: String): StickerPackEntity? = dao.pack(packKey)

    override suspend fun replace(
        pack: StickerPackEntity,
        items: List<StickerPackItemEntity>,
        veto: (held: StickerPackEntity?) -> StickerPackImporter.Outcome?,
    ): Replaced =
        db.withWriteTransaction {
            val held = dao.pack(pack.packKey)
            veto(held)?.let { return@withWriteTransaction Replaced.Vetoed(it) }
            val others = dao.countExcept(pack.packKey)
            val bytes = dao.storedBytesExcept(pack.packKey) + items.sumOf { it.bytes.size.toLong() }
            if (others >= StickerPackContract.MAX_PACKS || bytes > StickerPackContract.MAX_TOTAL_BYTES) {
                return@withWriteTransaction Replaced.Full
            }
            dao.deleteItems(pack.packKey)
            dao.putPack(if (held == null) pack else pack.copy(addedAt = held.addedAt))
            dao.insertItems(items)
            Replaced.Stored(held)
        }

    /** Removes the pack under [packKey] and its stickers. Stickers already sent stay in their chats. */
    suspend fun remove(packKey: String): Boolean =
        db.withWriteTransaction {
            dao.deleteItems(packKey)
            dao.deletePack(packKey) > 0
        }
}
