package app.getknit.knit.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.getknit.knit.data.emoji.RecentReactions
import app.getknit.knit.mesh.bluetooth.PromotionConfig
import app.getknit.knit.mesh.spool.StoredSpoolTicket
import app.getknit.knit.ui.theme.Appearance
import app.getknit.knit.ui.theme.ChatPattern
import app.getknit.knit.ui.theme.ChatTextSize
import app.getknit.knit.ui.theme.ColorPalette
import app.getknit.knit.ui.theme.ThemeMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Round-trips [SettingsStore] over a real Preferences DataStore backed by a temp file. The DataStore's
 * internal actor is launched in [TestScope.backgroundScope] so `runTest` doesn't hang waiting for it to
 * complete. No Android framework is needed — `PreferenceDataStoreFactory` is pure JVM.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val counter = AtomicInteger()

    // A fresh store (own file) per call, so tests never share DataStore state.
    private fun TestScope.newStore(
        beforeUnblock: suspend (String) -> Unit = {},
        clock: () -> Long = System::currentTimeMillis,
    ): SettingsStore {
        val file = File(tmp.root, "settings-${counter.incrementAndGet()}.preferences_pb")
        return SettingsStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { file }, beforeUnblock, clock)
    }

    @Test
    fun `unaccept removes only that id and is idempotent`() =
        runTest {
            val store = newStore()
            store.accept("peer-a")
            store.accept("g-group")
            store.unaccept("peer-a")
            store.unaccept("peer-a")
            store.unaccept("never-accepted")
            assertEquals(setOf("g-group"), store.acceptedConversations.first())
        }

    @Test
    fun `accepting a group lifts its decline and no other`() =
        runTest {
            val store = newStore()
            store.declined.decline("g-1", now = 10L)
            store.declined.decline("g-2", now = 11L)
            store.accept("g-1")
            assertEquals(mapOf("g-2" to 11L), store.declinedGroups.first())
            assertEquals(setOf("g-1"), store.acceptedConversations.first())
        }

    @Test
    fun `a commons accept is marked and a later accept by the user clears the mark`() =
        runTest {
            val store = newStore()
            store.acceptFromCommons("poster")
            assertEquals(setOf("poster"), store.acceptedConversations.first())
            assertEquals(setOf("poster"), store.commonsAccepts.first())
            store.accept("poster") // a card imported, a request accepted, the profile's Message
            assertEquals(setOf("poster"), store.acceptedConversations.first())
            assertEquals(emptySet<String>(), store.commonsAccepts.first())
        }

    @Test
    fun `a commons accept never marks someone the user already accepted`() =
        runTest {
            val store = newStore()
            store.accept("friend")
            store.acceptFromCommons("friend")
            assertEquals(emptySet<String>(), store.commonsAccepts.first())
        }

    @Test
    fun `unaccept clears the commons mark with the accept`() =
        runTest {
            val store = newStore()
            store.acceptFromCommons("poster")
            store.unaccept("poster")
            assertEquals(emptySet<String>(), store.acceptedConversations.first())
            assertEquals(emptySet<String>(), store.commonsAccepts.first())
        }

    @Test
    fun `the commons backfill marks accepted members once and never again`() =
        runTest {
            val store = newStore()
            store.accept("poster")
            store.accept("friend")
            store.backfillCommonsAccepts(setOf("poster", "stranger"))
            assertEquals("only accepted members", setOf("poster"), store.commonsAccepts.first())
            store.accept("poster") // the user accepts them afterwards
            store.accept("friend")
            store.backfillCommonsAccepts(setOf("poster", "friend"))
            assertEquals("a second backfill marks nothing", emptySet<String>(), store.commonsAccepts.first())
        }

    @Test
    fun `the presence key's last generation starts at zero and keeps what is written`() =
        runTest {
            val store = newStore()
            assertEquals(0L, store.presenceKeyLastGeneration())
            store.setPresenceKeyLastGeneration(1_800_000_000_000L)
            assertEquals(1_800_000_000_000L, store.presenceKeyLastGeneration())
        }

    @Test
    fun `name and status default to empty`() =
        runTest {
            val store = newStore()
            assertEquals("", store.displayName.first())
            assertEquals("", store.status.first())
        }

    @Test
    fun `setProfile persists both name and status`() =
        runTest {
            val store = newStore()
            store.setProfile(name = "Ada", status = "hello mesh")
            assertEquals("Ada", store.displayName.first())
            assertEquals("hello mesh", store.status.first())
        }

    @Test
    fun `individual name and status setters persist`() =
        runTest {
            val store = newStore()
            store.setDisplayName("Grace")
            store.setStatus("offline")
            assertEquals("Grace", store.displayName.first())
            assertEquals("offline", store.status.first())
        }

    @Test
    fun `recent reactions default to the classic six until the first pick`() =
        runTest {
            val store = newStore()
            assertEquals(RecentReactions.DEFAULTS, store.recentReactions.first())
        }

    @Test
    fun `recordReaction fronts the pick, dedupes, persists and caps`() =
        runTest {
            val store = newStore()
            store.recordReaction("🦄")
            assertEquals(listOf("🦄") + RecentReactions.DEFAULTS, store.recentReactions.first())
            store.recordReaction("😂")
            assertEquals(listOf("😂", "🦄", "👍", "❤️", "😮", "😢", "🙏"), store.recentReactions.first())
            repeat(13) { store.recordReaction("e$it") }
            val recents = store.recentReactions.first()
            assertEquals(RecentReactions.KEPT, recents.size)
            assertEquals("e12", recents.first())
        }

    @Test
    fun `block adds node id and device tag, unblock removes both`() =
        runTest {
            val store = newStore()
            store.block("node-a", deviceTag = "tag-a")
            store.block("node-b", deviceTag = null)

            assertEquals(setOf("node-a", "node-b"), store.blockedNodeIds.first())
            assertEquals(setOf("tag-a"), store.blockedDeviceTags.first())

            store.unblock("node-a", deviceTag = "tag-a")
            assertEquals(setOf("node-b"), store.blockedNodeIds.first())
            assertTrue(store.blockedDeviceTags.first().isEmpty())
        }

    /** What a block hides stays hidden (revision 180): `beforeUnblock` runs first, while `blockedNodeIds` still holds the id. */
    @Test
    fun `beforeUnblock runs first, while blockedNodeIds still holds the id`() =
        runTest {
            var store: SettingsStore? = null
            val seen = mutableListOf<Set<String>>()
            store = newStore(beforeUnblock = { seen += checkNotNull(store).blockedNodeIds.first() })
            store.block("node-a", deviceTag = "tag-a")

            assertTrue(store.unblock("node-a", deviceTag = "tag-a"))
            assertEquals(listOf(setOf("node-a")), seen)
            assertTrue(store.blockedNodeIds.first().isEmpty())
        }

    /**
     * `blockedSince` (revision 180), on the store's clock: set when the id enters `blockedNodeIds`, kept while it
     * stays, gone when it leaves. An id with no kept time reads none.
     */
    @Test
    fun `blockedSince keeps its first time while the id stays listed`() =
        runTest {
            var now = 100L
            val store = newStore(clock = { now })
            store.block("node-a", deviceTag = null)
            now = 200L
            store.block("node-a", deviceTag = null)
            assertEquals(100L, store.blockedSince("node-a"))
            assertNull("not listed", store.blockedSince("node-b"))

            assertTrue(store.unblock("node-a"))
            assertNull(store.blockedSince("node-a"))
            store.block("node-a", deviceTag = null)
            assertEquals("listed again, a new time", 200L, store.blockedSince("node-a"))
        }

    /** [BlockStarts]' stored form: an id with no entry reads none. */
    @Test
    fun `BlockStarts' stored form reads, writes and drops one id`() =
        runTest {
            assertNull(BlockStarts.of(emptySet(), "node-a"))
            assertEquals(5L, BlockStarts.of(BlockStarts.put(setOf("node-b=1"), "node-a", 5L), "node-a"))
            assertEquals(setOf("node-b=1"), BlockStarts.remove(setOf("node-b=1", "node-a=5"), "node-a"))
        }

    /** `unblock` answers false when `beforeUnblock` throws (revision 180): `blockedNodeIds` and `blockedDeviceTags` stay. */
    @Test
    fun `a failed beforeUnblock leaves both lists as they were`() =
        runTest {
            val store = newStore(beforeUnblock = { error("the record's write failed") })
            store.block("node-a", deviceTag = "tag-a")

            assertFalse(store.unblock("node-a", deviceTag = "tag-a"))
            assertEquals(setOf("node-a"), store.blockedNodeIds.first())
            assertEquals(setOf("tag-a"), store.blockedDeviceTags.first())
        }

    @Test
    fun `last-read watermarks are keyed per conversation and read back as a stripped map`() =
        runTest {
            val store = newStore()
            store.setLastReadAt("nearby", 100L)
            store.setLastReadAt("node-x", 250L)

            assertEquals(mapOf("nearby" to 100L, "node-x" to 250L), store.lastReadAll.first())
            assertEquals(250L, store.lastReadAt("node-x").first())
            assertEquals(0L, store.lastReadAt("never-read").first())
        }

    @Test
    fun `own avatar hash sets and clears back to null`() =
        runTest {
            val store = newStore()
            assertNull(store.ownAvatarHash.first())
            store.setOwnAvatarHash("abc123")
            assertEquals("abc123", store.ownAvatarHash.first())
            store.clearOwnAvatarHash()
            assertNull(store.ownAvatarHash.first())
        }

    @Test
    fun `content filtering defaults on and can be toggled off`() =
        runTest {
            val store = newStore()
            assertTrue(store.contentFilteringEnabled.first())
            store.setContentFilteringEnabled(false)
            assertEquals(false, store.contentFilteringEnabled.first())
        }

    @Test
    fun `link previews default off and round-trip on`() =
        runTest {
            val store = newStore()
            assertFalse(store.linkPreviewsEnabled.first())
            store.setLinkPreviewsEnabled(true)
            assertTrue(store.linkPreviewsEnabled.first())
            store.setLinkPreviewsEnabled(false)
            assertFalse(store.linkPreviewsEnabled.first())
        }

    // ADR 2026-09.wetm's seventh amendment: no watch reads the mesh status until the person turns Settings › Watch on.
    // The debug unit tests build `WEAR_STATUS` on, so the on leg reads the stored value through the fold.
    @Test
    fun `the watch switch defaults off and round-trips on`() =
        runTest {
            val store = newStore()
            assertFalse(store.wearStatusEnabled.first())
            store.setWearStatusEnabled(true)
            assertTrue(store.wearStatusEnabled.first())
            store.setWearStatusEnabled(false)
            assertFalse(store.wearStatusEnabled.first())
        }

    @Test
    fun `typing indicators default on and round-trip off`() =
        runTest {
            val store = newStore()
            assertTrue(store.typingIndicatorsEnabled.first())
            store.setTypingIndicatorsEnabled(false)
            assertFalse(store.typingIndicatorsEnabled.first())
            store.setTypingIndicatorsEnabled(true)
            assertTrue(store.typingIndicatorsEnabled.first())
        }

    @Test
    fun `translation defaults on and round-trips off`() =
        runTest {
            // ADR 2026-10.t2h6's 2026-10-29 amendment: off, nothing is translated or declared on the wire.
            val store = newStore()
            assertTrue(store.translationEnabled.first())
            store.setTranslationEnabled(false)
            assertFalse(store.translationEnabled.first())
            store.setTranslationEnabled(true)
            assertTrue(store.translationEnabled.first())
        }

    @Test
    fun `open to chat defaults off and round-trips on`() =
        runTest {
            val store = newStore()
            assertFalse(store.openToChat.first())
            store.setOpenToChat(true)
            assertTrue(store.openToChat.first())
        }

    @Test
    fun `onboarding seen defaults off and is one-way`() =
        runTest {
            val store = newStore()
            assertFalse(store.onboardingSeen.first())
            store.markOnboardingSeen()
            assertTrue(store.onboardingSeen.first())
            store.markOnboardingSeen()
            assertTrue(store.onboardingSeen.first())
        }

    @Test
    fun `the appearance defaults to coral and round-trips every choice`() =
        runTest {
            // Note the flow is NOT gated on Build.VERSION here: isReturnDefaultValues makes SDK_INT 0 on the
            // JVM, so a folded-in API check would pin the wallpaper palette to Coral and this test would fail.
            val store = newStore()
            assertEquals(Appearance.Default, store.appearance.first())
            store.setColorPalette(ColorPalette.Wallpaper)
            store.setPureBlack(true)
            store.setChatTextSize(ChatTextSize.Larger)
            store.setChatPattern(ChatPattern.Waves)
            assertEquals(Appearance(ColorPalette.Wallpaper, true, ChatTextSize.Larger, ChatPattern.Waves), store.appearance.first())
        }

    /**
     * The old Material You switch (`dynamic_color`) reads as the wallpaper palette until a palette is stored, so an
     * install or a restored backup from before GitHub #17 keeps its colours; picking a palette drops the old key.
     * Written through the raw keys so this also pins their names, which a backup carries.
     */
    @Test
    fun `the old material you switch reads as the wallpaper palette until a palette is picked`() =
        runTest {
            val file = File(tmp.root, "settings-legacy-dynamic.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
            val store = SettingsStore(dataStore)
            dataStore.edit { it[booleanPreferencesKey("dynamic_color")] = true }
            assertEquals(ColorPalette.Wallpaper, store.appearance.first().palette)

            store.setColorPalette(ColorPalette.Amber)
            val raw = dataStore.data.first()
            assertEquals("Amber", raw[stringPreferencesKey("color_palette")])
            assertNull("the old switch is dropped once a palette is stored", raw[booleanPreferencesKey("dynamic_color")])
            assertEquals(ColorPalette.Amber, store.appearance.first().palette)
        }

    @Test
    fun `theme mode defaults to the system and round-trips a pinned one`() =
        runTest {
            // Not gated on Build.VERSION here either, for the reason the appearance test spells out.
            val store = newStore()
            assertEquals(ThemeMode.System, store.themeMode.first())
            store.setThemeMode(ThemeMode.Dark)
            assertEquals(ThemeMode.Dark, store.themeMode.first())
            store.setThemeMode(ThemeMode.System)
            assertEquals(ThemeMode.System, store.themeMode.first())
        }

    @Test
    fun `the large Bluetooth download limit defaults to one megabyte and round-trips Never`() =
        runTest {
            // ADR 2026-10.js2p; the raw key's name is pinned too, since a backup carries it.
            val file = File(tmp.root, "settings-bt-limit.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
            val store = SettingsStore(dataStore)
            assertEquals(BluetoothDownloadLimit.MB_1, store.bluetoothDownloadLimit.first())
            assertEquals(1_000_000L, store.bluetoothDownloadLimitBytes.first())
            store.setBluetoothDownloadLimit(BluetoothDownloadLimit.NEVER)
            assertNull(store.bluetoothDownloadLimitBytes.first())
            assertEquals("NEVER", dataStore.data.first()[stringPreferencesKey("bluetooth_download_limit")])
            dataStore.edit { it[stringPreferencesKey("bluetooth_download_limit")] = "MB_50" }
            assertEquals("an unknown limit reads as the default", BluetoothDownloadLimit.MB_1, store.bluetoothDownloadLimit.first())
        }

    /**
     * A mode written by a newer build, or a constant since renamed, must read as the system default rather
     * than throw. Written through the raw key so this also pins the key's name.
     */
    @Test
    fun `an unrecognised stored theme mode reads back as the system`() =
        runTest {
            val file = File(tmp.root, "settings-raw-theme.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
            dataStore.edit { it[stringPreferencesKey("theme_mode")] = "Sepia" }
            assertEquals(ThemeMode.System, SettingsStore(dataStore).themeMode.first())
        }

    @Test
    fun `the open-to-chat cue state is written as one unit`() =
        runTest {
            val store = newStore()
            assertEquals(emptySet<String>(), store.openToChatNamed.first())
            assertEquals(0L, store.openToChatLastPostAt.first())
            store.setOpenToChatCueState(setOf("a|1", "a|2", "b|3"), 42L)
            assertEquals(setOf("a|1", "a|2", "b|3"), store.openToChatNamed.first())
            assertEquals(42L, store.openToChatLastPostAt.first())
        }

    @Test
    fun `mesh enabled defaults on and round-trips off then back on`() =
        runTest {
            val store = newStore()
            assertTrue(store.meshEnabled.first())
            store.setMeshEnabled(false)
            assertEquals(false, store.meshEnabled.first())
            store.setMeshEnabled(true)
            assertTrue(store.meshEnabled.first())
        }

    @Test
    fun `mesh pause deadline defaults null and round-trips a value then null`() =
        runTest {
            val store = newStore()
            assertNull(store.meshPausedUntil.first())
            store.setMeshPausedUntil(1_700_000_000_000L)
            assertEquals(1_700_000_000_000L, store.meshPausedUntil.first())
            store.setMeshPausedUntil(null)
            assertNull(store.meshPausedUntil.first())
        }

    @Test
    fun `profile version and avatar timestamp round-trip`() =
        runTest {
            val store = newStore()
            assertEquals(0L, store.profileVersion.first())
            store.setProfileVersion(7L)
            store.setAvatarUpdatedAt(4242L)
            assertEquals(7L, store.profileVersion.first())
            assertEquals(4242L, store.avatarUpdatedAt.first())
        }

    @Test
    fun `addContributions accumulates across writes and stamps since exactly once`() =
        runTest {
            val store = newStore()
            assertEquals(ContributionTotals.NONE, store.contributionTotals.first())
            store.addContributions(passedAlong = 3, deliveredToRecipient = 1, now = 1_000L)
            store.addContributions(passedAlong = 2, deliveredToRecipient = 0, now = 2_000L)
            assertEquals(ContributionTotals(passedAlong = 5, deliveredToRecipient = 1, since = 1_000L), store.contributionTotals.first())
        }

    @Test
    fun `the Internet plane is off with no spools until something configures it`() =
        runTest {
            val store = newStore()
            assertEquals(false, store.spoolEnabled.first())
            assertEquals(emptySet<String>(), store.spoolUrls.first())
        }

    @Test
    fun `default spools seed once and never come back after the user removes one`() =
        runTest {
            val store = newStore()
            val default = "wss://public-1.spool.getknit.app/spool/v1"

            store.seedDefaultSpools(listOf(default))
            assertEquals(setOf(default), store.spoolUrls.first())
            // Seeding a spool must not switch the plane on — the two decisions are separate.
            assertEquals(false, store.spoolEnabled.first())

            store.removeSpoolUrl(default)
            store.seedDefaultSpools(listOf(default)) // every app start re-runs this
            assertEquals("a removed default must stay removed", emptySet<String>(), store.spoolUrls.first())
        }

    @Test
    fun `a relay is in use until the user parks it, and the plane still gates the lot`() =
        runTest {
            val store = newStore()
            val a = "wss://a.example/spool/v1"
            val b = "wss://b.example/spool/v1"
            store.addSpoolUrl(a)
            store.addSpoolUrl(b)

            // Nothing is parked by default, so a list that predates this setting keeps working unchanged.
            assertEquals(emptySet<String>(), store.disabledSpoolUrls.first())
            // ...but the master switch still decides whether any of them is dialled.
            assertEquals(emptySet<String>(), store.activeSpoolUrls.first())

            store.setSpoolEnabled(true)
            assertEquals(setOf(a, b), store.activeSpoolUrls.first())

            store.setSpoolUrlEnabled(a, false)
            assertEquals(setOf(a), store.disabledSpoolUrls.first())
            assertEquals("a parked relay must not be dialled", setOf(b), store.activeSpoolUrls.first())
            assertEquals("parking is not removing", setOf(a, b), store.spoolUrls.first())

            store.setSpoolUrlEnabled(a, true)
            assertEquals(setOf(a, b), store.activeSpoolUrls.first())
        }

    @Test
    fun `removing a parked relay forgets that it was parked`() =
        runTest {
            // Otherwise re-adding the same address later brings it back silently switched off, which reads
            // as the app ignoring the user.
            val store = newStore()
            val url = "wss://a.example/spool/v1"
            store.setSpoolEnabled(true)
            store.addSpoolUrl(url)
            store.setSpoolUrlEnabled(url, false)

            store.removeSpoolUrl(url)
            assertEquals(emptySet<String>(), store.disabledSpoolUrls.first())

            store.addSpoolUrl(url)
            assertEquals(setOf(url), store.activeSpoolUrls.first())
        }

    @Test
    fun `seeded defaults arrive in use`() =
        runTest {
            val store = newStore()
            val default = "wss://public-1.spool.getknit.app/spool/v1"
            store.seedDefaultSpools(listOf(default))
            store.setSpoolEnabled(true)
            assertEquals(setOf(default), store.activeSpoolUrls.first())
        }

    @Test
    fun `seeding preserves a spool the user added and tolerates an empty default list`() =
        runTest {
            val store = newStore()
            store.addSpoolUrl("wss://mine.example/spool/v1")

            store.seedDefaultSpools(listOf("wss://public-1.spool.getknit.app/spool/v1"))
            assertEquals(
                setOf("wss://mine.example/spool/v1", "wss://public-1.spool.getknit.app/spool/v1"),
                store.spoolUrls.first(),
            )

            val bare = newStore()
            bare.seedDefaultSpools(emptyList())
            assertEquals(emptySet<String>(), bare.spoolUrls.first())
        }

    @Test
    fun `the debug link cap defaults to none, round-trips below the budget, and clears at it`() =
        runTest {
            val store = newStore()
            assertNull(store.debugBleLinkCap.first())

            store.setDebugBleLinkCap(0)
            assertEquals(0, store.debugBleLinkCap.first())
            store.setDebugBleLinkCap(2)
            assertEquals(2, store.debugBleLinkCap.first())

            // The shipped budget is the default, not a cap: stepping up to it clears the key.
            store.setDebugBleLinkCap(PromotionConfig.DEFAULT_MAX_LINKS)
            assertNull(store.debugBleLinkCap.first())
            store.setDebugBleLinkCap(1)
            store.setDebugBleLinkCap(null)
            assertNull(store.debugBleLinkCap.first())
        }

    @Test
    fun `what's new visits stamp once, count, and stop once read`() =
        runTest {
            val store = newStore()
            assertEquals(WhatsNewRecord(), store.whatsNewRecord.first())
            store.noteWhatsNewOpen("a", now = 100L)
            store.noteWhatsNewOpen("a", now = 200L)
            assertEquals(WhatsNewRecord(shownId = "a", shownAt = 100L, opens = 2), store.whatsNewRecord.first())
            // A newer announcement restarts the card's clock.
            store.noteWhatsNewOpen("b", now = 300L)
            assertEquals(WhatsNewRecord(shownId = "b", shownAt = 300L, opens = 1), store.whatsNewRecord.first())
            store.markWhatsNewSeen("b")
            store.noteWhatsNewOpen("b", now = 400L)
            assertEquals(WhatsNewRecord("b", "b", 300L, 1), store.whatsNewRecord.first())
        }

    @Test
    fun `a spool ticket is kept per host, and an answer lands only on the ticket it answered`() =
        runTest {
            val store = newStore()
            assertTrue(store.spoolTickets.first().isEmpty())
            store.putSpoolTicket("lab.example", "knit-ticket:v1:first")
            store.putSpoolTicket("other.example", "knit-ticket:v1:other")
            store.answerSpoolTicket("lab.example", "knit-ticket:v1:first", verdict = "signature", drop = false)
            assertEquals(StoredSpoolTicket("knit-ticket:v1:first", "signature"), store.spoolTickets.first()["lab.example"])

            // A new import replaces the ticket and clears its verdict; a late answer to the old one changes nothing.
            store.putSpoolTicket("lab.example", "knit-ticket:v1:second")
            store.answerSpoolTicket("lab.example", "knit-ticket:v1:first", verdict = null, drop = true)
            assertEquals(StoredSpoolTicket("knit-ticket:v1:second", null), store.spoolTickets.first()["lab.example"])

            store.answerSpoolTicket("lab.example", "knit-ticket:v1:second", verdict = null, drop = true)
            store.removeSpoolTicket("other.example")
            assertTrue(store.spoolTickets.first().isEmpty())
        }

    @Test
    fun `the blinded advert switch reads on until stored off in a debug build, and clears back to on`() =
        runTest {
            val store = newStore()
            assertEquals("on by default since step 6", true, store.debugBleBlindAdvert.first())
            assertNull("nothing stored", store.debugBleBlindAdvertStored.first())
            store.setDebugBleBlindAdvert(false)
            assertEquals(false, store.debugBleBlindAdvert.first())
            assertEquals(false, store.debugBleBlindAdvertStored.first())
            store.setDebugBleBlindAdvert(true)
            assertEquals(true, store.debugBleBlindAdvertStored.first())
            store.setDebugBleBlindAdvert(false)
            store.setDebugBleBlindAdvert(null)
            assertEquals("a clear puts the default back", true, store.debugBleBlindAdvert.first())
            assertNull(store.debugBleBlindAdvertStored.first())
        }
}
