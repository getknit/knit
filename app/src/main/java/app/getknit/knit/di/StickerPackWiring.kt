package app.getknit.knit.di

import app.getknit.knit.BuildConfig
import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.sticker.ContentStickerReader
import app.getknit.knit.data.sticker.StickerPackImporter
import app.getknit.knit.data.sticker.StickerPackRepository
import app.getknit.knit.data.sticker.StickerPackSource
import app.getknit.knit.ui.stickers.StickerPackImportViewModel
import app.getknit.knit.ui.stickers.StickerPacksViewModel
import kotlinx.coroutines.CoroutineScope
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

/**
 * Sticker packs from other apps (ADR 2026-12.xhy9, `docs/STICKER_PACKS.md`): on in debug, off in a shipped artifact,
 * `-PstickerPacks=true|false`. The one read of `BuildConfig.STICKER_PACKS`. Off, the import activity is not in the
 * manifest (`src/stickerPacks/AndroidManifest.xml`), [stickerPackModule] is null, the tray shows no pack tabs, Settings ›
 * Chats shows no Sticker packs row, and R8 drops every class only this graph reaches. The tables and their DAO stay in
 * every build: a pack a build with them stored sits unread in one without.
 */
const val STICKER_PACKS_WIRED: Boolean = BuildConfig.STICKER_PACKS

/** The import and what reads the packs held, or null in a build without sticker packs ([STICKER_PACKS_WIRED]). */
fun stickerPackModule(): Module? = if (STICKER_PACKS_WIRED) stickerPackGraph() else null

private fun stickerPackGraph(): Module =
    module {
        single { StickerPackRepository(get(), get()) }
        single<StickerPackSource> { get<StickerPackRepository>() }
        factory {
            StickerPackImporter(
                store = get<StickerPackRepository>(),
                reader = ContentStickerReader(androidContext().contentResolver),
                door = get<AttachmentStore>()::stickerBytes,
            )
        }
        // The consent: the checked request and its caller as runtime params; the importer is resolved only once storage
        // is open, so a cold start never opens the database on the main thread.
        viewModel { params ->
            StickerPackImportViewModel(
                request = params.get(),
                caller = params.get(),
                storage = get(),
                importer = { get<StickerPackImporter>() },
            )
        }
        viewModel { StickerPacksViewModel(get(), get<CoroutineScope>()) }
    }
