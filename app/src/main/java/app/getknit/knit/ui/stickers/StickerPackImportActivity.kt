package app.getknit.knit.ui.stickers

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.getknit.knit.R
import app.getknit.knit.TextLimits
import app.getknit.knit.data.sticker.StickerPackCaller
import app.getknit.knit.data.sticker.StickerPackContract
import app.getknit.knit.data.sticker.StickerPackContract.Reason
import app.getknit.knit.data.sticker.StickerPackContract.Result
import app.getknit.knit.data.sticker.StickerPackImporter.Outcome
import app.getknit.knit.ui.share.OutsideUris
import app.getknit.knit.ui.stickers.StickerPackImportViewModel.State
import app.getknit.knit.ui.theme.KnitTheme
import app.getknit.knit.ui.theme.ThemePreferences
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf
import java.security.MessageDigest
import java.util.Locale

/**
 * Where another app offers Knit a sticker pack (`docs/STICKER_PACKS.md`, ADR 2026-12.xhy9): the exported end of
 * [StickerPackContract.ACTION]. Any app may call it, so the person's consent is the gate, and the caller is whoever
 * Android says started it for a result ([getCallingPackage]), never a name the request carries. A caller that did not
 * ask for a result has no name here and is refused.
 *
 * Before the dialog, only the request's shape is checked ([StickerPackContract.parse]): every URI through [OutsideUris],
 * and every URI on a provider the caller's own package owns ([ownedBy]), so a caller can point Knit only at its own
 * files, never at another app's provider that granted Knit something. No sticker is read or decoded until the person
 * taps Add. The dialog is drawn in this activity's own window, which filters touches while another window covers it.
 *
 * Declared only in a build with sticker packs (`src/stickerPacks/AndroidManifest.xml`, `BuildConfig.STICKER_PACKS`):
 * without them the action resolves to nothing, which is how a caller learns Knit takes no packs.
 */
class StickerPackImportActivity : ComponentActivity() {
    private val themePrefs: ThemePreferences by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.filterTouchesWhenObscured = true
        // The request is read once, before anything can finish this activity. An extra of a class Knit lacks throws as
        // the bundle unparcels (API 29–32 do not defuse an app's bundles): a refusal, never a crash of the process the
        // mesh runs in. Then the extras go: nothing here reads them again, and the framework's own `finish()` asks the
        // intent for one (autofill's restore token), which on API 29–32 unparcels the whole bundle again, outside any
        // catch. Measured on an API 29 emulator: kept, a refused request still took the process down at `finish()`.
        // A configuration change recreates this activity on the same, now empty, intent, so the first read is kept
        // across it ([FirstRead]); re-read, it would answer `bad_request` to a request the person is still deciding.
        val first = ViewModelProvider(this, FirstRead.Factory)[FirstRead::class.java]
        val (callerPackage, parsed) =
            first.of {
                val callerPackage = callingPackage
                callerPackage to
                    runCatching { parse(intent, OutsideUris.of(this), ownedBy(this, callerPackage.orEmpty())) }
                        .getOrElse { StickerPackContract.Parsed.Refused(StickerPackContract.Refusal(Reason.BadRequest)) }
            }
        intent.replaceExtras(null as Bundle?)
        val caller = callerPackage?.let { callerOf(this, it) }
        if (caller == null) {
            finishWith(Outcome.refused(Reason.NoCaller), title = null)
            return
        }
        val request =
            when (parsed) {
                is StickerPackContract.Parsed.Ok -> {
                    parsed.request
                }

                is StickerPackContract.Parsed.Refused -> {
                    finishWith(Outcome(Result.Refused, parsed.refusal), title = null)
                    return
                }
            }
        val ask =
            StickerPackAsk(
                callerLabel = caller.label,
                callerIcon = iconOf(caller.packageName),
                title = request.title,
                publisher = request.publisher,
                count = request.stickers.size,
            )
        val viewModel: StickerPackImportViewModel by viewModel { parametersOf(request, caller) }
        lifecycleScope.launch {
            val done = viewModel.state.filterIsInstance<State.Done>().first()
            finishWith(done.outcome, request.title)
        }
        setContent {
            val appearance by themePrefs.appearance.collectAsStateWithLifecycle()
            val state by viewModel.state.collectAsStateWithLifecycle()
            KnitTheme(appearance = appearance) {
                StickerPackImportScreenContent(ask = ask, state = state, onAdd = viewModel::add, onDecline = viewModel::decline)
            }
        }
    }

    /** Hands [outcome] back as the contract's extras, says what happened when the person would wonder, and closes. */
    private fun finishWith(
        outcome: Outcome,
        title: String?,
    ) {
        val data =
            Intent().putExtra(StickerPackContract.EXTRA_RESULT, outcome.result.wire).apply {
                putExtra(StickerPackContract.EXTRA_CONTRACT, StickerPackContract.VERSION)
                outcome.refusal?.let { refusal ->
                    putExtra(StickerPackContract.EXTRA_REASON, refusal.reason.wire)
                    refusal.index?.let { putExtra(StickerPackContract.EXTRA_INDEX, it) }
                }
            }
        setResult(if (outcome.result.ok) RESULT_OK else RESULT_CANCELED, data)
        toastFor(outcome, title)?.let { Toast.makeText(applicationContext, it, Toast.LENGTH_LONG).show() }
        finish()
    }

    private fun toastFor(
        outcome: Outcome,
        title: String?,
    ): String? =
        when (outcome.result) {
            Result.Added -> {
                title?.let { getString(R.string.sticker_import_added, it) }
            }

            Result.Updated -> {
                title?.let { getString(R.string.sticker_import_updated, it) }
            }

            // No dialog was shown, so the request's title is the caller's word alone: Knit says nothing in its name.
            Result.Unchanged -> {
                null
            }

            Result.Declined -> {
                null
            }

            Result.Refused -> {
                when (outcome.refusal?.reason) {
                    Reason.NotReady -> getString(R.string.sticker_import_not_ready)
                    Reason.SignerChanged -> getString(R.string.sticker_import_signer_changed)
                    Reason.StorageFull -> getString(R.string.sticker_import_storage_full)
                    else -> getString(R.string.sticker_import_failed)
                }
            }
        }

    private fun iconOf(packageName: String): ImageBitmap? =
        runCatching { packageManager.getApplicationIcon(packageName).toBitmap(ICON_PX, ICON_PX).asImageBitmap() }.getOrNull()

    internal companion object {
        private const val ICON_PX = 128

        /**
         * The request's shape, read off [intent]: its extras and the URI of each `ClipData` item, each of which [outside]
         * must admit and [owns] must say is the caller's own.
         */
        fun parse(
            intent: Intent,
            outside: OutsideUris,
            owns: (Uri) -> Boolean,
        ): StickerPackContract.Parsed {
            if (intent.action != StickerPackContract.ACTION) {
                return StickerPackContract.Parsed.Refused(StickerPackContract.Refusal(Reason.BadRequest))
            }
            val clip = intent.clipData
            val uris = if (clip == null) emptyList() else List(clip.itemCount) { clip.getItemAt(it).uri?.toString() }
            val extras = intent.extras
            return StickerPackContract.parse(
                contract = extras?.getInt(StickerPackContract.EXTRA_CONTRACT, 0),
                packId = intent.getStringExtra(StickerPackContract.EXTRA_PACK_ID),
                version = extras?.getInt(StickerPackContract.EXTRA_PACK_VERSION, 0),
                title = intent.getStringExtra(StickerPackContract.EXTRA_PACK_TITLE),
                publisher = intent.getStringExtra(StickerPackContract.EXTRA_PACK_PUBLISHER),
                ids = intent.getStringArrayExtra(StickerPackContract.EXTRA_STICKER_IDS)?.toList(),
                labels = intent.getStringArrayExtra(StickerPackContract.EXTRA_STICKER_LABELS)?.toList(),
                uris = uris,
                admits = { it.toUri().let { uri -> outside.admits(uri) && owns(uri) } },
            )
        }

        /**
         * Whether a URI is on a content provider that [packageName] owns, as `PackageManager` resolves its authority. An
         * authority Android does not resolve, or one naming another user (`10@…`), is not. Each authority is asked once:
         * a pack's stickers are usually all on one provider, and this runs on the main thread for every one of them.
         */
        fun ownedBy(
            context: Context,
            packageName: String,
        ): (Uri) -> Boolean {
            val pm = context.packageManager
            val answered = HashMap<String, Boolean>()
            return { uri ->
                val authority = uri.authority
                authority != null &&
                    answered.getOrPut(authority) {
                        runCatching { providerOf(pm, authority)?.packageName == packageName }.getOrDefault(false)
                    }
            }
        }

        // The int-flags overload on every API level: with no flags it asks exactly what the `ComponentInfoFlags` one
        // added in 33 asks, and it is the one Robolectric's package manager answers, so the test runs this very line.
        @Suppress("DEPRECATION")
        private fun providerOf(
            pm: PackageManager,
            authority: String,
        ): ProviderInfo? = pm.resolveContentProvider(authority, 0)

        /**
         * The app [packageName] as Android knows it: its label; the SHA-256 of the certificate it is signed with now, the
         * pin a pack it stores takes; and its lineage, every certificate in its rotation history, oldest first, which a
         * held pack's pin must be among. An app with several signers cannot rotate: its pin is every signer's, sorted and
         * joined, and its lineage that one pin. Null when Android will not say, which refuses the request.
         */
        fun callerOf(
            context: Context,
            packageName: String,
        ): StickerPackCaller? =
            runCatching {
                val pm = context.packageManager
                val info =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                    }
                val signing = info.signingInfo ?: return@runCatching null
                val lineage =
                    if (signing.hasMultipleSigners()) {
                        listOf(
                            signing.apkContentsSigners
                                .map { sha256(it.toByteArray()) }
                                .sorted()
                                .joinToString(":"),
                        )
                    } else {
                        signing.signingCertificateHistory.map { sha256(it.toByteArray()) }
                    }
                val pin = lineage.lastOrNull()?.takeIf { it.isNotEmpty() } ?: return@runCatching null
                // The label is the caller's own text, as its request's are: cleaned and bounded the same way.
                val label =
                    info.applicationInfo
                        ?.let { TextLimits.cleanReceived(pm.getApplicationLabel(it).toString(), StickerPackContract.MAX_PUBLISHER) }
                        ?.takeIf { it.isNotBlank() } ?: packageName
                StickerPackCaller(packageName = packageName, certSha256 = pin, label = label, lineage = lineage.toSet())
            }.getOrNull()

        private fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}

/** What the consent dialog shows of a request: who asks, and the pack's own words. */
data class StickerPackAsk(
    val callerLabel: String,
    val callerIcon: ImageBitmap?,
    val title: String,
    val publisher: String,
    val count: Int,
)
