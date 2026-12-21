package app.getknit.knit.ui.stickers

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.net.Uri
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.sticker.HeldStickerPack
import app.getknit.knit.data.sticker.PackStickerItem
import app.getknit.knit.data.sticker.Replaced
import app.getknit.knit.data.sticker.StickerPackContract
import app.getknit.knit.data.sticker.StickerPackContract.Parsed
import app.getknit.knit.data.sticker.StickerPackContract.Reason
import app.getknit.knit.data.sticker.StickerPackEntity
import app.getknit.knit.data.sticker.StickerPackImporter
import app.getknit.knit.data.sticker.StickerPackItemEntity
import app.getknit.knit.data.sticker.StickerPackStore
import app.getknit.knit.data.sticker.StickerSourceRead
import app.getknit.knit.ui.StorageGate
import app.getknit.knit.ui.settings.ChatSettingsForm
import app.getknit.knit.ui.settings.ChatSettingsScreenContent
import app.getknit.knit.ui.share.OutsideUris
import app.getknit.knit.ui.stickers.StickerPackImportViewModel.State
import app.getknit.knit.ui.theme.Appearance
import app.getknit.knit.ui.theme.KnitTheme
import app.getknit.knit.ui.theme.ThemePreferences
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.security.MessageDigest

/**
 * The import's Android end (ADR 2026-12.xhy9): a request read off its intent, whose provider owns its URIs, who the
 * caller is as Android names and signs it, the consent card, and Settings' list.
 * [app.getknit.knit.data.sticker.StickerPackContractTest] and [app.getknit.knit.data.sticker.StickerPackImporterTest]
 * cover the rules themselves.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StickerPackImportTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val outside = OutsideUris(setOf("${context.packageName}.fileprovider"))

    private fun request(vararg uris: String) =
        Intent(StickerPackContract.ACTION).apply {
            putExtra(StickerPackContract.EXTRA_CONTRACT, StickerPackContract.VERSION)
            putExtra(StickerPackContract.EXTRA_PACK_ID, "garden")
            putExtra(StickerPackContract.EXTRA_PACK_VERSION, 3)
            putExtra(StickerPackContract.EXTRA_PACK_TITLE, "Garden friends")
            putExtra(StickerPackContract.EXTRA_PACK_PUBLISHER, "Example Studio")
            putExtra(StickerPackContract.EXTRA_STICKER_IDS, Array(uris.size) { "s$it" })
            putExtra(StickerPackContract.EXTRA_STICKER_LABELS, Array(uris.size) { "Sticker $it" })
            if (uris.isNotEmpty()) {
                val clip = ClipData.newUri(context.contentResolver, "stickers", Uri.parse(uris[0]))
                uris.drop(1).forEach { clip.addItem(ClipData.Item(Uri.parse(it))) }
                clipData = clip
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    @Test
    fun aRequestIsReadOffItsExtrasAndClipDataInOrder() {
        val parsed =
            StickerPackImportActivity.parse(
                request(
                    "content://com.example.packs/a",
                    "content://com.example.packs/b",
                ),
                outside,
                owns = {
                    true
                },
            )

        val ok = (parsed as Parsed.Ok).request
        assertEquals(3, ok.version)
        assertEquals(listOf("content://com.example.packs/a", "content://com.example.packs/b"), ok.stickers.map { it.uri })
        assertEquals(listOf("Sticker 0", "Sticker 1"), ok.stickers.map { it.label })
    }

    @Test
    fun knitsOwnProviderAFileUriNoItemsOrAnotherActionAreRefused() {
        fun reason(intent: Intent) = ((StickerPackImportActivity.parse(intent, outside, owns = { true })) as Parsed.Refused).refusal.reason

        assertEquals(Reason.BadRequest, reason(request("content://${context.packageName}.fileprovider/fieldlog/x")))
        assertEquals(Reason.BadRequest, reason(request("file:///data/data/${context.packageName}/files/x")))
        assertEquals(Reason.BadRequest, reason(request()))
        assertEquals(Reason.BadRequest, reason(request("content://com.example.packs/a").setAction(Intent.ACTION_SEND)))
    }

    @Test
    fun oneUriOnAProviderTheCallerDoesNotOwnRefusesTheWholeRequest() {
        val owned = { uri: Uri -> uri.authority == "com.example.packs" }
        val parsed =
            StickerPackImportActivity.parse(
                request("content://com.example.packs/a", "content://media/external/images/media/7"),
                outside,
                owned,
            )

        assertEquals(Reason.BadRequest, (parsed as Parsed.Refused).refusal.reason)
    }

    @Test
    fun aProviderIsTheCallersOnlyWhenAndroidResolvesItsAuthorityToTheCallersPackage() {
        shadowOf(context.packageManager).installPackage(
            PackageInfo().apply {
                packageName = "com.example"
                applicationInfo = ApplicationInfo().apply { packageName = "com.example" }
                providers =
                    arrayOf(
                        ProviderInfo().apply {
                            authority = "com.example.packs"
                            packageName = "com.example"
                            name = "com.example.PackProvider"
                        },
                    )
            },
        )
        val owns = StickerPackImportActivity.ownedBy(context, "com.example")

        assertTrue(owns(Uri.parse("content://com.example.packs/s/0")))
        assertFalse(
            "another app's caller",
            StickerPackImportActivity.ownedBy(context, "org.other")(Uri.parse("content://com.example.packs/s/0")),
        )
        assertFalse("an authority Android does not resolve", owns(Uri.parse("content://com.example.unknown/s/0")))
        assertFalse("another user's", owns(Uri.parse("content://10@com.example.packs/s/0")))
        // Asked once per authority: with the provider gone from Android, only the kept answer still says yes. A lookup
        // per sticker would say no here.
        shadowOf(context.packageManager).removePackage("com.example")
        assertTrue("the authority's answer is kept for the next sticker", owns(Uri.parse("content://com.example.packs/s/1")))
        assertFalse(
            "a fresh lookup sees the provider gone",
            StickerPackImportActivity.ownedBy(context, "com.example")(Uri.parse("content://com.example.packs/s/0")),
        )
    }

    @Test
    fun theRequestsExtrasAreGoneBeforeAnyPathCanFinishTheActivity() {
        // The framework's own finish() asks the intent for an extra; on API 29–32 that unparcels a bundle the parse
        // refused, outside any catch (the API 29 emulator trial, 2026-12-03). Robolectric names no caller: the first
        // path that finishes.
        val intent = request("content://com.example.packs/a").setClass(context, StickerPackImportActivity::class.java)

        val activity = Robolectric.buildActivity(StickerPackImportActivity::class.java, intent).create().get()

        assertNull(activity.intent.extras)
        assertTrue(activity.isFinishing)
        val result = shadowOf(activity).resultIntent
        assertEquals("refused", result.getStringExtra(StickerPackContract.EXTRA_RESULT))
        assertEquals("no_caller", result.getStringExtra(StickerPackContract.EXTRA_REASON))
    }

    @Test
    fun aConfigurationChangeGoesOnWithTheRequestTheActivityFirstRead() {
        // A rotation or a resize recreates the activity on the same intent, whose extras it has dropped. It must go on
        // with the request it read, not refuse it as bad_request while the person is still looking at the card.
        // The intent first: its ClipData asks the resolver for a type, which would start the caller's provider class.
        val intent =
            request("content://com.example.packs/a", "content://com.example.packs/b")
                .setClass(context, StickerPackImportActivity::class.java)
        shadowOf(context.packageManager).installPackage(
            PackageInfo().apply {
                packageName = "com.example"
                applicationInfo =
                    ApplicationInfo().apply {
                        packageName = "com.example"
                        nonLocalizedLabel = "Example Stickers"
                    }
                signingInfo = SigningInfo().also { shadowOf(it).setSignatures(arrayOf(Signature(byteArrayOf(8, 8)))) }
                providers =
                    arrayOf(
                        ProviderInfo().apply {
                            authority = "com.example.packs"
                            packageName = "com.example"
                            name = "com.example.PackProvider"
                        },
                    )
            },
        )
        val store =
            object : StickerPackStore {
                override suspend fun held(packKey: String): StickerPackEntity? = null

                override suspend fun replace(
                    pack: StickerPackEntity,
                    items: List<StickerPackItemEntity>,
                    veto: (held: StickerPackEntity?) -> StickerPackImporter.Outcome?,
                ): Replaced = Replaced.Stored(previous = null)
            }
        val importer =
            StickerPackImporter(
                store = store,
                reader = { uri, _ -> StickerSourceRead.Bytes(uri.toByteArray()) },
                door = { AttachmentStore.StickerBytes("image/webp", it, animated = false) },
            )
        val gate = StorageGate(scope = CoroutineScope(Dispatchers.Main), openStorage = {}, io = Dispatchers.Main)
        startKoin {
            modules(
                module {
                    single { mockk<ThemePreferences> { every { appearance } returns MutableStateFlow(Appearance.Default) } }
                    viewModel { params ->
                        StickerPackImportViewModel(params.get(), params.get(), storage = gate, importer = { importer })
                    }
                },
            )
        }
        try {
            val controller = Robolectric.buildActivity(StickerPackImportActivity::class.java, intent)
            shadowOf(controller.get()).setCallingPackage("com.example")
            controller.setup()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(controller.get().intent.extras)
            assertFalse("the request is asked about", controller.get().isFinishing)

            controller.recreate()
            shadowOf(Looper.getMainLooper()).idle()

            val again = controller.get()
            assertFalse("recreated, it still asks about the request it read", again.isFinishing)
            assertNull("and has answered nothing", shadowOf(again).resultIntent)
        } finally {
            stopKoin()
        }
    }

    @Test
    fun aPackageAndroidDoesNotKnowIsNoCaller() {
        assertNull(StickerPackImportActivity.callerOf(context, "com.example.not.installed"))
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun install(
        packageName: String,
        signing: SigningInfo,
    ) = shadowOf(context.packageManager).installPackage(
        PackageInfo().apply {
            this.packageName = packageName
            applicationInfo =
                ApplicationInfo().apply {
                    this.packageName = packageName
                    nonLocalizedLabel = "Example\u202E Stickers"
                }
            signingInfo = signing
        },
    )

    @Test
    fun aCallerThatNeverRotatedIsPinnedToItsOneKey() {
        install("com.example.plain", SigningInfo().also { shadowOf(it).setSignatures(arrayOf(Signature(byteArrayOf(8, 8)))) })

        val caller = checkNotNull(StickerPackImportActivity.callerOf(context, "com.example.plain"))

        assertEquals(sha256(byteArrayOf(8, 8)), caller.certSha256)
        assertEquals(setOf(sha256(byteArrayOf(8, 8))), caller.lineage)
    }

    @Test
    fun aRotatedCallerIsPinnedToItsCurrentKeyWithItsWholeHistoryAsItsLineage() {
        val original = Signature(byteArrayOf(1, 2, 3))
        val current = Signature(byteArrayOf(4, 5, 6))
        install(
            "com.example",
            SigningInfo().also {
                shadowOf(it).setSignatures(arrayOf(current))
                shadowOf(it).setPastSigningCertificates(arrayOf(original, current))
            },
        )

        val caller = checkNotNull(StickerPackImportActivity.callerOf(context, "com.example"))

        assertEquals(sha256(byteArrayOf(4, 5, 6)), caller.certSha256)
        assertEquals(setOf(sha256(byteArrayOf(1, 2, 3)), sha256(byteArrayOf(4, 5, 6))), caller.lineage)
        assertEquals("the label is cleaned like the request's words", "Example Stickers", caller.label)
    }

    @Test
    fun aCallerWithSeveralSignersIsPinnedToAllOfThemTogether() {
        val a = Signature(byteArrayOf(9))
        val b = Signature(byteArrayOf(7))
        install("com.example.multi", SigningInfo().also { shadowOf(it).setSignatures(arrayOf(a, b)) })

        val caller = checkNotNull(StickerPackImportActivity.callerOf(context, "com.example.multi"))

        val joined = listOf(sha256(byteArrayOf(9)), sha256(byteArrayOf(7))).sorted().joinToString(":")
        assertEquals(joined, caller.certSha256)
        assertEquals("one signer alone is not the app", setOf(joined), caller.lineage)
    }

    private val ask =
        StickerPackAsk("Example Stickers", callerIcon = null, title = "Garden friends", publisher = "Example Studio", count = 2)

    @Test
    fun theCardNamesTheCallerAndThePackAndAddsOnlyWhileAsking() {
        var added = 0
        var declined = 0
        compose.setContent {
            KnitTheme { StickerPackImportScreenContent(ask, State.Asking(update = false), onAdd = { added++ }, onDecline = { declined++ }) }
        }

        compose.onNodeWithText("Example Stickers wants to add a sticker pack to Knit").assertExists()
        compose.onNodeWithTag("sticker_import_title").assertExists()
        compose.onNodeWithText("by Example Studio").assertExists()
        compose.onNodeWithText("2 stickers").assertExists()
        compose.mainClock.advanceTimeBy(ARM_DELAY_MS + 100)
        compose.onNodeWithTag("sticker_import_add").assertIsEnabled().performClick()
        compose.onNodeWithTag("sticker_import_decline").performClick()
        assertEquals(1, added)
        assertEquals(1, declined)
    }

    @Test
    fun addTakesNoTapUntilTheCardHasBeenShownForTheArmingDelay() {
        // A caller in the foreground can start the import just before a tap it has the person making anyway.
        var added = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            KnitTheme {
                StickerPackImportScreenContent(
                    ask,
                    State.Asking(update = false),
                    onAdd = { added++ },
                    onDecline = {},
                )
            }
        }

        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("sticker_import_add").assertIsNotEnabled().performClick()
        assertEquals(0, added)

        compose.mainClock.advanceTimeBy(ARM_DELAY_MS + 100)
        compose.onNodeWithTag("sticker_import_add").assertIsEnabled().performClick()
        assertEquals(1, added)
    }

    /** A window whose focus the test moves, as another window coming over the card would. */
    private class TestWindow : WindowInfo {
        override var isWindowFocused by mutableStateOf(true)
    }

    @Test
    fun addDisarmsWhenTheWindowLosesFocusAndArmsAgainOnlyAfterTheDelay() {
        var added = 0
        val window = TestWindow()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalWindowInfo provides window) {
                KnitTheme { StickerPackImportScreenContent(ask, State.Asking(update = false), onAdd = { added++ }, onDecline = {}) }
            }
        }
        compose.mainClock.advanceTimeBy(ARM_DELAY_MS + 100)
        compose.onNodeWithTag("sticker_import_add").assertIsEnabled()

        // waitForIdle hands the write to the recomposer; the one frame after it is the composition that sees it.
        window.isWindowFocused = false
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("sticker_import_add").assertIsNotEnabled()

        // Focus back: a tap that lands at once is the one an app covering the card had the person make.
        window.isWindowFocused = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("sticker_import_add").assertIsNotEnabled().performClick()
        assertEquals(0, added)
        compose.mainClock.advanceTimeBy(ARM_DELAY_MS + 100)
        compose.onNodeWithTag("sticker_import_add").assertIsEnabled().performClick()
        assertEquals(1, added)
    }

    private val longest =
        StickerPackAsk(
            callerLabel = "Wonderfully Expressive Sticker Collections Maker",
            callerIcon = ImageBitmap(128, 128),
            title = "Garden Friends and Their Very Long Summer Holiday",
            publisher = "Example Illustration Studio and Partners Limited",
            count = StickerPackContract.MAX_STICKERS,
        )

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun onAPhoneOnItsSideTheWordsScrollAndBothButtonsStayWhole() {
        // The card had about 250 dp of height here, and the button row, measured last, lost its height to the words.
        var added = 0
        compose.setContent {
            KnitTheme { StickerPackImportScreenContent(longest, State.Asking(update = true), onAdd = { added++ }, onDecline = {}) }
        }
        compose.mainClock.advanceTimeBy(ARM_DELAY_MS + 100)

        compose.onNodeWithTag("sticker_import_decline").assertIsDisplayed().assertHeightIsAtLeast(40.dp)
        compose
            .onNodeWithTag("sticker_import_add")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(40.dp)
            .performClick()
        assertEquals(1, added)
        compose.onNodeWithTag("sticker_import_body").performScrollToNode(hasText("Example Illustration Studio", substring = true))
        compose.onNodeWithText("Its name and pictures come from", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun atALargeFontOnASmallPhoneBothButtonsStayWhole() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                KnitTheme { StickerPackImportScreenContent(longest, State.Asking(update = true), onAdd = {}, onDecline = {}) }
            }
        }

        compose.onNodeWithTag("sticker_import_decline").assertIsDisplayed().assertHeightIsAtLeast(40.dp)
        compose.onNodeWithTag("sticker_import_add").assertIsDisplayed().assertHeightIsAtLeast(40.dp)
    }

    @Test
    fun aBuildWithoutStickerPacksShowsNoSettingsRow() {
        var show by mutableStateOf(true)
        compose.setContent {
            KnitTheme { ChatSettingsScreenContent(form = ChatSettingsForm(), onBack = {}, showStickerPacks = show, wifiAware = true) }
        }
        compose.onNodeWithTag("settings_sticker_packs").assertExists()

        show = false
        compose.onNodeWithTag("settings_sticker_packs").assertDoesNotExist()
    }

    @Test
    fun anUpdateSaysSoAndNoCardIsDrawnWhileStillChecking() {
        // A request that ends while checking (unchanged, or refused) closes with no card flashing up and away.
        val state = mutableStateOf<State>(State.Checking)
        compose.setContent { KnitTheme { StickerPackImportScreenContent(ask, state.value, onAdd = {}, onDecline = {}) } }

        compose.onNodeWithTag("sticker_import").assertDoesNotExist()
        compose.onNodeWithTag("sticker_import_add").assertDoesNotExist()
        state.value = State.Asking(update = true)
        compose.onNodeWithText("Example Stickers wants to update a sticker pack in Knit").assertExists()
        compose.mainClock.advanceTimeBy(ARM_DELAY_MS + 100)
        compose.onNodeWithText("Update").assertIsEnabled()
    }

    @Test
    fun aCheckThatRunsPastTheGraceShowsTheCardWithProgressAndNotNowDeclines() {
        // A cold start or a slow Keystore: past the grace the person sees what is asked, a progress bar and a way out,
        // never a dimmed screen with nothing on it.
        var declined = 0
        compose.setContent { KnitTheme { StickerPackImportScreenContent(ask, State.Checking, onAdd = {}, onDecline = { declined++ }) } }

        compose.onNodeWithTag("sticker_import").assertDoesNotExist()
        // A tap inside the grace lands on a scrim with no card yet: it declines nothing.
        compose.onRoot().performTouchInput { click(Offset(5f, 5f)) }
        compose.waitForIdle()
        assertEquals(0, declined)
        compose.mainClock.advanceTimeBy(CHECKING_GRACE_MS + 100)
        compose.onNodeWithTag("sticker_import").assertExists()
        compose.onNodeWithTag("sticker_import_checking").assertExists()
        compose.onNodeWithTag("sticker_import_add").assertIsNotEnabled()
        compose.onNodeWithTag("sticker_import_decline").performClick()
        assertEquals(1, declined)
    }

    @Test
    fun removingAPackAsksFirst() {
        val removed = mutableListOf<String>()
        val pack =
            HeldStickerPack(
                packKey = "com.example/garden",
                callerPackage = "com.example",
                callerLabel = "Example Stickers",
                packId = "garden",
                version = 1,
                title = "Garden friends",
                publisher = "Example Studio",
                stickers = listOf(PackStickerItem("com.example/garden", "s", "S", "image/webp", animated = false)),
            )
        compose.setContent { KnitTheme { StickerPacksScreenContent(packs = listOf(pack), onBack = {}, onRemove = { removed += it }) } }

        compose.onNodeWithText("From Example Stickers · 1 sticker").assertExists()
        // TalkBack hears which pack each row's Remove removes.
        compose.onNodeWithContentDescription("Remove Garden friends").assertExists()
        compose.onNodeWithTag("sticker_pack_remove").performClick()
        assertTrue("nothing goes before the person confirms", removed.isEmpty())
        compose.onNodeWithTag("sticker_packs_remove_confirm").performClick()
        assertEquals(listOf("com.example/garden"), removed)
    }

    @Test
    fun noPacksSaysWhatAPackIsAndNamesNoApp() {
        compose.setContent { KnitTheme { StickerPacksScreenContent(packs = emptyList(), onBack = {}, onRemove = {}) } }
        compose.onNodeWithTag("sticker_packs_empty").assertExists()
    }
}
