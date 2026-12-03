package app.getknit.knit.di

import android.app.Application
import android.content.Context
import app.getknit.knit.call.CallMedia
import app.getknit.knit.call.CallSignals
import app.getknit.knit.call.CallWalkie
import app.getknit.knit.call.GroupLaneMesh
import app.getknit.knit.call.SpeechToText
import app.getknit.knit.call.SttModel
import app.getknit.knit.call.TonePlayer
import app.getknit.knit.call.TurnSource
import app.getknit.knit.data.crypto.KeystoreSecret
import app.getknit.knit.data.settings.ContributionJournal
import app.getknit.knit.data.settings.InboundSettings
import app.getknit.knit.data.settings.ModelLoadJournal
import app.getknit.knit.data.sticker.StickerPackCaller
import app.getknit.knit.data.sticker.StickerPackContract
import app.getknit.knit.data.sticker.StickerPackStore
import app.getknit.knit.data.sticker.StickerSourceReader
import app.getknit.knit.fieldlog.FieldJournal
import app.getknit.knit.fieldlog.FieldRecorder
import app.getknit.knit.fieldlog.FieldTap
import app.getknit.knit.identity.IdentitySource
import app.getknit.knit.mesh.RadioSupport
import app.getknit.knit.mesh.crypto.PublicKeyBundle
import app.getknit.knit.mesh.inet.LinkPeers
import app.getknit.knit.mesh.inet.LinkScope
import app.getknit.knit.mesh.lora.BoardPlane
import app.getknit.knit.mesh.lora.LoraAuthorCheck
import app.getknit.knit.mesh.spool.FreeKeyJournal
import app.getknit.knit.mesh.spool.SpoolTicketJournal
import app.getknit.knit.mesh.spool.TicketKeyJournal
import app.getknit.knit.moderation.NameScreen
import app.getknit.knit.moderation.TextModerator
import app.getknit.knit.translate.TranslateEngine
import app.getknit.knit.ui.call.stt.SttModelFiles
import com.google.crypto.tink.KeysetHandle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Test
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.dsl.module
import org.koin.test.verify.verify
import java.io.File

/**
 * The whole production graph — every module `KnitApplication` starts in this variant — checked without building it:
 * every constructor parameter of every definition must resolve to another definition. A type a module never
 * provides is a crash at first use on the phone (or, in a test, an exception that surfaces as the *next*
 * class's failure, `testing.md`'s `UncaughtExceptionsBeforeTest`), so it fails here instead, named.
 *
 * Koin's verifier reads constructors, not the lambdas, so a parameter the module passes by hand rather than
 * through `get()` is listed in [extraTypes] with the reason it is not a definition.
 */
class KoinGraphVerifyTest {
    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun everyDefinitionResolves() {
        // Plus the voice calls' graph where this variant wires one (di/CallWiring; unit tests build the debug one, and
        // `-PliveCalls=false`, `-PmeshCalls=false`, `-Pstt=false` or `-PknitAnywhere=false` checks that build's).
        val calls = listOfNotNull(callModule()).toTypedArray()
        // And the developer view's (di/DevViewWiring, ADR 2026-10.s7wg) where this variant wires it.
        val devView = listOfNotNull(devViewModule()).toTypedArray()
        // And the face detector's (di/FaceRedactionWiring, ADR 2026-10.whkk) where this variant wires it.
        val faceRedaction = listOfNotNull(faceRedactionModule()).toTypedArray()
        // And the offline translation's (di/TranslateWiring, ADR 2026-10.t2h6) and the direct links' (di/DirectLinkWiring,
        // ADR 2026-10.a5yj) where this variant wires them: both on in debug, so a definition either lacks crashes there.
        val translate = listOfNotNull(translateModule()).toTypedArray()
        val directLinks = listOfNotNull(directLinkModule()).toTypedArray()
        // And the sticker-pack import's (di/StickerPackWiring, ADR 2026-12.xhy9) where this variant wires it.
        val stickerPacks = listOfNotNull(stickerPackModule()).toTypedArray()
        module {
            includes(
                appModule,
                meshModule,
                moderationModule,
                uiModule,
                *calls,
                *devView,
                *faceRedaction,
                *translate,
                *directLinks,
                *stickerPacks,
            )
        }.verify(extraTypes = extraTypes + noLiveCalls)
    }

    private companion object {
        // A build without live calls hands CallManager `CallMedia.None` and `TurnSource.None` inline (ADR 2026-10.swvp);
        // one with them must resolve both to their definitions, so only that build excuses them.
        val noLiveCalls = if (LIVE_CALLS_WIRED) emptyList() else listOf(CallMedia::class, TurnSource::class)

        val extraTypes =
            listOf(
                // androidContext() — supplied by startKoin, not a definition.
                Context::class,
                Application::class,
                // Lambdas and values a module writes inline: EmojiCatalogLoader's asset opener and glyph test,
                // LinkPreviewService's screening hooks, ContactImporter's plane flag, CrashStore's directory,
                // ThemePreferences' dynamic-colour flow, and WalkieTalk's send (peer, chunk, cast ticket, cast too, continuation).
                Function0::class,
                Function1::class,
                Function2::class,
                Function3::class,
                Function4::class,
                Function5::class,
                Boolean::class,
                File::class,
                Flow::class,
                // Built in the lambda itself: the identity file's Keystore wrap, MessageCrypto's keysets (read off
                // IdentityKeyStore), ScopedTextModerator's per-scope screeners, Diagnostics' RadioSupport.probe.
                KeystoreSecret::class,
                KeysetHandle::class,
                // LinkProver's public bundle, read off IdentityKeyStore in its definition (ADR 2026-11.264w).
                PublicKeyBundle::class,
                TextModerator::class,
                // ShownNames' name screen, built from the word lists in its definition (ADR 2026-11.y4pc).
                NameScreen::class,
                RadioSupport::class,
                // The field log's journal, built over its noBackupFilesDir directory in the FieldLog definition.
                FieldJournal::class,
                // The field log's tap: the developer view's EventConsole where it is wired, FieldTap.NONE inline elsewhere.
                FieldTap::class,
                // The call graph's recorder, a lambda over FieldLog resolved at each record (CallWiring.fieldLog).
                FieldRecorder::class,
                // Narrow interfaces a module satisfies with a concrete singleton it already holds:
                // `get<SettingsStore>()` as InboundSettings / ContributionJournal / ModelLoadJournal,
                // `get<Identity>()` as IdentitySource.
                InboundSettings::class,
                ContributionJournal::class,
                ModelLoadJournal::class,
                IdentitySource::class,
                // Free tickets' stores (ADR 2026-10.s3ep): `get<TicketKeyStore>()` as TicketKeyJournal / FreeKeyJournal and
                // `get<SettingsStore>()` as SpoolTicketJournal, handed to FreeUploads.
                TicketKeyJournal::class,
                FreeKeyJournal::class,
                SpoolTicketJournal::class,
                // The voice calls' seams, written inline over MeshManager so building the call graph builds nothing
                // else (di/CallWiring), and the ring's alert timeout.
                CallSignals::class,
                Long::class,
                // The direct leg's link, handed to the media as a field of the DirectCallPath it already holds.
                StateFlow::class,
                // The walkie's seam over the same late-bound reads (§3.11).
                CallWalkie::class,
                // The group call lane's seam over MeshManager and the radio lease, written inline in its definition
                // (CallWiring.groupLaneGraph, ADR 2026-12.fc65).
                GroupLaneMesh::class,
                // The caller's tones' player (C-3.13-14), a ToneGeneratorPlayer built in CallToneSync's definition.
                TonePlayer::class,
                // The walkie transcript's model (C-3.11-9): the store's default pins, the engine handed over as the seam it
                // implements, the model's files as `get<SttModelStore>()` hands them to MoonshineSpeech, and the one-lane
                // dispatcher the module writes inline.
                SttModel::class,
                SttModelFiles::class,
                SpeechToText::class,
                CoroutineDispatcher::class,
                // OutsideUris' authority set, read off the installed manifest by `OutsideUris.of` (#284).
                Set::class,
                // The sticker-pack import (ADR 2026-12.xhy9): `get<StickerPackRepository>()` as its store, the
                // ContentStickerReader built in its definition, and its consent view model's request and caller, handed
                // over as parameters by the activity.
                StickerPackStore::class,
                StickerSourceReader::class,
                StickerPackContract.Request::class,
                StickerPackCaller::class,
                // The LoRa planes by board kind (ADR 2026-11.gsqu, Stage 2): LoraDirectRouter's sinks and LoraStatusRepository's
                // faces, built in their definitions from each kind's qualified single.
                Map::class,
                // A plane's kind (ADR 2026-11.gsqu, Stage 5a-2): its traits, link and hooks, and the author check, built
                // inline by `loraPlaneOf` over each kind's qualified link.
                BoardPlane::class,
                LoraAuthorCheck::class,
                // The translator's engine: `get<SlimtEngine>()` handed over as the seam it implements (di/TranslateWiring).
                TranslateEngine::class,
                // The direct links' seams over the mesh, built inline so neither graph needs the other first
                // (di/DirectLinkWiring): the transport's MeshLinkScope and the links' MeshLinkPeers.
                LinkScope::class,
                LinkPeers::class,
            )
    }
}
