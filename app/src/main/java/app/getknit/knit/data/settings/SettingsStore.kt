package app.getknit.knit.data.settings

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.getknit.knit.BuildConfig
import app.getknit.knit.data.emoji.RecentReactions
import app.getknit.knit.mesh.bluetooth.CodedPhyMode
import app.getknit.knit.mesh.bluetooth.PromotionConfig
import app.getknit.knit.mesh.lora.BoardKind
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.runCatchingUnlessCancelled
import app.getknit.knit.mesh.spool.SpoolTicketJournal
import app.getknit.knit.mesh.spool.StoredSpoolTicket
import app.getknit.knit.ui.theme.Appearance
import app.getknit.knit.ui.theme.ChatPattern
import app.getknit.knit.ui.theme.ChatTextSize
import app.getknit.knit.ui.theme.ColorPalette
import app.getknit.knit.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * User/device settings backed by a Preferences DataStore (replaces the legacy
 * SharedPreferences). Holds the profile/mesh toggles and per-conversation read state. (The node id is
 * no longer persisted here — it is derived from the E2E keypair; see [app.getknit.knit.identity.Identity].)
 */
@Suppress("TooManyFunctions", "LargeClass") // one small setter per key, over the one DataStore file; splitting would relocate, not clarify
class SettingsStore(
    private val dataStore: DataStore<Preferences>,
    // Runs ahead of every [unblock], which writes only once it returns (`BlockedFrames.recordBeforeUnblock`, the
    // session-set contract §4, revision 180): a throw changes nothing. None outside the app's wiring.
    private val beforeUnblock: suspend (nodeId: String) -> Unit = {},
    // [blockedSince]'s clock: this phone's, the one custody stamps what it takes in with.
    private val clock: () -> Long = System::currentTimeMillis,
) : InboundSettings,
    CloneWatchSettings,
    ContributionJournal,
    SpoolTicketJournal {
    override val displayName: Flow<String> = dataStore.data.map { it[KEY_NAME] ?: "" }
    val status: Flow<String> = dataStore.data.map { it[KEY_STATUS] ?: "" }

    /** Bumped whenever the avatar image changes, so profile re-broadcasts can be triggered. */
    val avatarUpdatedAt: Flow<Long> = dataStore.data.map { it[KEY_AVATAR_UPDATED_AT] ?: 0L }

    /**
     * Monotonic version of this device's own profile — the LWW key receivers order against, carried in
     * `ProfileContent.version`. Must be **stable across app restarts** (persisted here, not a launch
     * timestamp), so a relaunch does not look like an edit to every peer. Bumped only on a real profile edit
     * or a prekey rotation (see `MeshManager`); 0 until the first one.
     */
    val profileVersion: Flow<Long> = dataStore.data.map { it[KEY_PROFILE_VERSION] ?: 0L }

    /**
     * When this device last *published* its profile frame — the frame's `sentAt` and id, distinct from
     * [profileVersion]. Custody expiry is `sentAt + ttl`, so a frame stamped with the edit time is refused
     * as dead on arrival once that edit is a day old: the profile silently leaves custody, a late joiner
     * cannot pull it, and the Internet plane (which seals what custody holds) cannot carry it at all.
     * `MeshManager` re-publishes on a cadence inside the custody TTL and records the stamp here so the
     * cadence survives restarts. 0 until the first publish.
     */
    override val profilePublishedAt: Flow<Long> = dataStore.data.map { it[KEY_PROFILE_PUBLISHED_AT] ?: 0L }

    /**
     * The capabilities this phone's last freshly signed own profile carried, null until a build that keeps it signs one
     * (ADR 2026-11.264w). A start whose capabilities differ, or find none, republishes the profile as an edit, so every
     * profile from before an upgrade is strictly older than the first one with the new bits: a receiver gates a peer's
     * stored capabilities on the profile version, and an equal version would let a custodied older frame take a bit back.
     */
    val ownProfileCapabilities: Flow<Long?> = dataStore.data.map { it[KEY_OWN_PROFILE_CAPABILITIES] }

    /**
     * The profile frame this phone signed last, byte for byte (#335): what `MeshManager` judges an edit against and
     * re-custodies when custody's quota has evicted the row for the current stamp, so one id keeps one set of bytes and
     * an eviction is never mistaken for an edit. Null until a build that keeps it signs or seeds one. Never carried by a
     * backup (`SettingsKeys.TRANSIENT_PREFIXES`): the restored phone's first start mints a fresh stamp.
     */
    val ownProfileFrame: Flow<WireEnvelope?> =
        dataStore.data.map { prefs ->
            val sig = prefs[KEY_OWN_PROFILE_FRAME_SIG] ?: return@map null
            val signed = prefs[KEY_OWN_PROFILE_FRAME_SIGNED] ?: return@map null
            WireEnvelope(sig = sig, signed = signed)
        }

    /**
     * Content hash of the device's own avatar, or null if none is set. The avatar bytes live in the
     * encrypted `blobs` table keyed by this hash; the hash is what the profile frame advertises and
     * what the UI/notifications resolve against. (Pre-v6 this was derived from the avatar's filename.)
     */
    override val ownAvatarHash: Flow<String?> = dataStore.data.map { it[KEY_OWN_AVATAR_HASH] }

    /**
     * Per-conversation read watermarks: for each conversation id, the [MessageEntity.sentAt] of the
     * newest message the local user has seen there. The chat list counts messages newer than the
     * watermark (from other senders) as that conversation's unread badge. Stored under one dynamic
     * key per conversation (see [lastReadKey]); [lastReadAll] reads them back as a map for the list.
     */
    val lastReadAll: Flow<Map<String, Long>> =
        dataStore.data.map { prefs ->
            prefs
                .asMap()
                .filterKeys { it.name.startsWith(LAST_READ_PREFIX) }
                .entries
                .associate { (key, value) -> key.name.removePrefix(LAST_READ_PREFIX) to (value as? Long ?: 0L) }
        }

    /** Read watermark for a single conversation (0 until the user has read anything there). */
    fun lastReadAt(conversationId: String): Flow<Long> = dataStore.data.map { it[lastReadKey(conversationId)] ?: 0L }

    /**
     * Node ids the local user has blocked. Their messages/reactions are never stored, shown, or
     * notified, and they're hidden from the new-DM picker. Their profile presentation is held too: the
     * name and status they had at the block stay, their face is the monogram, and their photo is never
     * fetched (`InboundPipeline.handleProfile`, `mesh/BlockListWatch`, ADR 2026-11.nsbf); an unblock
     * applies their held profile again. Never a custody input (ADR 2026-09.bts9). Blocking is local-only and keyed by the
     * peer's node id; since a node id is now the hash of the peer's keypair, a blocked peer that
     * regenerates its identity key (e.g. a reinstall that drops `identity.key`) gets a fresh id and is
     * no longer matched — the cost of binding identity to the key rather than the device.
     */
    override val blockedNodeIds: Flow<Set<String>> = dataStore.data.map { it[KEY_BLOCKED] ?: emptySet() }

    /**
     * Device tags (see [app.getknit.knit.identity.DeviceTag]) the user has blocked. Because a nodeId is
     * the hash of a keypair, a blocked peer that regenerates its key returns under a new nodeId; the
     * device tag is key-independent, so `InboundPipeline.handleProfile` re-blocks the new id when the tag
     * matches, and holds that profile's presentation as a blocked one (ADR 2026-11.nsbf). Maintained alongside
     * [blockedNodeIds] by [block]/[unblock].
     */
    override val blockedDeviceTags: Flow<Set<String>> = dataStore.data.map { it[KEY_BLOCKED_TAGS] ?: emptySet() }

    /**
     * Conversation ids the user has explicitly **accepted** out of the message-request queue — a DM keyed by
     * the peer's node id, or a group keyed by its "g-…" id (see [app.getknit.knit.data.message.Conversations]).
     * `InboundPipeline` treats a DM/group as a stranger *request* — notifications suppressed, storage bounded —
     * unless it is accepted here, the DM peer is verified, or the user has already sent into it. Local-only and,
     * like [blockedNodeIds], keyed by node id for DMs, so a contact that regenerates its identity key returns as
     * a fresh request (a one-tap re-accept; the verified / own-message signals usually cover it anyway).
     */
    override val acceptedConversations: Flow<Set<String>> = dataStore.data.map { it[KEY_ACCEPTED] ?: emptySet() }

    /** The chats the user muted, over this same file (ADR 2026-11.sp7k). */
    val chatMutes: ChatMutes by lazy { ChatMuteStore(dataStore) }

    /** [chatMutes]' deadlines, for the notification gate. */
    override val chatMutedUntil: Flow<Map<String, Long>> get() = chatMutes.mutedUntil

    /**
     * The quick-reaction row's most-recently-used emoji, newest first — the classic six until the first
     * pick. One separator-joined string, not a preference *set*: order is the whole datum. The codec, seed
     * and cap live in [RecentReactions]; the seed is never written, so absence means defaults.
     */
    val recentReactions: Flow<List<String>> = dataStore.data.map { RecentReactions.decode(it[KEY_RECENT_REACTIONS]) }

    /**
     * Whether to hide sensitive content received from others. Defaults to on. Gates receive-side hiding
     * only — the inbound toxic-text collapse, the inbound explicit-image blur, and the explicit-avatar
     * rejection (off → adopt anyway). It does **not** affect sending: the sender-side "good-citizen"
     * checks (block abusive text, confirm/hard-block explicit images) and the on-device screening always
     * run regardless, so toggling this flips already-received content's blur/collapse reactively without
     * re-scanning.
     */
    override val contentFilteringEnabled: Flow<Boolean> =
        dataStore.data.map { it[KEY_CONTENT_FILTERING] ?: true }

    /**
     * Whether a link in a message this device sends grows a preview card — the page's title and picture,
     * fetched by **this** phone over the Internet and sent with the message, so the people it reaches never
     * contact the site (ADR: link previews). **Off by default**, or as the [Preset] has it: each fetch is a
     * socket toward a site somebody chose by typing a link, from this phone's IP address, and that is the
     * user's call to make. Folded with
     * `BuildConfig.INTERNET_PLANE` the way [spoolEnabled] is, so a build with no Internet plane has no
     * Internet feature at all, and gated once here so no consumer can forget it. The receive side needs no
     * setting: a card is an ordinary attachment, hidden by the content filter like any other when flagged.
     */
    val linkPreviewsEnabled: Flow<Boolean> =
        dataStore.data.map { BuildConfig.INTERNET_PLANE && it.orPreset(PresetSetting.LINK_PREVIEWS) }

    /**
     * Typing indicators: whether this phone tells the people it chats with that it is typing, and shows them typing. **On
     * by default**, or as the [Preset] has it. Off, `MeshManager.sendTyping` sends no cue on any plane, the radios or a
     * relay's signal lane (docs/SPOOL_PROTOCOL.md §7.8), and no cue this phone receives is shown. A choice the person
     * made, so it rides a backup.
     */
    override val typingIndicatorsEnabled: Flow<Boolean> =
        dataStore.data.map { it.orPreset(PresetSetting.TYPING_INDICATORS) }

    /**
     * Read receipts: whether this phone tells the author of a DM or a private-group message that it has been read here,
     * and shows when the people it writes to have read theirs. **On by default**, or as the [Preset] has it. Off, the
     * mesh records no read for anyone (`MeshController.onMessagesRead` drops it) and forgets the reads it still owed; the
     * reads other people send
     * are still recorded, so turning it back on shows them, but nothing shows one while it is off. Never on the wire:
     * `Protocol.CAP_READ_RECEIPTS` says what the build can do, not what this switch says. A choice the person made, so
     * it rides a backup.
     */
    val readReceiptsEnabled: Flow<Boolean> =
        dataStore.data.map { it.orPreset(PresetSetting.READ_RECEIPTS) }

    /**
     * Whether this phone translates messages and declares, on what it sends, the language a message is in and the one
     * its reader reads (ADR 2026-10.t2h6's 2026-10-29 amendment). **On by default**, or as the [Preset] has it; off
     * hides every translation surface and sends no language on the wire. Read only where translation is wired.
     */
    val translationEnabled: Flow<Boolean> = dataStore.data.map { it.orPreset(PresetSetting.TRANSLATION) }

    /**
     * Block screenshots: Knit's windows carry `FLAG_SECURE`, so a screenshot or a screen recording of them comes out
     * blank and Recents shows no preview (`ui/SecureWindow`). **Off by default**, or as the [Preset] has it (on for
     * Privacy-first). About what this phone shows, so it rides a backup.
     */
    val secureScreens: Flow<Boolean> = dataStore.data.map { it.orPreset(PresetSetting.SECURE_SCREENS) }

    /**
     * The language a message is translated into, as its model registry code, or null for Automatic: the language the
     * reader writes in, else the phone's (ADR 2026-10.t2h6's 2026-10-29 amendment). Read only where translation is wired.
     */
    val translateTarget: Flow<String?> = dataStore.data.map { it[KEY_TRANSLATE_TARGET] }

    /**
     * Cover faces in photos I send (ADR 2026-10.whkk): a still photo attached in any chat opens the review screen, with the
     * faces this phone finds in it covered, before it is staged. **Off by default**, or as the [Preset] has it (on for
     * Privacy-first). Videos and animations go as they are, with a notice. A choice the person made, so it rides a backup.
     * Read only where face redaction is wired (`FACE_REDACTION_WIRED`).
     */
    val coverFacesEnabled: Flow<Boolean> =
        dataStore.data.map { it.orPreset(PresetSetting.COVER_FACES) }

    /**
     * Relay all calls (experimental, docs/VOICE_CALLS.md C-3.7-3): every call goes through a relay's TURN server and
     * nothing this phone sends a callee names its own address, so the peer never learns it. Off by default, read by
     * `CallManager` as each call opens its media, and shown only by a build that wires live calls (`LIVE_CALLS_WIRED`). A choice
     * the person made, so it rides a backup.
     */
    val callsRelayAll: Flow<Boolean> = dataStore.data.map { it[KEY_CALLS_RELAY_ALL] ?: false }

    /**
     * Whether this phone keeps a field log (ADR 2026-10.a239): a bounded record of how its radios behaved,
     * kept on the phone and handed over only by the user. **Off by default**: recording is the user's choice, made
     * on the Field log screen, even though nothing leaves the phone unless they share it.
     */
    val fieldLogEnabled: Flow<Boolean> = dataStore.data.map { it[KEY_FIELD_LOG] ?: false }

    /**
     * Whether a device bonded to this phone, a Wear OS watch above all, may read the mesh status (Settings › Watch, ADR
     * 2026-09.wetm's seventh amendment). **Off by default**: the status — how many people are in reach, over which radios, what this
     * phone relays and carries — leaves the phone for the watch, and that is the user's call. Off, `WearStatusServer`
     * holds no RFCOMM socket, no GATT service and no pause advert. Folded with `BuildConfig.WEAR_STATUS` so a build
     * without the service reads off whatever the store holds. A choice the person made, so it rides a backup.
     */
    val wearStatusEnabled: Flow<Boolean> =
        dataStore.data.map { BuildConfig.WEAR_STATUS && (it[KEY_WEAR_STATUS] ?: false) }

    /**
     * Whether this device's profile declares its user "open to chat". Defaults to off. A profile field like
     * [displayName]/[status]: a change bumps [profileVersion] and republishes the profile on both paths
     * (`MeshManager.watchProfileChanges`), and while on, the presence cue (`presence/OpenToChatWatch`) nudges
     * the user when someone nearby declares the same.
     */
    val openToChat: Flow<Boolean> = dataStore.data.map { it[KEY_OPEN_TO_CHAT] ?: false }

    /**
     * The Appearance screen's choices as one value (GitHub #17): accent palette, pure black, chat text size and
     * chat pattern. The palette falls back to the old Material You switch above while none is stored, so an
     * install or a restored backup from before the palette existed keeps its colours ([ColorPalette.of]).
     *
     * Deliberately **not** folded with an API-31 check: this module sets `unitTests.isReturnDefaultValues = true`, so
     * `Build.VERSION.SDK_INT` reads 0 in a plain-JVM test and a folded gate would pin the palette to Coral there.
     * [ColorPalette.Wallpaper] is resolved at draw time instead (`ui/theme/Appearance.kt`), where a release without
     * Material You draws Coral.
     */
    val appearance: Flow<Appearance> =
        dataStore.data
            .map {
                Appearance(
                    palette = ColorPalette.of(it[KEY_COLOR_PALETTE], legacyDynamic = it[KEY_DYNAMIC_COLOR] ?: false),
                    pureBlack = it[KEY_PURE_BLACK] ?: false,
                    textSize = ChatTextSize.of(it[KEY_CHAT_TEXT_SIZE]),
                    pattern = ChatPattern.of(it[KEY_CHAT_PATTERN]),
                )
            }.distinctUntilChanged()

    /**
     * Whether this device draws light, dark, or whatever the system says — [ThemeMode.System] by default,
     * which is what every install did before the choice existed.
     *
     * The stored value is only half the state: `ThemePreferences` projects it onto the platform's per-app
     * night mode, and it is that override — not this flow — the app actually renders from. Stored anyway,
     * because the platform has no getter, and because a mode this store still remembers can be re-applied
     * after a restore that carried the preferences but not the system-side override (ADR 2026-09.v5ck).
     *
     * Deliberately **not** folded with an API-31 check here, for the reason [appearance] spells out: this
     * module sets `unitTests.isReturnDefaultValues = true`, so `Build.VERSION.SDK_INT` reads 0 on the JVM and
     * a folded gate would pin the flow to [ThemeMode.System] and fail `SettingsStoreTest` for a reason nobody
     * would find. The availability gate lives in `ui/theme/ThemeMode.kt` instead.
     */
    val themeMode: Flow<ThemeMode> = dataStore.data.map { ThemeMode.of(it[KEY_THEME_MODE]) }

    /** "Ask before large Bluetooth downloads" (ADR 2026-10.js2p); the [Preset]'s limit until the user picks. */
    val bluetoothDownloadLimit: Flow<BluetoothDownloadLimit> =
        dataStore.data.map { BluetoothDownloadLimit.of(it.orPreset(PresetSetting.BLUETOOTH_DOWNLOAD_LIMIT)) }

    override val bluetoothDownloadLimitBytes: Flow<Long?> = bluetoothDownloadLimit.map { it.bytes }

    /**
     * The open-to-chat cue's durable state (`presence/OpenToChatWatch`): the peers a cue has named, as
     * `"<peerId>|<millis>"` entries — several per peer, one per cue, pruned to the last day — and when the
     * last cue was posted. Persisted so a process restart cannot re-nudge about someone named minutes ago;
     * written together so the two can never disagree. The watch reads them once at start and writes through —
     * it must never *collect* them, since a DataStore write re-emits every flow in the store.
     */
    val openToChatNamed: Flow<Set<String>> = dataStore.data.map { it[KEY_OPEN_TO_CHAT_NAMED] ?: emptySet() }
    val openToChatLastPostAt: Flow<Long> = dataStore.data.map { it[KEY_OPEN_TO_CHAT_LAST_POST_AT] ?: 0L }

    /**
     * Whether the mesh foreground service should be running — the persisted twin of "is the mesh on".
     * Defaults to on. Flipped to false when the user stops the service from its ongoing notification, and
     * back to true whenever the service (re)starts or the chat list's Start is tapped. Every starter honours
     * it: [app.getknit.knit.mesh.BootReceiver] after a reboot, and `KnitApp`'s route and resume effects on
     * every open (`shouldStartMeshFromUi`, ADR 2026-09.wz99) — a stopped mesh stays stopped until the user
     * says otherwise. Sign-out and a restore stop the service *without* writing it, on purpose.
     */
    val meshEnabled: Flow<Boolean> = dataStore.data.map { it[KEY_MESH_ENABLED] ?: true }

    /**
     * Wall-clock deadline (epoch ms) of a mesh pause the user asked for from the ongoing notification, or null.
     * The one source of truth for "is the mesh paused": the service, the chat list's banner and the debug
     * bridge all read it through `MeshPause.activeDeadline`, so a value in the past is simply not a pause — no
     * reader has to notice the clock passing it, and a stale value is swept by the service's next start.
     * Phone-bound (`SettingsKeys.TRANSIENT_PREFIXES`): a backup taken mid-pause must not plant one elsewhere.
     */
    val meshPausedUntil: Flow<Long?> = dataStore.data.map { it[KEY_MESH_PAUSED_UNTIL] }

    /** What this phone has done for other people's messages, all time — see [ContributionJournal]. */
    override val contributionTotals: Flow<ContributionTotals> =
        dataStore.data.map {
            ContributionTotals(
                passedAlong = it[KEY_CONTRIB_PASSED_ALONG] ?: 0L,
                deliveredToRecipient = it[KEY_CONTRIB_HANDED_DIRECT] ?: 0L,
                since = it[KEY_CONTRIB_SINCE] ?: 0L,
            )
        }

    /**
     * Whether the Internet (spool) plane may run — **default off**, deliberately. Uploading a
     * conversation's sealed history to third-party machines is a real threat-model change, so it is a
     * choice the user makes rather than one they inherit (docs/SPOOL_PROTOCOL.md §10). With it off, or
     * with [spoolUrls] empty, `ScopeSync` opens no socket at all.
     *
     * Also the plane's single kill switch: every consumer — `ScopeSync`'s url supplier, the group-root
     * mint pass, and `RelayStatusRepository.facts` (from which the header cloud, the per-chat relay
     * notice and the attachment markers all derive) — reads the plane's liveness through this one flow.
     * Gating **here** rather than at each of them is what makes `BuildConfig.INTERNET_PLANE` total: a
     * new consumer cannot forget it. That flag is true in every build as of 2.4.0 (ADR 064), which
     * introduced the feature; it stayed false in release/staging for two releases before that, and
     * `-PinternetPlane=false` still puts a build back in that state. The stored preference was
     * deliberately read but never cleared while the flag was off, so a device that opted in under a
     * flag-on build kept its choice across the introduction rather than being silently reset by it.
     */
    val spoolEnabled: Flow<Boolean> =
        dataStore.data.map { BuildConfig.INTERNET_PLANE && (it[KEY_SPOOL_ENABLED] ?: false) }

    /**
     * The spools to sync every scope against — full `wss://host/spool/v1[?k=token]` URLs. A set, since a
     * scope's members converge through the union of whatever every spool holds; the spools themselves
     * never talk to each other. Release builds refuse a non-`wss://` entry at dial time.
     *
     * Until the signed scope-config ctl ships (spec §5), this list is per-device rather than
     * per-conversation: every scope is synced against every configured spool.
     */
    val spoolUrls: Flow<Set<String>> = dataStore.data.map { it[KEY_SPOOL_URLS] ?: emptySet() }

    /**
     * The subset of [spoolUrls] the user has **parked**: still configured, deliberately not dialled.
     *
     * Stored as the disabled subset rather than the enabled one so that "in use" is what a URL means by
     * default — which is what a seeded default, a `--es url` from the debug bridge, and every list that
     * predates this setting all have to mean. A parked URL is not a removed one: removal forgets the
     * address and its `?k=` bearer token (spec §7.1), which for a private relay is the whole access
     * control, and `seedDefaultSpools`' one-shot marker makes it unrecoverable.
     *
     * For the relay editor only — it is the one screen that must render what it is *not* using. Everything
     * that asks which relays we actually dial reads [activeSpoolUrls].
     */
    val disabledSpoolUrls: Flow<Set<String>> = dataStore.data.map { it[KEY_SPOOL_DISABLED] ?: emptySet() }

    /**
     * The relays this device dials right now: [spoolUrls] minus [disabledSpoolUrls], and empty whenever
     * [spoolEnabled] is false.
     *
     * **This is the seam.** For the reason [spoolEnabled] folds `BuildConfig.INTERNET_PLANE` into itself
     * rather than leaving each consumer to remember it, the per-relay filter composes *here* too: one flow
     * answers "which relays may carry for us", so `ScopeSync`'s url supplier, the contact card's `sp` list
     * and `RelayStatusRepository`'s counts cannot disagree, and a future consumer cannot forget either
     * gate. Filtering at each call site would be two rules to keep in step instead of none.
     */
    val activeSpoolUrls: Flow<Set<String>> =
        dataStore.data.map { prefs ->
            if (!BuildConfig.INTERNET_PLANE || prefs[KEY_SPOOL_ENABLED] != true) {
                emptySet()
            } else {
                (prefs[KEY_SPOOL_URLS] ?: emptySet()) - (prefs[KEY_SPOOL_DISABLED] ?: emptySet())
            }
        }

    /**
     * Whether the user has been shown, and accepted, the disclosure behind [spoolEnabled] — what a spool
     * can observe (IP, timing, volume) and cannot (content, roster), that the choice is global rather
     * than per-conversation, and that switching off stops new uploads while sealed copies already at a
     * spool age out on the scope TTL.
     *
     * Kept separate from [spoolEnabled] rather than inferred from it so that turning the plane off and on
     * again does not re-prompt: consent is about having read the disclosure once, not about the current
     * switch position.
     */
    val spoolConsented: Flow<Boolean> = dataStore.data.map { it[KEY_SPOOL_CONSENTED] ?: false }

    /**
     * Whether the user has been shown, and accepted, the disclosure behind posting into the bridged
     * Meshtastic room — that the channel is cleartext to every radio in range, that many of those radios
     * relay it to a public Internet broker where third parties archive it, and that their Knit display name
     * rides on the front of every post.
     *
     * The last of those is the reason this exists at all. ADR 049 keeps the user's name off the public band
     * — the board is `Knit abcd` to everyone listening, never the person — and this is the single deliberate
     * exception to it, so it is made by the user, once, in front of the words that say what it costs.
     *
     * There is no paired enabled/disabled switch the way [spoolEnabled] pairs with [spoolConsented]: the
     * spool plane acts on its own in the background and needs a kill switch, while nothing here ever happens
     * unless somebody types in one room and presses send.
     */
    val meshtasticPostConsented: Flow<Boolean> = dataStore.data.map { it[KEY_MESHTASTIC_POST_CONSENTED] ?: false }

    /**
     * Whether the user has read, and accepted, the disclosure behind posting into the **MeshCore room** (ADR
     * 2026-11.gsqu's Stage 6 amendment, security B3): the board's own name goes on the front of every post and
     * identifies the board, people who know it can tell the post is theirs, the channel key is public so anyone can keep
     * what is posted, a post cannot be taken back, anyone can post under any name, and a MeshCore user's DM to the board
     * goes unread. Its own answer, never [meshtasticPostConsented]'s: the two sheets say different things, and the
     * Meshtastic consent never posts through a MeshCore board. One-way, like that one.
     */
    val meshcorePostConsented: Flow<Boolean> = dataStore.data.map { it[KEY_MESHCORE_POST_CONSENTED] ?: false }

    /**
     * Whether [meshcorePostConsented] was given with the sheet's position line shown (ADR 2026-11.gsqu's Stage 7 amendment):
     * a board that shares where it is (`MeshcoreBoardFace.sharesPosition`) asks again until it was.
     */
    val meshcorePostConsentPosition: Flow<Boolean> = dataStore.data.map { it[KEY_MESHCORE_POST_CONSENT_POSITION] ?: false }

    /**
     * Whether [meshcorePostConsented] was given with a custom name shown (ADR 2026-11.f4d3): on the sheet, or in Knit's
     * rename dialog, which carries the same disclosure. A board whose name is not its `Knit abcd` default
     * (`MeshcoreBoardFace.namedDefault`) asks again until it was; a rename made outside Knit never sets it. Holds no name.
     */
    val meshcorePostConsentCustomName: Flow<Boolean> =
        dataStore.data.map { it[KEY_MESHCORE_POST_CONSENT_CUSTOM_NAME] ?: false }

    /**
     * Whether the user has read, and accepted, the disclosure behind the composer's "Send location" pin —
     * what leaves the phone (the exact position and its accuracy, as a line in one message), who receives it
     * (that chat, or everyone in radio range in the Nearby room), and when Knit reads it (only between the
     * pin tap and the send, never in the background). Shown once, before the first system permission prompt;
     * on Android 10–12 the radios already hold the location grant from onboarding, so this sheet is the only
     * explicit opt-in the feature has there. One-way, like [meshtasticPostConsented]: nothing here ever
     * happens unless somebody taps the pin.
     */
    val locationShareConsented: Flow<Boolean> = dataStore.data.map { it[KEY_LOCATION_SHARE_CONSENTED] ?: false }

    /**
     * Whether the user has read the direct-transfer disclosure. The sheet behind it explains that a direct
     * transfer leaves the mesh entirely: the two phones raise a Wi-Fi link of their own, the file crosses it
     * whole, and Knit keeps no copy of it. Shown once per device rather than once per role — the same facts
     * hold whichever end you are — and, like [locationShareConsented], nothing happens on the strength of it
     * until the user picks a file or accepts an offer.
     */
    val directTransferConsented: Flow<Boolean> = dataStore.data.map { it[KEY_DIRECT_TRANSFER_CONSENTED] ?: false }

    /**
     * Whether this phone has been through onboarding's welcome and name pages. A later visit to onboarding —
     * a radio grant revoked by the user, or by Android's unused-app permission hygiene — opens on the
     * permissions page instead of "Welcome to Knit". Never a gate: whether the app opens on onboarding at
     * all is decided by [app.getknit.knit.ui.hasRadioPermissions] alone, and this flag only picks the page.
     * Not inferred from [displayName]: a seeded demo build writes a name, and its store screenshot must
     * open on the welcome page.
     */
    val onboardingSeen: Flow<Boolean> = dataStore.data.map { it[KEY_ONBOARDING_SEEN] ?: false }

    /**
     * Whether this settings file was installed by a backup restore and the mesh has not yet run its
     * first-start hooks against it (`MeshManager.finishRestore`: a fresh prekey, a profile bump, a session
     * reset toward every DM peer). Written into the file by the restore stager
     * (`data/backup/SettingsSnapshot`), never by this class; cleared by [clearRestorePending] once the
     * hooks ran.
     */
    override val restorePending: Flow<Boolean> = dataStore.data.map { it[KEY_RESTORE_PENDING] ?: false }

    /**
     * When this phone last saw proof that its identity is running elsewhere — a `profile` frame under its
     * own node id carrying a publish stamp it never minted (`mesh/CloneWatch`, ADR 2026-09.ypcc). 0 = never.
     * The "also active on another phone" banner shows while this beats [cloneDismissedAt]. Both are about
     * *this phone*, not the person, so `SettingsKeys.TRANSIENT_PREFIXES` keeps them out of a backup.
     */
    override val cloneSeenAt: Flow<Long> = dataStore.data.map { it[KEY_CLONE_SEEN_AT] ?: 0L }

    /**
     * When the user last dismissed that banner ("I've stopped using the other phone"). Only evidence
     * stamped *after* this moment brings it back — a custody re-serve of the twin's older frames does not.
     */
    override val cloneDismissedAt: Flow<Long> = dataStore.data.map { it[KEY_CLONE_DISMISSED_AT] ?: 0L }

    /**
     * The newest versionCode whose peer-update hint the person closed (ADR 2026-11.29m7), 0 for none: the hint stays
     * away for that version and anything older, and comes back only for a newer one.
     */
    val peerUpdateDismissedVersion: Flow<Long> = dataStore.data.map { it[KEY_PEER_UPDATE_DISMISSED] ?: 0L }

    /** What this person has seen of the What's New announcements — see [WhatsNewRecord]. */
    val whatsNewRecord: Flow<WhatsNewRecord> =
        dataStore.data.map {
            WhatsNewRecord(
                seenId = it[KEY_WHATS_NEW_SEEN],
                shownId = it[KEY_WHATS_NEW_SHOWN],
                shownAt = it[KEY_WHATS_NEW_SHOWN_AT] ?: 0L,
                opens = it[KEY_WHATS_NEW_OPENS] ?: 0,
            )
        }

    /**
     * Whether the user has dismissed the Nearby room's "never sent over the Internet" notice. Sticky by
     * design: the notice states a permanent structural fact (the room is not scope-eligible, spec §4.4),
     * so it is the one relay notice that will never retire itself — a dismissal that came back on the next
     * launch would just be a nag. One device-wide flag rather than a per-conversation one because only the
     * room ever reads [app.getknit.knit.data.relay.RelayReach.Room].
     *
     * Deliberately one-way ([dismissRelayRoomNotice] never clears it): the fact it stated is still true and
     * a tap on the header's cloud glyph still explains the plane, so nothing is lost by never re-arming.
     */
    val relayRoomNoticeDismissed: Flow<Boolean> =
        dataStore.data.map { it[KEY_RELAY_ROOM_NOTICE_DISMISSED] ?: false }

    /**
     * Whether the LoRa (Meshtastic-over-BLE) plane may run — **default off**, and gated behind
     * `BuildConfig.LORA_PLANE` the same way [spoolEnabled] is gated behind the Internet-plane flag, so a
     * shipped build reads false no matter what is stored until the feature is introduced. With it off, or
     * with no board configured ([loraDeviceAddress] null), the LoRa transport opens no board session.
     */
    val loraEnabled: Flow<Boolean> =
        dataStore.data.map { BuildConfig.LORA_PLANE && (it[KEY_LORA_ENABLED] ?: false) }

    /**
     * Whether this phone takes direct Internet links with its contacts (experimental, ADR 2026-10.a5yj) — **default
     * off**, per phone (its key is backup-transient), and false whatever is stored in a build without
     * `BuildConfig.DIRECT_LINKS`. Off, no link is offered or answered and every link up is closed.
     */
    val directLinksEnabled: Flow<Boolean> =
        dataStore.data.map { BuildConfig.DIRECT_LINKS && (it[KEY_DIRECT_LINKS] ?: false) }

    /**
     * Whether sealed 1:1 DMs may ride the LoRa plane (ADR 039) — **default on** whenever the plane is on. The
     * content stays end-to-end encrypted either way; what this controls is metadata exposure: a DM's sender and
     * recipient (Meshtastic node ids, MeshCore key hashes), timing and size are visible to every radio that hears or
     * relays it — Meshtastic's three hops, or a whole MeshCore network when a DM floods (ADR 2026-11.gsqu's 2026-11-19
     * amendment) — and to the Internet wherever a gateway uplinks what it hears; a MeshCore route also names the
     * repeaters between the two boards. The phone radios exposed it at tens of metres. Off keeps DMs on the radios and the
     * spool while the Nearby room keeps riding LoRa. Gated on `BuildConfig.LORA_PLANE` like [loraEnabled].
     */
    val loraDmEnabled: Flow<Boolean> =
        dataStore.data.map { BuildConfig.LORA_PLANE && (it[KEY_LORA_DM_ENABLED] ?: true) }

    /**
     * Whether the **Meshtastic room** — the bound board's primary (slot 0) channel, mirrored into
     * `Conversations.MESHTASTIC` (ADR 2026-09.26q3) — exists on this phone at all: **default on** whenever the
     * plane is on. Off, the transport drops a slot-0 chat packet where it lands, so nothing is judged,
     * verified, moderated, stored or notified; the room's row leaves the chat list even where history remains,
     * and a post cannot leave this device. Knit's own frames are untouched — this is the switch for someone who
     * wants the board as a Knit radio and not as a window onto whatever else is on its channel.
     *
     * It hides the room; it never deletes it. History stays where it is and comes back with the switch, which
     * is what makes this a display choice rather than a destructive one.
     * Gated on `BuildConfig.LORA_PLANE` like [loraEnabled].
     */
    val loraRoomEnabled: Flow<Boolean> =
        dataStore.data.map { BuildConfig.LORA_PLANE && (it[KEY_LORA_ROOM_ENABLED] ?: true) }

    /** The bonded Meshtastic board's MAC address the LoRa plane binds to, or null if none is chosen. */
    val loraDeviceAddress: Flow<String?> = dataStore.data.map { it[KEY_LORA_ADDRESS] }

    /**
     * The bonded MeshCore board's address (ADR 2026-11.gsqu, Stage 2), the peer of [loraDeviceAddress]. Nothing writes it
     * but [bindBoard], and no plane reads it until Stage 5 builds the MeshCore one.
     */
    val meshcoreDeviceAddress: Flow<String?> = dataStore.data.map { it[BoardKeys.MESHCORE.address] }

    /**
     * Whether a MeshCore board's Public channel is mirrored here (ADR 2026-11.gsqu §7), the peer of [loraRoomEnabled]:
     * default on, gated on `BuildConfig.LORA_PLANE` the same way. The MeshCore plane's config, the MeshCore room's row and
     * composer read it, and the LoRa screen's MeshCore room switch writes it ([setMeshcoreRoomEnabled], Stage 6).
     */
    val meshcoreRoomEnabled: Flow<Boolean> =
        dataStore.data.map { BuildConfig.LORA_PLANE && (it[KEY_MESHCORE_ROOM_ENABLED] ?: true) }

    /**
     * The bound board kind (ADR 2026-11.gsqu, Stage 2: v1 binds one board at a time): the kind whose device address is
     * set ([BoardKind.boundOf]), or null with none. What `LoraDirectRouter` sends a compact DM through and the status
     * aggregate reports; never a board map or a holder.
     */
    val boundBoardKind: Flow<BoardKind?> =
        dataStore.data
            .map { prefs ->
                BoardKind.boundOf(
                    meshtasticBound = prefs[BoardKeys.MESHTASTIC.address] != null,
                    meshcoreBound = prefs[BoardKeys.MESHCORE.address] != null,
                )
            }.distinctUntilChanged()

    /** The chosen board's display name, for the settings row (the picker records it alongside the address). */
    val loraDeviceName: Flow<String?> = dataStore.data.map { it[KEY_LORA_NAME] }

    /** Which of the board's channels to transmit Knit frames on (default 0 = the primary channel). */
    val loraChannelIndex: Flow<Int> = dataStore.data.map { it[KEY_LORA_CHANNEL] ?: 0 }

    /**
     * A diagnostic cap on how many Bluetooth links this phone holds, `0` up to the shipped budget
     * ([PromotionConfig.DEFAULT_MAX_LINKS]), or null for the shipped behaviour. Set from Diagnostics or the
     * debug bridge's `BLECAP`; gated on `BuildConfig.DEBUG` here, so a release build reads null whatever is
     * stored. Phone-local: the `debug_` prefix keeps it out of a backup.
     */
    val debugBleLinkCap: Flow<Int?> =
        dataStore.data.map { prefs ->
            if (BuildConfig.DEBUG) prefs[KEY_DEBUG_BLE_LINK_CAP]?.coerceIn(0, PromotionConfig.DEFAULT_MAX_LINKS) else null
        }

    /**
     * Whether the debug build's Wi-Fi Aware plane is switched off, so the mesh runs on its other radios alone.
     * Set from Diagnostics or the debug bridge's `NANOFF`; read live by the `SwitchableTransport` the debug
     * build wraps the Wi-Fi Aware child in. Gated on `BuildConfig.DEBUG` here, so a release build reads false
     * whatever is stored. Phone-local: the `debug_` prefix keeps it out of a backup.
     */
    val debugNanOff: Flow<Boolean> =
        dataStore.data.map { prefs -> BuildConfig.DEBUG && prefs[KEY_DEBUG_NAN_OFF] == true }

    /**
     * Whether the debug build's calls skip the Wi-Fi Direct leg (ADR 2026-10.kxnw), so a call between neighbours
     * goes over ICE alone — host, STUN and TURN — the way it would between strangers. Set from Diagnostics; read by
     * `DirectCallPath`. Gated on `BuildConfig.DEBUG` like [debugNanOff]; the `debug_` prefix keeps it out of a backup.
     */
    val debugDirectCallsOff: Flow<Boolean> =
        dataStore.data.map { prefs -> BuildConfig.DEBUG && prefs[KEY_DEBUG_DIRECT_CALLS_OFF] == true }

    /**
     * Whether the debug build saves each walkie burst's audio and transcript to the app's external files, unencrypted, for
     * scoring the speech model in the lab (`WalkieClipFiles`, C-3.11-9). Off by default; set from Diagnostics. Gated on
     * `BuildConfig.DEBUG` like [debugNanOff]; the `debug_` prefix keeps it out of a backup.
     */
    val debugWalkieClips: Flow<Boolean> =
        dataStore.data.map { prefs -> BuildConfig.DEBUG && prefs[KEY_DEBUG_WALKIE_CLIPS] == true }

    /**
     * Whether the developer view shows (ADR 2026-10.s7wg): the message inspector at the foot of Message details and the
     * mesh HUD over every screen. Off by default; set from Diagnostics. Read only behind `DEV_VIEW_WIRED`, so a key a
     * build with the view left behind does nothing in one without it. The `debug_` prefix keeps it out of a backup.
     */
    val debugDevView: Flow<Boolean> = dataStore.data.map { prefs -> prefs[KEY_DEBUG_DEV_VIEW] == true }

    /**
     * The BLE Coded PHY's mode (ADR 2026-10.yvn6), or null where the build keeps it dark (`BuildConfig.BLE_CODED_PHY`).
     * Unset reads [CodedPhyMode.AUTO]: a build that carries the feature runs it. Only a debug build reads the stored
     * mode, set from Diagnostics or `…debug.PHY` for a walk test; a release build is always AUTO, whatever a debug
     * install left behind. The `debug_` prefix keeps it out of a backup.
     */
    val debugBlePhyMode: Flow<CodedPhyMode?> =
        dataStore.data.map { prefs ->
            when {
                !BuildConfig.BLE_CODED_PHY -> null
                !BuildConfig.DEBUG -> CodedPhyMode.AUTO
                else -> CodedPhyMode.parse(prefs[KEY_DEBUG_BLE_PHY_MODE]) ?: CodedPhyMode.AUTO
            }
        }

    /**
     * The blinded advert's runtime switch (ADR 2026-11.xp6d, step 5b's W1): whether a build that writes tags
     * (`BuildConfig.BLIND_ADVERT`) airs one. A debug build reads the stored value, and unset reads
     * [DEBUG_BLIND_ADVERT_DEFAULT], **on** since step 6: the debug bridge's `ADVERT --ez blind false` turns it off for a
     * harness that reads node ids off the air (the classic dial order), and `--ez clear true` puts the default back. A
     * release build always reads on, whatever a debug install left behind; the `debug_` prefix keeps it out of a backup.
     */
    val debugBleBlindAdvert: Flow<Boolean> =
        dataStore.data.map { prefs -> !BuildConfig.DEBUG || (prefs[KEY_DEBUG_BLE_BLIND_ADVERT] ?: DEBUG_BLIND_ADVERT_DEFAULT) }

    /**
     * A debug build's post-quantum override (ADR 2026-11.d97g, the pqxdh contract §2): true or false sets the switch,
     * null leaves `BuildConfig.POST_QUANTUM`. Set by the debug bridge's `RATCHET --es pq on|off|default`; collected into
     * `PostQuantumSwitch.override` by di/AppModule. A release build reads null whatever a debug install left behind (it
     * has no switch); the `debug_` prefix keeps it out of a backup. It can't turn post-quantum off once this identity has
     * published or pinned (the switch's own rule).
     */
    val debugPostQuantum: Flow<Boolean?> =
        dataStore.data.map { prefs -> if (BuildConfig.DEBUG) prefs[KEY_DEBUG_POST_QUANTUM] else null }

    /**
     * What a debug install stored for [debugBleBlindAdvert], or null while the default stands: the bridge reports it, so a
     * switch a harness left off is visible apart from the default.
     */
    val debugBleBlindAdvertStored: Flow<Boolean?> = dataStore.data.map { prefs -> prefs[KEY_DEBUG_BLE_BLIND_ADVERT] }

    /**
     * The bound board as its last session reported it — its Meshtastic node number and, when that number is the
     * CRC32 of its 32-byte key (firmware 2.8's binding, signing or not: #243), its key — or null while unbound.
     * What the profile advertises (`ProfileContent.loraNode` / `loraKey`) so a contact can line a post their board
     * heard up with this phone and verify it is ours.
     *
     * Persisted rather than read off the live link on purpose: the link drops on every BLE hiccup, and a
     * value that flipped to null with it would bump the profile version and re-flood the profile on each
     * reconnect. This changes only when a *different* board reports in, and clears with the binding.
     *
     * One flow over one snapshot, not a node flow beside a key flow: the profile watcher republishes on
     * every emission, and two projections of the same edit are two collectors that can each run against a
     * different snapshot — one edit seen as two, or a bind missed outright by the collector that only woke
     * for the unbind after it, which then never republishes the clear.
     */
    val loraBoard: Flow<LoraBoard?> =
        dataStore.data.map { prefs -> prefs[KEY_LORA_NODE]?.let { LoraBoard(it, prefs[KEY_LORA_KEY]) } }

    /**
     * The LoRa plane's rate limiters as its last process left them, as a JSON blob
     * (`mesh/lora/LoraPlaneState`). Opaque here on purpose: what the snapshot means is the plane's business,
     * and this store is only the place it survives a restart — a limiter that resets on launch is not one.
     *
     * Read once at [app.getknit.knit.mesh.lora.LoraMeshTransport.start] rather than observed, so this is a
     * suspend read and not a flow: a snapshot arriving mid-session would be this process's own write coming
     * back round.
     */
    suspend fun loraPlaneState(): String? = planeState(BoardKind.MESHTASTIC)

    /**
     * [kind]'s plane limiters, as [loraPlaneState] reads Meshtastic's: one blob per plane instance (ADR 2026-11.gsqu,
     * Stage 2), `lora_plane_state` for Meshtastic byte for byte and `meshcore_plane_state` for MeshCore, so two children
     * never clobber each other's re-probe backoff.
     */
    suspend fun planeState(kind: BoardKind): String? = dataStore.data.first()[BoardKeys.of(kind).planeState]

    /**
     * The board set up for Knit (ADR 045) and the housekeeping intervals it had *before* — so restoring puts
     * the user's own values back rather than the firmware's defaults. Null while no board is set up; a zero
     * interval means "never recorded", which the restore reads as "let the firmware decide".
     */
    val loraBoardSetup: Flow<KnitBoardSetup?> =
        dataStore.data.map { prefs ->
            prefs[KEY_LORA_SETUP_ADDRESS]?.let { address ->
                KnitBoardSetup(
                    address = address,
                    nodeInfoSecs = prefs[KEY_LORA_PRIOR_NODE_INFO] ?: 0,
                    positionSecs = prefs[KEY_LORA_PRIOR_POSITION] ?: 0,
                    smartPosition = prefs[KEY_LORA_PRIOR_SMART] ?: false,
                    telemetrySecs = prefs[KEY_LORA_PRIOR_TELEMETRY] ?: 0,
                    rebroadcastMode = prefs[KEY_LORA_PRIOR_REBROADCAST] ?: 0,
                    longName = prefs[KEY_LORA_PRIOR_LONG_NAME].orEmpty(),
                    shortName = prefs[KEY_LORA_PRIOR_SHORT_NAME].orEmpty(),
                    channelNum = prefs[KEY_LORA_PRIOR_CHANNEL_NUM] ?: 0,
                )
            }
        }

    suspend fun setDisplayName(value: String) = dataStore.edit { it[KEY_NAME] = value }

    suspend fun setStatus(value: String) = dataStore.edit { it[KEY_STATUS] = value }

    /** Persists display name + status in a single transaction so the profile watcher broadcasts once. */
    suspend fun setProfile(
        name: String,
        status: String,
    ) = dataStore.edit {
        it[KEY_NAME] = name
        it[KEY_STATUS] = status
    }

    suspend fun setAvatarUpdatedAt(value: Long) = dataStore.edit { it[KEY_AVATAR_UPDATED_AT] = value }

    suspend fun setProfileVersion(value: Long) = dataStore.edit { it[KEY_PROFILE_VERSION] = value }

    suspend fun setProfilePublishedAt(value: Long) = dataStore.edit { it[KEY_PROFILE_PUBLISHED_AT] = value }

    suspend fun setOwnProfileCapabilities(value: Long) = dataStore.edit { it[KEY_OWN_PROFILE_CAPABILITIES] = value }

    /** Keeps [wire] as [ownProfileFrame], its signature and bytes in one edit. */
    suspend fun setOwnProfileFrame(wire: WireEnvelope) =
        dataStore.edit {
            it[KEY_OWN_PROFILE_FRAME_SIG] = wire.sig
            it[KEY_OWN_PROFILE_FRAME_SIGNED] = wire.signed
        }

    suspend fun setOwnAvatarHash(value: String) = dataStore.edit { it[KEY_OWN_AVATAR_HASH] = value }

    /** Removes the stored own-avatar hash so [ownAvatarHash] emits null again (the user cleared their photo). */
    suspend fun clearOwnAvatarHash() = dataStore.edit { it.remove(KEY_OWN_AVATAR_HASH) }

    /**
     * Sets the own-avatar [hash] (null clears it) and stamps [avatarUpdatedAt] in one edit. The stamp is
     * what republishes the profile (`MeshManager.watchProfileChanges`), and two separate edits could be
     * cut off between them, leaving a new photo on this phone that no peer is told about (issue #26).
     */
    suspend fun setOwnAvatar(
        hash: String?,
        updatedAt: Long,
    ) = dataStore.edit {
        if (hash == null) it.remove(KEY_OWN_AVATAR_HASH) else it[KEY_OWN_AVATAR_HASH] = hash
        it[KEY_AVATAR_UPDATED_AT] = updatedAt
    }

    suspend fun setLastReadAt(
        conversationId: String,
        value: Long,
    ) = dataStore.edit { it[lastReadKey(conversationId)] = value }

    /** Blocks [nodeId]; also records the peer's [deviceTag] (when known) so the block survives a key reset. */
    override suspend fun block(
        nodeId: String,
        deviceTag: String?,
    ) {
        val now = clock()
        dataStore.edit { prefs ->
            val blocked = prefs[KEY_BLOCKED] ?: emptySet()
            // [KEY_BLOCKED_AT] (revision 180), for an id not yet in [KEY_BLOCKED]; one already there keeps its own.
            if (nodeId !in blocked) prefs[KEY_BLOCKED_AT] = BlockStarts.put(prefs[KEY_BLOCKED_AT] ?: emptySet(), nodeId, now)
            prefs[KEY_BLOCKED] = blocked + nodeId
            if (deviceTag != null) {
                prefs[KEY_BLOCKED_TAGS] = (prefs[KEY_BLOCKED_TAGS] ?: emptySet()) + deviceTag
            }
        }
    }

    /**
     * [KEY_BLOCKED_AT]'s time for [nodeId], on this phone's clock, or null when [nodeId] is not in [KEY_BLOCKED] or has
     * no kept time (read as [Long.MIN_VALUE] by `BlockedFrames.recordBeforeUnblock`).
     */
    override suspend fun blockedSince(nodeId: String): Long? {
        val prefs = dataStore.data.first()
        if (nodeId !in (prefs[KEY_BLOCKED] ?: emptySet())) return null
        return BlockStarts.of(prefs[KEY_BLOCKED_AT] ?: emptySet(), nodeId)
    }

    /** The block list's own state outside Room: the faces an unblock owes, the list last acted on (ADR 2026-11.nsbf). */
    val blockList: BlockListState by lazy { BlockListStore(dataStore) }

    /**
     * Unblocks [nodeId]; also clears its [deviceTag] (when known) so the device is no longer re-blocked. [beforeUnblock]
     * runs first, and when it fails nothing changes: false (what a block hides stays hidden, revision 180). True once
     * the lists are written.
     */
    suspend fun unblock(
        nodeId: String,
        deviceTag: String? = null,
    ): Boolean {
        runCatchingUnlessCancelled { beforeUnblock(nodeId) }.onFailure {
            Log.w(TAG, "beforeUnblock failed: ${it.javaClass.simpleName}")
            return false
        }
        dataStore.edit { prefs ->
            prefs[KEY_BLOCKED] = (prefs[KEY_BLOCKED] ?: emptySet()) - nodeId
            prefs[KEY_BLOCKED_AT] = BlockStarts.remove(prefs[KEY_BLOCKED_AT] ?: emptySet(), nodeId)
            if (deviceTag != null) {
                prefs[KEY_BLOCKED_TAGS] = (prefs[KEY_BLOCKED_TAGS] ?: emptySet()) - deviceTag
            }
        }
        return true
    }

    /**
     * Accepts [conversationId] out of the message-request queue (a DM peer id or a "g-…" group id), as the user's own
     * act: a card imported, a request accepted, the profile's Message. Clears any [commonsAccepts] mark in the same
     * edit, so the person counts as a direct contact from here on (ADR 2026-11.xp6d).
     */
    suspend fun accept(conversationId: String) =
        dataStore.edit {
            it[KEY_ACCEPTED] = (it[KEY_ACCEPTED] ?: emptySet()) + conversationId
            it[KEY_COMMONS_ACCEPTS] = (it[KEY_COMMONS_ACCEPTS] ?: emptySet()) - conversationId
            // An accepted group is not a declined one (#386): a stale entry would refuse it after a later chat delete.
            DeclinedGroupStore.liftIn(it, conversationId)
        }

    /**
     * Accepts a commons poster the first time the room shows them (`MeshManager.onCommonsMember`) and marks the accept
     * as the commons' in the same edit, so no crash leaves the accept without its mark. A commons-only accept never
     * makes a direct contact: whoever holds the invite grants commons reach (ADR 2026-11.xp6d).
     */
    suspend fun acceptFromCommons(nodeId: String) =
        dataStore.edit {
            if (nodeId !in (it[KEY_ACCEPTED] ?: emptySet())) {
                it[KEY_ACCEPTED] = (it[KEY_ACCEPTED] ?: emptySet()) + nodeId
                it[KEY_COMMONS_ACCEPTS] = (it[KEY_COMMONS_ACCEPTS] ?: emptySet()) + nodeId
            }
        }

    /**
     * The accepts that came from a commons ([acceptFromCommons]) and that the user has not made since ([accept]). A
     * mark on an id that is not accepted means nothing.
     */
    val commonsAccepts: Flow<Set<String>> = dataStore.data.map { it[KEY_COMMONS_ACCEPTS] ?: emptySet() }

    /**
     * Marks, once per install, the accepted ids among [members] (every `commons_members` node id) as commons accepts:
     * builds before ADR 2026-11.xp6d accepted commons posters without a mark. Idempotent; later calls do nothing.
     * `DirectContacts` runs it before every read, so nothing judges a direct contact on an unmarked set.
     */
    suspend fun backfillCommonsAccepts(members: Set<String>) =
        dataStore.edit {
            if (it[KEY_COMMONS_ACCEPTS_BACKFILLED] != true) {
                val accepted = it[KEY_ACCEPTED] ?: emptySet()
                it[KEY_COMMONS_ACCEPTS] = (it[KEY_COMMONS_ACCEPTS] ?: emptySet()) + (members intersect accepted)
                it[KEY_COMMONS_ACCEPTS_BACKFILLED] = true
            }
        }

    /** Whether [backfillCommonsAccepts] has run on this install. */
    suspend fun commonsAcceptsBackfilled(): Boolean = dataStore.data.first()[KEY_COMMONS_ACCEPTS_BACKFILLED] == true

    /**
     * Takes [conversationId] back out of the accepted set — [accept]'s inverse, and idempotent. Only a contact
     * removal calls it (`ContactRemover`, ADR 2026-09.adgd): the thread's next message is a request again.
     */
    suspend fun unaccept(conversationId: String) =
        dataStore.edit {
            it[KEY_ACCEPTED] = (it[KEY_ACCEPTED] ?: emptySet()) - conversationId
            it[KEY_COMMONS_ACCEPTS] = (it[KEY_COMMONS_ACCEPTS] ?: emptySet()) - conversationId
        }

    /**
     * The highest presence-key generation this identity has minted (ADR 2026-11.xp6d), 0 before the first. Carried in a
     * backup, so a restored phone never mints a number it used before; the key rows themselves are not carried.
     */
    suspend fun presenceKeyLastGeneration(): Long = dataStore.data.first()[KEY_PRESENCE_KEY_LAST_GENERATION] ?: 0L

    /** Records [generation] as [presenceKeyLastGeneration] before the key that carries it is used. */
    suspend fun setPresenceKeyLastGeneration(generation: Long) = dataStore.edit { it[KEY_PRESENCE_KEY_LAST_GENERATION] = generation }

    /** Fronts [emoji] in [recentReactions] — read-modify-write inside one edit, which DataStore serializes. */
    suspend fun recordReaction(emoji: String) =
        dataStore.edit { prefs ->
            val current = RecentReactions.decode(prefs[KEY_RECENT_REACTIONS])
            prefs[KEY_RECENT_REACTIONS] = RecentReactions.encode(RecentReactions.push(current, emoji))
        }

    /**
     * The intro driver's durable state (`IntroSync`): the peers an intro is pending with, and the
     * post-confirmation grace windows as `"<peerId>|<untilMillis>"` entries. Two small sets in the same
     * store as the accepted set — the ADR 028/037 posture for state that is a handful of ids, not rows.
     * [pendingIntroRequests] is the third (ADR 2026-11.sc3w): the pending peers whose intro was registered because the
     * user added them (a link imported, a code scanned), bare peer ids, so every copy of it asks to be added back. A
     * set of its own rather than a mark inside a `pending_intros` entry, which an older build would fail to parse.
     */
    val pendingIntros: Flow<Set<String>> = dataStore.data.map { it[KEY_PENDING_INTROS] ?: emptySet() }
    val introGrace: Flow<Set<String>> = dataStore.data.map { it[KEY_INTRO_GRACE] ?: emptySet() }
    val pendingIntroRequests: Flow<Set<String>> = dataStore.data.map { it[KEY_PENDING_INTRO_REQUESTS] ?: emptySet() }

    /** Replaces the intro sets in one write, so a driver transition can never leave them disagreeing. */
    suspend fun setIntroState(
        pending: Set<String>,
        grace: Set<String>,
        requests: Set<String>,
    ) = dataStore.edit {
        it[KEY_PENDING_INTROS] = pending
        it[KEY_INTRO_GRACE] = grace
        it[KEY_PENDING_INTRO_REQUESTS] = requests
    }

    /** The requests to add someone back that stand here, and the dismissed ones (ADR 2026-11.sc3w). */
    val contactRequests: ContactRequests by lazy { ContactRequestStore(dataStore) }

    /** The group requests the user deleted (#386). */
    val declined: DeclinedGroups by lazy { DeclinedGroupStore(dataStore) }

    override val declinedGroups: Flow<Map<String, Long>> get() = declined.declinedAt

    override suspend fun liftDeclinedGroup(
        groupId: String,
        declinedAt: Long,
    ) = declined.lift(groupId, declinedAt)

    suspend fun setContentFilteringEnabled(value: Boolean) = dataStore.edit { it[KEY_CONTENT_FILTERING] = value }

    suspend fun setLinkPreviewsEnabled(value: Boolean) = dataStore.edit { it[KEY_LINK_PREVIEWS] = value }

    suspend fun setTypingIndicatorsEnabled(value: Boolean) = dataStore.edit { it[KEY_TYPING_INDICATORS] = value }

    suspend fun setReadReceiptsEnabled(value: Boolean) = dataStore.edit { it[KEY_READ_RECEIPTS] = value }

    suspend fun setSecureScreens(value: Boolean) = dataStore.edit { it[PresetSetting.SECURE_SCREENS.key] = value }

    suspend fun setTranslationEnabled(value: Boolean) = dataStore.edit { it[KEY_TRANSLATION_ENABLED] = value }

    /** [code] for a language, null for Automatic ([translateTarget]). */
    suspend fun setTranslateTarget(code: String?) =
        dataStore.edit { if (code == null) it.remove(KEY_TRANSLATE_TARGET) else it[KEY_TRANSLATE_TARGET] = code }

    suspend fun setCoverFacesEnabled(value: Boolean) = dataStore.edit { it[KEY_COVER_FACES] = value }

    suspend fun setCallsRelayAll(value: Boolean) = dataStore.edit { it[KEY_CALLS_RELAY_ALL] = value }

    suspend fun setFieldLogEnabled(value: Boolean) = dataStore.edit { it[KEY_FIELD_LOG] = value }

    suspend fun setWearStatusEnabled(value: Boolean) = dataStore.edit { it[KEY_WEAR_STATUS] = value }

    suspend fun setOpenToChat(value: Boolean) = dataStore.edit { it[KEY_OPEN_TO_CHAT] = value }

    suspend fun setThemeMode(value: ThemeMode) = dataStore.edit { it[KEY_THEME_MODE] = value.name }

    /** Stores the palette and drops the old Material You switch, which only counted while no palette was stored. */
    suspend fun setColorPalette(value: ColorPalette) =
        dataStore.edit {
            it[KEY_COLOR_PALETTE] = value.name
            it.remove(KEY_DYNAMIC_COLOR)
        }

    suspend fun setPureBlack(value: Boolean) = dataStore.edit { it[KEY_PURE_BLACK] = value }

    suspend fun setChatTextSize(value: ChatTextSize) = dataStore.edit { it[KEY_CHAT_TEXT_SIZE] = value.name }

    suspend fun setChatPattern(value: ChatPattern) = dataStore.edit { it[KEY_CHAT_PATTERN] = value.name }

    suspend fun setBluetoothDownloadLimit(value: BluetoothDownloadLimit) = dataStore.edit { it[KEY_BT_DOWNLOAD_LIMIT] = value.name }

    /** Replaces the cue's named set and last-post stamp in one write (see [openToChatNamed]). */
    suspend fun setOpenToChatCueState(
        named: Set<String>,
        lastPostAt: Long,
    ) = dataStore.edit {
        it[KEY_OPEN_TO_CHAT_NAMED] = named
        it[KEY_OPEN_TO_CHAT_LAST_POST_AT] = lastPostAt
    }

    suspend fun setMeshEnabled(value: Boolean) = dataStore.edit { it[KEY_MESH_ENABLED] = value }

    /** Sets or (null) clears the mesh pause deadline — see [meshPausedUntil]. */
    suspend fun setMeshPausedUntil(value: Long?) =
        dataStore.edit {
            if (value != null) it[KEY_MESH_PAUSED_UNTIL] = value else it.remove(KEY_MESH_PAUSED_UNTIL)
        }

    /** Additive on purpose — see [ContributionJournal]: no read-before-write, so flushes can never race. */
    override suspend fun addContributions(
        passedAlong: Long,
        deliveredToRecipient: Long,
        now: Long,
    ) {
        dataStore.edit {
            it[KEY_CONTRIB_PASSED_ALONG] = (it[KEY_CONTRIB_PASSED_ALONG] ?: 0L) + passedAlong
            it[KEY_CONTRIB_HANDED_DIRECT] = (it[KEY_CONTRIB_HANDED_DIRECT] ?: 0L) + deliveredToRecipient
            if (it[KEY_CONTRIB_SINCE] == null) it[KEY_CONTRIB_SINCE] = now
        }
    }

    suspend fun setSpoolEnabled(value: Boolean) = dataStore.edit { it[KEY_SPOOL_ENABLED] = value }

    suspend fun setLoraEnabled(value: Boolean) = dataStore.edit { it[KEY_LORA_ENABLED] = value }

    suspend fun setDirectLinksEnabled(value: Boolean) = dataStore.edit { it[KEY_DIRECT_LINKS] = value }

    suspend fun setLoraDmEnabled(value: Boolean) = dataStore.edit { it[KEY_LORA_DM_ENABLED] = value }

    suspend fun setLoraRoomEnabled(value: Boolean) = dataStore.edit { it[KEY_LORA_ROOM_ENABLED] = value }

    /** Switches the MeshCore room on or off ([meshcoreRoomEnabled]): the peer of [setLoraRoomEnabled]. */
    suspend fun setMeshcoreRoomEnabled(value: Boolean) = dataStore.edit { it[KEY_MESHCORE_ROOM_ENABLED] = value }

    /**
     * Records the chosen Meshtastic board's address + name in one write so the row can never show a name without an
     * address: [bindBoard] for [BoardKind.MESHTASTIC].
     */
    suspend fun setLoraDevice(
        address: String,
        name: String,
    ) = bindBoard(BoardKind.MESHTASTIC, address, name)

    /**
     * Binds a board of [kind] in one edit ([BoardBindPolicy], ADR 2026-11.gsqu Stage 2). A different board has a different
     * node number and key, so this kind's last report is forgotten until the new board reports in, rather than advertise
     * a board this phone no longer holds; and v1 binds one board at a time, so the other kind's identity goes in the same
     * edit, while the shared switches and the other kind's setup record stay.
     */
    suspend fun bindBoard(
        kind: BoardKind,
        address: String,
        name: String,
    ) = dataStore.edit { BoardBindPolicy.bind(it, kind, address, name) }

    /**
     * The bound board reported its node number and, when the number is the key's CRC32, its key ([loraBoard]). One edit
     * on purpose: the profile republishes on every change to either, so writing them separately would flood
     * it twice for one board.
     *
     * [dialled] is the address the reporting session's plane was configured for. Given, the write lands only while
     * `lora_device_address` still equals it, checked inside the same edit: a session whose handshake finishes after the
     * board was forgotten ([clearLoraDevice]), replaced, or unbound by a cross-kind bind ([BoardBindPolicy]) must not
     * write the old board's node and key back, or the signed profile re-advertises `loraNode` / `loraKey` and
     * `CAP_LORA_DIRECT` for a board this phone no longer reads. Null writes unconditionally: the lab's boards, whose
     * plane is configured without a settings binding. Stage 5's MeshCore pubkey writer takes the same rule.
     */
    suspend fun setLoraBoard(
        node: Long,
        key: String?,
        dialled: String? = null,
    ) = dataStore.edit {
        if (dialled != null && it[KEY_LORA_ADDRESS] != dialled) return@edit
        it[KEY_LORA_NODE] = node
        if (key != null) it[KEY_LORA_KEY] = key else it.remove(KEY_LORA_KEY)
    }

    /**
     * Forgets the bound MeshCore board at [address] in one edit ([MeshcoreForgetPolicy.forget], ADR 2026-11.gsqu's Stage 7
     * amendment): its identity and claim, and the plane switched off. A no-op once another board is bound there.
     */
    suspend fun forgetMeshcoreBoard(address: String) {
        dataStore.edit { MeshcoreForgetPolicy.forget(it, address, KEY_LORA_ENABLED) }
    }

    /** Withdraws the bound MeshCore board's claim in one edit, the binding kept ([MeshcoreForgetPolicy.withdrawClaim]). */
    suspend fun withdrawMeshcoreClaim(address: String) {
        dataStore.edit { MeshcoreForgetPolicy.withdrawClaim(it, address) }
    }

    /** Forgets the chosen board (and disables the plane, since it has nothing to bind to). */
    suspend fun clearLoraDevice() =
        dataStore.edit {
            it.remove(KEY_LORA_ADDRESS)
            it.remove(KEY_LORA_NAME)
            it.remove(KEY_LORA_NODE)
            it.remove(KEY_LORA_KEY)
            it[KEY_LORA_ENABLED] = false
            // The setup record is about *that* board; keeping it would offer a restore for hardware this
            // device no longer knows, and would hand its intervals to whatever board is bound next.
            it.remove(KEY_LORA_SETUP_ADDRESS)
            it.remove(KEY_LORA_PRIOR_NODE_INFO)
            it.remove(KEY_LORA_PRIOR_POSITION)
            it.remove(KEY_LORA_PRIOR_SMART)
            it.remove(KEY_LORA_PRIOR_TELEMETRY)
            it.remove(KEY_LORA_PRIOR_REBROADCAST)
            it.remove(KEY_LORA_PRIOR_LONG_NAME)
            it.remove(KEY_LORA_PRIOR_SHORT_NAME)
            it.remove(KEY_LORA_PRIOR_CHANNEL_NUM)
        }

    suspend fun setLoraChannelIndex(index: Int) = dataStore.edit { it[KEY_LORA_CHANNEL] = index }

    /** Sets [debugBleLinkCap]; null, or the shipped budget and above, clears it. */
    suspend fun setDebugBleLinkCap(cap: Int?) =
        dataStore.edit {
            if (cap == null || cap >= PromotionConfig.DEFAULT_MAX_LINKS) {
                it.remove(KEY_DEBUG_BLE_LINK_CAP)
            } else {
                it[KEY_DEBUG_BLE_LINK_CAP] = cap.coerceAtLeast(0)
            }
        }

    /** Sets [debugNanOff]; on (false) clears the key. */
    suspend fun setDebugNanOff(off: Boolean) =
        dataStore.edit {
            if (off) {
                it[KEY_DEBUG_NAN_OFF] = true
            } else {
                it.remove(KEY_DEBUG_NAN_OFF)
            }
        }

    /** Sets [debugWalkieClips]; off clears the key. */
    suspend fun setDebugWalkieClips(on: Boolean) =
        dataStore.edit {
            if (on) {
                it[KEY_DEBUG_WALKIE_CLIPS] = true
            } else {
                it.remove(KEY_DEBUG_WALKIE_CLIPS)
            }
        }

    /** Sets [debugDevView]; off clears the key. */
    suspend fun setDebugDevView(on: Boolean) =
        dataStore.edit {
            if (on) {
                it[KEY_DEBUG_DEV_VIEW] = true
            } else {
                it.remove(KEY_DEBUG_DEV_VIEW)
            }
        }

    /** Sets [debugDirectCallsOff]; on (false) clears the key. */
    suspend fun setDebugDirectCallsOff(off: Boolean) =
        dataStore.edit {
            if (off) {
                it[KEY_DEBUG_DIRECT_CALLS_OFF] = true
            } else {
                it.remove(KEY_DEBUG_DIRECT_CALLS_OFF)
            }
        }

    /** Sets [debugBleBlindAdvert]; null clears it back to [DEBUG_BLIND_ADVERT_DEFAULT]. */
    suspend fun setDebugBleBlindAdvert(on: Boolean?) =
        dataStore.edit {
            if (on == null) it.remove(KEY_DEBUG_BLE_BLIND_ADVERT) else it[KEY_DEBUG_BLE_BLIND_ADVERT] = on
        }

    /** Sets [debugPostQuantum]; null clears it back to the build's default. */
    suspend fun setDebugPostQuantum(on: Boolean?) =
        dataStore.edit {
            if (on == null) it.remove(KEY_DEBUG_POST_QUANTUM) else it[KEY_DEBUG_POST_QUANTUM] = on
        }

    /** Sets [debugBlePhyMode]. */
    suspend fun setDebugBlePhyMode(mode: CodedPhyMode) = dataStore.edit { it[KEY_DEBUG_BLE_PHY_MODE] = mode.wire }

    /** Records the LoRa plane's limiters; see [loraPlaneState]. */
    suspend fun setLoraPlaneState(json: String) = setPlaneState(BoardKind.MESHTASTIC, json)

    /** Records [kind]'s plane limiters; see [planeState]. */
    suspend fun setPlaneState(
        kind: BoardKind,
        json: String,
    ) = dataStore.edit { it[BoardKeys.of(kind).planeState] = json }

    /** Records a board as set up for Knit, along with the intervals a restore must put back. */
    suspend fun setLoraBoardSetup(board: KnitBoardSetup) =
        dataStore.edit {
            it[KEY_LORA_SETUP_ADDRESS] = board.address
            it[KEY_LORA_PRIOR_NODE_INFO] = board.nodeInfoSecs
            it[KEY_LORA_PRIOR_POSITION] = board.positionSecs
            it[KEY_LORA_PRIOR_SMART] = board.smartPosition
            it[KEY_LORA_PRIOR_TELEMETRY] = board.telemetrySecs
            it[KEY_LORA_PRIOR_REBROADCAST] = board.rebroadcastMode
            it[KEY_LORA_PRIOR_LONG_NAME] = board.longName
            it[KEY_LORA_PRIOR_SHORT_NAME] = board.shortName
            it[KEY_LORA_PRIOR_CHANNEL_NUM] = board.channelNum
        }

    /** Forgets the setup record — after a restore, or when the board itself is forgotten. */
    suspend fun clearLoraBoardSetup() =
        dataStore.edit {
            it.remove(KEY_LORA_SETUP_ADDRESS)
            it.remove(KEY_LORA_PRIOR_NODE_INFO)
            it.remove(KEY_LORA_PRIOR_POSITION)
            it.remove(KEY_LORA_PRIOR_SMART)
            it.remove(KEY_LORA_PRIOR_TELEMETRY)
            it.remove(KEY_LORA_PRIOR_REBROADCAST)
            it.remove(KEY_LORA_PRIOR_LONG_NAME)
            it.remove(KEY_LORA_PRIOR_SHORT_NAME)
            it.remove(KEY_LORA_PRIOR_CHANNEL_NUM)
        }

    /**
     * Records consent and enables the plane in **one** write, so the two can never disagree: a crash
     * between two edits would otherwise leave a device either consented-but-off (harmless) or, if the
     * order were reversed, relaying without having recorded that the disclosure was accepted.
     */
    suspend fun acceptSpoolConsent() =
        dataStore.edit {
            it[KEY_SPOOL_CONSENTED] = true
            it[KEY_SPOOL_ENABLED] = true
        }

    /** Records that the user accepted the disclosure behind [meshtasticPostConsented]. */
    suspend fun acceptMeshtasticPostConsent() = dataStore.edit { it[KEY_MESHTASTIC_POST_CONSENTED] = true }

    /**
     * Records that the user accepted the disclosure behind [meshcorePostConsented], in one edit with whether its position line
     * was shown ([meshcorePostConsentPosition]); a consent without the line never clears one given with it.
     */
    suspend fun acceptMeshcorePostConsent(
        withPosition: Boolean = false,
        withCustomName: Boolean = false,
    ) = dataStore.edit {
        it[KEY_MESHCORE_POST_CONSENTED] = true
        if (withPosition) it[KEY_MESHCORE_POST_CONSENT_POSITION] = true
        if (withCustomName) it[KEY_MESHCORE_POST_CONSENT_CUSTOM_NAME] = true
    }

    /**
     * Records that the user saw the custom-name disclosure in Knit's rename dialog (ADR 2026-11.f4d3), so a consent already
     * given covers the new name; it gives no consent of its own (the sheet still asks one who never posted).
     */
    suspend fun acceptMeshcoreCustomNameDisclosure() = dataStore.edit { it[KEY_MESHCORE_POST_CONSENT_CUSTOM_NAME] = true }

    /**
     * Ends what [meshcorePostConsentCustomName] covered (ADR 2026-11.f4d3, security-reviewer): the bound board is under its
     * `Knit abcd` default again, so the next name away from it — Knit's or any other app's — asks again, as the first did.
     * The post consent itself stands. DataStore skips the write when the bit is already clear.
     */
    suspend fun clearMeshcoreCustomNameConsent() = dataStore.edit { it.remove(KEY_MESHCORE_POST_CONSENT_CUSTOM_NAME) }

    /** Records that the user accepted the disclosure behind [locationShareConsented]. */
    suspend fun acceptLocationShareConsent() = dataStore.edit { it[KEY_LOCATION_SHARE_CONSENTED] = true }

    /** Records that the user accepted the disclosure behind [directTransferConsented]. */
    suspend fun acceptDirectTransferConsent() = dataStore.edit { it[KEY_DIRECT_TRANSFER_CONSENTED] = true }

    /** Records that onboarding's welcome and name pages have been shown — see [onboardingSeen]. */
    suspend fun markOnboardingSeen() = dataStore.edit { it[KEY_ONBOARDING_SEEN] = true }

    /** The restore's first-start hooks ran — see [restorePending]. */
    suspend fun clearRestorePending() = dataStore.edit { it.remove(KEY_RESTORE_PENDING) }

    override suspend fun setCloneSeenAt(value: Long) {
        dataStore.edit { it[KEY_CLONE_SEEN_AT] = value }
    }

    /** The user dismissed the clone banner at [value] — see [cloneDismissedAt]. */
    suspend fun setCloneDismissedAt(value: Long) = dataStore.edit { it[KEY_CLONE_DISMISSED_AT] = value }

    /** The person closed the peer-update hint for [versionCode] — see [peerUpdateDismissedVersion]. */
    suspend fun dismissPeerUpdate(versionCode: Long) =
        dataStore.edit { it[KEY_PEER_UPDATE_DISMISSED] = maxOf(it[KEY_PEER_UPDATE_DISMISSED] ?: 0L, versionCode) }

    /**
     * Seeds the shipped default spools (`res/values/spools.xml`) into [spoolUrls] exactly once, marking
     * the install as seeded so a **removal sticks**. A default the app kept re-adding would not be a
     * default, it would be a policy — and this list decides which third parties see a conversation's
     * traffic pattern, so the user's edit has to be the last word.
     *
     * Idempotent and safe to call on every start. Seeding a URL does not use it: the plane stays off
     * until [spoolEnabled] is set, so a fresh install still opens no socket.
     */
    suspend fun seedDefaultSpools(defaults: List<String>) =
        dataStore.edit { prefs ->
            // Nothing to seed while the plane is dark, and — because the seeded marker is not written
            // either — the defaults still land on the first run of the build that un-hides it, which is
            // the first run where the user can actually see and edit the list.
            if (!BuildConfig.INTERNET_PLANE) return@edit
            if (prefs[KEY_SPOOL_SEEDED] == true) return@edit
            prefs[KEY_SPOOL_SEEDED] = true
            if (defaults.isNotEmpty()) prefs[KEY_SPOOL_URLS] = (prefs[KEY_SPOOL_URLS] ?: emptySet()) + defaults
        }

    /**
     * Moves a renamed house relay's settings to its current host name ([RelayRename], ADR 2026-10.qpja). Idempotent and
     * run on every start, so a restore that brings the former name back is moved on the next; a phone with nothing under
     * a former name reads once and writes nothing.
     */
    suspend fun renameRelays() {
        if (!RelayRename.needed(dataStore.data.first())) return
        dataStore.edit { RelayRename.apply(it) }
    }

    /** Adds a spool URL to sync against (idempotent — the setting is a set, not a list). */
    suspend fun addSpoolUrl(url: String) = dataStore.edit { it[KEY_SPOOL_URLS] = (it[KEY_SPOOL_URLS] ?: emptySet()) + url }

    /**
     * Removes a spool URL, and clears any parked flag it carried in the same write.
     *
     * The two must move together: a stale flag left behind would make a later re-add of the same address
     * come back silently switched off, which reads as the app ignoring the user's action.
     */
    suspend fun removeSpoolUrl(url: String) =
        dataStore.edit {
            it[KEY_SPOOL_URLS] = (it[KEY_SPOOL_URLS] ?: emptySet()) - url
            it[KEY_SPOOL_DISABLED] = (it[KEY_SPOOL_DISABLED] ?: emptySet()) - url
        }

    /**
     * The entitlement tickets this device holds, one per spool host name (experimental, docs/VOICE_CALLS.md §2.6, ADR
     * 2026-10.xkp4). Kept here beside [spoolUrls] and its `?k=` tokens, and protected the same way (ADR
     * 2026-09.66cw): app-private, excluded from Auto Backup and device transfer with the whole DataStore, and — unlike
     * a token — kept out of a Knit backup too (`SettingsKeys.TRANSIENT_PREFIXES`), since a ticket is a day's grant to
     * this phone's account, not a setting the person carries. Two keys per host: the ticket's text and the verdict
     * its last answer left.
     */
    override val spoolTickets: Flow<Map<String, StoredSpoolTicket>> =
        dataStore.data.map { prefs ->
            prefs
                .asMap()
                .entries
                .mapNotNull { (key, value) ->
                    if (!key.name.startsWith(SettingsKeys.SPOOL_TICKET_PREFIX)) return@mapNotNull null
                    val host = key.name.removePrefix(SettingsKeys.SPOOL_TICKET_PREFIX)
                    val text = value as? String ?: return@mapNotNull null
                    host to StoredSpoolTicket(text, prefs[SettingsKeys.spoolTicketVerdictKey(host)])
                }.toMap()
        }

    override suspend fun putSpoolTicket(
        host: String,
        text: String,
    ) {
        dataStore.edit {
            it[SettingsKeys.spoolTicketKey(host)] = text
            it.remove(SettingsKeys.spoolTicketVerdictKey(host))
        }
    }

    override suspend fun removeSpoolTicket(host: String) {
        dataStore.edit {
            it.remove(SettingsKeys.spoolTicketKey(host))
            it.remove(SettingsKeys.spoolTicketVerdictKey(host))
        }
    }

    override suspend fun answerSpoolTicket(
        host: String,
        text: String,
        verdict: String?,
        drop: Boolean,
    ) {
        dataStore.edit {
            if (it[SettingsKeys.spoolTicketKey(host)] != text) return@edit
            when {
                drop -> {
                    it.remove(SettingsKeys.spoolTicketKey(host))
                    it.remove(SettingsKeys.spoolTicketVerdictKey(host))
                }

                verdict == null -> {
                    it.remove(SettingsKeys.spoolTicketVerdictKey(host))
                }

                else -> {
                    it[SettingsKeys.spoolTicketVerdictKey(host)] = verdict
                }
            }
        }
    }

    /** Hides the room's relay notice for good. See [relayRoomNoticeDismissed]; there is no un-dismiss. */
    suspend fun dismissRelayRoomNotice() = dataStore.edit { it[KEY_RELAY_ROOM_NOTICE_DISMISSED] = true }

    /** The user closed the What's New card or opened the screen while [id] was the newest announcement. */
    suspend fun markWhatsNewSeen(id: String) = dataStore.edit { it[KEY_WHATS_NEW_SEEN] = id }

    /**
     * One visit to the chat list while [id] is the newest announcement: the first stamps when the card went
     * up, every one counts toward its retirement. One edit, so two visits cannot lose a count, and a no-op
     * once [id] is seen.
     */
    suspend fun noteWhatsNewOpen(
        id: String,
        now: Long,
    ) = dataStore.edit {
        if (it[KEY_WHATS_NEW_SEEN] == id) return@edit
        if (it[KEY_WHATS_NEW_SHOWN] == id) {
            it[KEY_WHATS_NEW_OPENS] = (it[KEY_WHATS_NEW_OPENS] ?: 0) + 1
        } else {
            it[KEY_WHATS_NEW_SHOWN] = id
            it[KEY_WHATS_NEW_SHOWN_AT] = now
            it[KEY_WHATS_NEW_OPENS] = 1
        }
    }

    /** Parks or un-parks one configured relay. See [disabledSpoolUrls]; the plane's own switch is [setSpoolEnabled]. */
    suspend fun setSpoolUrlEnabled(
        url: String,
        enabled: Boolean,
    ) = dataStore.edit {
        val parked = it[KEY_SPOOL_DISABLED] ?: emptySet()
        it[KEY_SPOOL_DISABLED] = if (enabled) parked - url else parked + url
    }

    /** Dynamic per-conversation read-watermark key, e.g. "last_read_nearby" / "last_read_<nodeId>". */
    private fun lastReadKey(conversationId: String) = longPreferencesKey(LAST_READ_PREFIX + conversationId)

    /**
     * The spool plane's re-seal marks ([SettingsKeys.SPOOL_RESEAL_MARKS], `ScopeSync`'s `ResealMarks`): message ids whose
     * re-seal is held and not yet taken by every relay of its placement. Ids only; phone-bound, never in a backup.
     */
    suspend fun resealMarks(): Set<String> = dataStore.data.first()[KEY_SPOOL_RESEAL_MARKS].orEmpty()

    /** Adds [ids] to the re-seal marks, in one write. */
    suspend fun addResealMarks(ids: Collection<String>) {
        if (ids.isEmpty()) return
        dataStore.edit { it[KEY_SPOOL_RESEAL_MARKS] = it[KEY_SPOOL_RESEAL_MARKS].orEmpty() + ids }
    }

    /** Removes [ids] from the re-seal marks and from the start-re-sealed set, in one write; a key goes once it is empty. */
    suspend fun removeResealMarks(ids: Collection<String>) {
        if (ids.isEmpty()) return
        dataStore.edit {
            it.removeFrom(KEY_SPOOL_RESEAL_MARKS, ids)
            it.removeFrom(KEY_SPOOL_RESEAL_RESTARTED, ids)
        }
    }

    /** The marked ids a start has re-sealed once ([SettingsKeys.SPOOL_RESEAL_RESTARTED]). */
    suspend fun resealRestarted(): Set<String> = dataStore.data.first()[KEY_SPOOL_RESEAL_RESTARTED].orEmpty()

    /** Adds [ids] to the start-re-sealed set, in one write. */
    suspend fun addResealRestarted(ids: Collection<String>) {
        if (ids.isEmpty()) return
        dataStore.edit { it[KEY_SPOOL_RESEAL_RESTARTED] = it[KEY_SPOOL_RESEAL_RESTARTED].orEmpty() + ids }
    }

    /** Removes [ids] from the start-re-sealed set alone, in one write. */
    suspend fun removeResealRestarted(ids: Collection<String>) {
        if (ids.isEmpty()) return
        dataStore.edit { it.removeFrom(KEY_SPOOL_RESEAL_RESTARTED, ids) }
    }

    private fun MutablePreferences.removeFrom(
        key: Preferences.Key<Set<String>>,
        ids: Collection<String>,
    ) {
        val left = this[key].orEmpty() - ids.toSet()
        if (left.isEmpty()) remove(key) else this[key] = left
    }

    private companion object {
        const val TAG = "SettingsStore"

        const val LAST_READ_PREFIX = "last_read_"

        val KEY_NAME = stringPreferencesKey("display_name")
        val KEY_STATUS = stringPreferencesKey("status")
        val KEY_AVATAR_UPDATED_AT = longPreferencesKey("avatar_updated_at")
        val KEY_PROFILE_VERSION = longPreferencesKey("profile_version")
        val KEY_PROFILE_PUBLISHED_AT = longPreferencesKey("profile_published_at")
        val KEY_OWN_PROFILE_CAPABILITIES = longPreferencesKey("own_profile_capabilities")

        // "own_profile_frame" is a backup-transient prefix; it must never shorten to "own_profile", which the carried
        // capabilities key above starts with.
        val KEY_OWN_PROFILE_FRAME_SIG = byteArrayPreferencesKey("own_profile_frame_sig")
        val KEY_OWN_PROFILE_FRAME_SIGNED = byteArrayPreferencesKey("own_profile_frame_signed")
        val KEY_OWN_AVATAR_HASH = stringPreferencesKey("own_avatar_hash")
        val KEY_BLOCKED = stringSetPreferencesKey("blocked_node_ids")
        val KEY_BLOCKED_TAGS = stringSetPreferencesKey("blocked_device_tags")

        /** [blockedSince]'s store (revision 180), `<node id>=<millis>`; an id may have none. */
        val KEY_BLOCKED_AT = stringSetPreferencesKey("blocked_since")
        val KEY_ACCEPTED = stringSetPreferencesKey("accepted_conversations")
        val KEY_COMMONS_ACCEPTS = stringSetPreferencesKey("commons_accepts")
        val KEY_COMMONS_ACCEPTS_BACKFILLED = booleanPreferencesKey("commons_accepts_backfilled")
        val KEY_PRESENCE_KEY_LAST_GENERATION = longPreferencesKey("presence_key_last_generation")
        val KEY_PENDING_INTROS = stringSetPreferencesKey("pending_intros")
        val KEY_INTRO_GRACE = stringSetPreferencesKey("intro_grace")
        val KEY_PENDING_INTRO_REQUESTS = stringSetPreferencesKey("pending_intro_requests")
        val KEY_CONTENT_FILTERING = booleanPreferencesKey("content_filtering_enabled")
        val KEY_LINK_PREVIEWS = PresetSetting.LINK_PREVIEWS.key
        val KEY_TYPING_INDICATORS = PresetSetting.TYPING_INDICATORS.key
        val KEY_READ_RECEIPTS = PresetSetting.READ_RECEIPTS.key
        val KEY_TRANSLATE_TARGET = stringPreferencesKey("translate_target")
        val KEY_TRANSLATION_ENABLED = PresetSetting.TRANSLATION.key
        val KEY_COVER_FACES = PresetSetting.COVER_FACES.key
        val KEY_CALLS_RELAY_ALL = booleanPreferencesKey("calls_relay_all")
        val KEY_FIELD_LOG = booleanPreferencesKey("field_log_enabled")
        val KEY_WEAR_STATUS = booleanPreferencesKey("wear_status_enabled")
        val KEY_OPEN_TO_CHAT = booleanPreferencesKey("open_to_chat")
        val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        val KEY_COLOR_PALETTE = stringPreferencesKey("color_palette")
        val KEY_PURE_BLACK = booleanPreferencesKey("pure_black")
        val KEY_CHAT_TEXT_SIZE = stringPreferencesKey("chat_text_size")
        val KEY_CHAT_PATTERN = stringPreferencesKey("chat_pattern")
        val KEY_BT_DOWNLOAD_LIMIT = PresetSetting.BLUETOOTH_DOWNLOAD_LIMIT.key
        val KEY_OPEN_TO_CHAT_NAMED = stringSetPreferencesKey("open_to_chat_named")
        val KEY_OPEN_TO_CHAT_LAST_POST_AT = longPreferencesKey("open_to_chat_last_post_at")
        val KEY_MESH_ENABLED = booleanPreferencesKey("mesh_enabled")
        val KEY_MESH_PAUSED_UNTIL = longPreferencesKey("mesh_pause_until")
        val KEY_CONTRIB_PASSED_ALONG = longPreferencesKey("contrib_passed_along")
        val KEY_CONTRIB_HANDED_DIRECT = longPreferencesKey("contrib_handed_direct")
        val KEY_CONTRIB_SINCE = longPreferencesKey("contrib_since")
        val KEY_SPOOL_ENABLED = booleanPreferencesKey(SettingsKeys.SPOOL_ENABLED)
        val KEY_SPOOL_URLS = stringSetPreferencesKey(SettingsKeys.SPOOL_URLS)
        val KEY_SPOOL_RESEAL_MARKS = stringSetPreferencesKey(SettingsKeys.SPOOL_RESEAL_MARKS)
        val KEY_SPOOL_RESEAL_RESTARTED = stringSetPreferencesKey(SettingsKeys.SPOOL_RESEAL_RESTARTED)
        val KEY_SPOOL_DISABLED = stringSetPreferencesKey(SettingsKeys.SPOOL_URLS_DISABLED)
        val KEY_SPOOL_SEEDED = booleanPreferencesKey(SettingsKeys.SPOOL_DEFAULTS_SEEDED)
        val KEY_SPOOL_CONSENTED = booleanPreferencesKey(SettingsKeys.SPOOL_CONSENTED)
        val KEY_MESHTASTIC_POST_CONSENTED = booleanPreferencesKey("meshtastic_post_consented")
        val KEY_LOCATION_SHARE_CONSENTED = booleanPreferencesKey("location_share_consented")
        val KEY_DIRECT_TRANSFER_CONSENTED = booleanPreferencesKey("direct_transfer_consented")
        val KEY_ONBOARDING_SEEN = booleanPreferencesKey(SettingsKeys.ONBOARDING_SEEN)
        val KEY_RESTORE_PENDING = booleanPreferencesKey(SettingsKeys.RESTORE_PENDING)
        val KEY_CLONE_SEEN_AT = longPreferencesKey("clone_seen_at")
        val KEY_CLONE_DISMISSED_AT = longPreferencesKey("clone_dismissed_at")
        val KEY_PEER_UPDATE_DISMISSED = longPreferencesKey("peer_update_dismissed_version")
        val KEY_RELAY_ROOM_NOTICE_DISMISSED = booleanPreferencesKey("relay_room_notice_dismissed")
        val KEY_WHATS_NEW_SEEN = stringPreferencesKey("whats_new_seen")
        val KEY_WHATS_NEW_SHOWN = stringPreferencesKey("whats_new_shown")
        val KEY_WHATS_NEW_SHOWN_AT = longPreferencesKey("whats_new_shown_at")
        val KEY_WHATS_NEW_OPENS = intPreferencesKey("whats_new_opens")
        val KEY_LORA_ENABLED = booleanPreferencesKey("lora_enabled")
        val KEY_DIRECT_LINKS = booleanPreferencesKey("direct_links_enabled")
        val KEY_LORA_DM_ENABLED = booleanPreferencesKey("lora_dm_enabled")
        val KEY_LORA_ROOM_ENABLED = booleanPreferencesKey("lora_room_enabled")
        val KEY_LORA_ADDRESS = BoardKeys.MESHTASTIC.address
        val KEY_LORA_NAME = BoardKeys.MESHTASTIC.name
        val KEY_LORA_CHANNEL = intPreferencesKey("lora_channel_index")
        val KEY_DEBUG_BLE_LINK_CAP = intPreferencesKey("debug_ble_link_cap")
        val KEY_DEBUG_BLE_PHY_MODE = stringPreferencesKey("debug_ble_phy_mode")
        val KEY_DEBUG_BLE_BLIND_ADVERT = booleanPreferencesKey("debug_ble_blind_advert")

        /** What [debugBleBlindAdvert] reads in a debug build with nothing stored: on since step 6's bridge action. */
        const val DEBUG_BLIND_ADVERT_DEFAULT = true
        val KEY_DEBUG_NAN_OFF = booleanPreferencesKey("debug_nan_off")
        val KEY_DEBUG_POST_QUANTUM = booleanPreferencesKey("debug_post_quantum")
        val KEY_DEBUG_DIRECT_CALLS_OFF = booleanPreferencesKey("debug_direct_calls_off")
        val KEY_DEBUG_WALKIE_CLIPS = booleanPreferencesKey("debug_walkie_clips")
        val KEY_DEBUG_DEV_VIEW = booleanPreferencesKey("debug_dev_view")
        val KEY_LORA_NODE = BoardKeys.LORA_NODE
        val KEY_LORA_KEY = BoardKeys.LORA_KEY
        val KEY_LORA_SETUP_ADDRESS = stringPreferencesKey("lora_setup_address")
        val KEY_LORA_PRIOR_NODE_INFO = intPreferencesKey("lora_prior_node_info_secs")
        val KEY_LORA_PRIOR_POSITION = intPreferencesKey("lora_prior_position_secs")
        val KEY_LORA_PRIOR_SMART = booleanPreferencesKey("lora_prior_smart_position")
        val KEY_LORA_PRIOR_TELEMETRY = intPreferencesKey("lora_prior_telemetry_secs")
        val KEY_LORA_PRIOR_REBROADCAST = intPreferencesKey("lora_prior_rebroadcast_mode")
        val KEY_LORA_PRIOR_CHANNEL_NUM = intPreferencesKey("lora_prior_channel_num")
        val KEY_LORA_PRIOR_LONG_NAME = stringPreferencesKey("lora_prior_long_name")
        val KEY_LORA_PRIOR_SHORT_NAME = stringPreferencesKey("lora_prior_short_name")
        val KEY_MESHCORE_ROOM_ENABLED = booleanPreferencesKey(SettingsKeys.MESHCORE_ROOM_ENABLED)
        val KEY_MESHCORE_POST_CONSENTED = booleanPreferencesKey(SettingsKeys.MESHCORE_POST_CONSENTED)
        val KEY_MESHCORE_POST_CONSENT_POSITION = booleanPreferencesKey(SettingsKeys.MESHCORE_POST_CONSENT_POSITION)
        val KEY_MESHCORE_POST_CONSENT_CUSTOM_NAME = booleanPreferencesKey(SettingsKeys.MESHCORE_POST_CONSENT_CUSTOM_NAME)
        val KEY_RECENT_REACTIONS = stringPreferencesKey("recent_reactions")
    }
}

/** [SettingsStore.KEY_BLOCKED_AT]'s stored form ([SettingsStore.blockedSince]): one `<node id>=<millis>` string per id. */
internal object BlockStarts {
    private const val SEP = '='

    fun put(
        entries: Set<String>,
        nodeId: String,
        at: Long,
    ): Set<String> = remove(entries, nodeId) + "$nodeId$SEP$at"

    fun remove(
        entries: Set<String>,
        nodeId: String,
    ): Set<String> = entries.filterNot { it.substringBefore(SEP) == nodeId }.toSet()

    fun of(
        entries: Set<String>,
        nodeId: String,
    ): Long? = entries.firstOrNull { it.substringBefore(SEP) == nodeId }?.substringAfter(SEP)?.toLongOrNull()
}
