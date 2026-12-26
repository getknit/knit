package app.getknit.knit.ui

import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavOptionsBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.getknit.knit.BuildConfig
import app.getknit.knit.R
import app.getknit.knit.badge.PeerBadges
import app.getknit.knit.contacts.ContactRemovals
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.di.CALL_SETTINGS_WIRED
import app.getknit.knit.di.DEV_VIEW_WIRED
import app.getknit.knit.di.PTT_WIRED
import app.getknit.knit.di.STICKER_PACKS_WIRED
import app.getknit.knit.legal.License
import app.getknit.knit.mesh.MeshController
import app.getknit.knit.mesh.MeshService
import app.getknit.knit.mesh.MeshStartGate
import app.getknit.knit.mesh.spool.SpoolUrl
import app.getknit.knit.moderation.MlTextModerator
import app.getknit.knit.notifications.ConversationGate
import app.getknit.knit.ptt.PttPins
import app.getknit.knit.review.ReviewPrompter
import app.getknit.knit.ui.about.AboutScreen
import app.getknit.knit.ui.about.LicenseTextScreen
import app.getknit.knit.ui.about.LicensesScreen
import app.getknit.knit.ui.addcontact.AddContactScreen
import app.getknit.knit.ui.addcontact.ContactCardInbox
import app.getknit.knit.ui.backup.BackupScreen
import app.getknit.knit.ui.blocked.BlockedUsersScreen
import app.getknit.knit.ui.callsettings.CallSettingsScreen
import app.getknit.knit.ui.chat.ChatScreen
import app.getknit.knit.ui.chat.MessageDetailsScreen
import app.getknit.knit.ui.chatlist.ChatListScreen
import app.getknit.knit.ui.commons.CommonsDetailsScreen
import app.getknit.knit.ui.components.LocalPeerBadges
import app.getknit.knit.ui.contacts.ContactsScreen
import app.getknit.knit.ui.devview.EventConsoleScreen
import app.getknit.knit.ui.devview.MeshHud
import app.getknit.knit.ui.devview.rememberDevViewOn
import app.getknit.knit.ui.diagnostics.CrashLogScreen
import app.getknit.knit.ui.diagnostics.DiagnosticsScreen
import app.getknit.knit.ui.diagnostics.FieldLogScreen
import app.getknit.knit.ui.donate.DonateScreen
import app.getknit.knit.ui.group.GroupDetailsScreen
import app.getknit.knit.ui.lora.LoraRadioScreen
import app.getknit.knit.ui.media.ChatMediaScreen
import app.getknit.knit.ui.onboarding.OnboardingScreen
import app.getknit.knit.ui.preset.StartingPointScreen
import app.getknit.knit.ui.profile.ProfileDetailsScreen
import app.getknit.knit.ui.profile.ProfileScreen
import app.getknit.knit.ui.ptt.PttSettingsScreen
import app.getknit.knit.ui.ptt.PttTargetScreen
import app.getknit.knit.ui.relay.InternetRelayScreen
import app.getknit.knit.ui.relay.RelayDetailScreen
import app.getknit.knit.ui.relay.RelayInviteInbox
import app.getknit.knit.ui.requests.MessageRequestsScreen
import app.getknit.knit.ui.review.RateReviewDialog
import app.getknit.knit.ui.review.ReviewPromptInbox
import app.getknit.knit.ui.search.SearchScreen
import app.getknit.knit.ui.settings.AppearanceScreen
import app.getknit.knit.ui.settings.BackgroundRunningScreen
import app.getknit.knit.ui.settings.ChatSettingsScreen
import app.getknit.knit.ui.settings.SettingsScreen
import app.getknit.knit.ui.share.ShareInbox
import app.getknit.knit.ui.share.ShareTargetScreen
import app.getknit.knit.ui.stickers.StickerPacksScreen
import app.getknit.knit.ui.theme.KnitMotion
import app.getknit.knit.ui.theme.LocalReduceMotion
import app.getknit.knit.ui.whatsnew.WhatsNew
import app.getknit.knit.ui.whatsnew.WhatsNewScreen
import app.getknit.knit.ui.yourmesh.YourMeshScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

// How far a screen slides as it fades: a twenty-fourth of the width. Enough to give the fade a direction
// (forward goes left, Back comes from the left), far too little to read as a page turn.
private const val NAV_SLIDE_DIVISOR = 24

internal object Routes {
    const val ONBOARDING = "onboarding"
    const val CHAT_LIST = "chatlist"
    const val CONTACTS = "contacts"
    const val SETTINGS = "settings"
    const val CHAT_SETTINGS = "chatSettings"
    const val APPEARANCE = "appearance"
    const val STICKER_PACKS = "stickerPacks"
    const val STARTING_POINT = "startingPoint"
    const val BACKGROUND_RUNNING = "backgroundRunning"
    const val PROFILE = "profile"
    const val DIAGNOSTICS = "diagnostics"

    // The developer view's event console (ADR 2026-10.s7wg); registered only where the view is wired.
    const val DEV_CONSOLE = "devConsole"
    const val YOUR_MESH = "yourMesh"
    const val CRASH_LOG = "crash"
    const val FIELD_LOG = "fieldlog"
    const val BLOCKED_USERS = "blocked"
    const val MESSAGE_REQUESTS = "requests"
    const val DONATE = "donate"
    const val ADD_CONTACT = "addContact"
    const val INTERNET_RELAYS = "relays"

    // One relay's own screen, keyed by its redacted URL (`SpoolUrl.redact`): a private relay's `?k=` token is its
    // whole access control, so it never goes into a route or a saved back stack.
    const val RELAY_DETAIL = "relays/detail?relay={relay}"

    fun relayDetail(url: String) = "relays/detail?relay=${Uri.encode(SpoolUrl.redact(url))}"

    const val LORA_RADIO = "lora"
    const val CALLS = "calls"
    const val PTT = "ptt"
    const val PTT_TARGET = "pttTarget"
    const val SHARE = "share"

    // The optional `in` scopes the search to one thread — "Search" in a chat's overflow. Its hit is handed back
    // to that chat's entry under SEARCH_HIT rather than opening a second one (ADR 2026-10.4cyt).
    const val SEARCH = "search?in={in}"

    fun search(inConversation: String? = null) = if (inConversation == null) "search" else "search?in=${Uri.encode(inConversation)}"

    /**
     * The saved-state key a scoped search hands its hit's message id back to the open chat under — and "Media, links
     * and files" its Show in chat (ADR 2026-11.dgvf), which is the same hand-back.
     */
    const val SEARCH_HIT = "searchHit"

    // "Media, links and files" for one thread (ADR 2026-11.dgvf), from a chat's overflow. Encoded like `search?in=`.
    const val CHAT_MEDIA = "chatMedia/{conversationId}"

    fun chatMedia(conversationId: String) = "chatMedia/${Uri.encode(conversationId)}"

    const val ABOUT = "about"
    const val LICENSES = "licenses"
    const val WHATS_NEW = "whatsNew"

    // Backup and restore; `restore=true` is the onboarding door, which shows the restore half alone.
    const val BACKUP = "backup?restore={restore}"

    fun backup(restoreOnly: Boolean = false) = "backup?restore=$restoreOnly"

    // The optional `messageId` is how a search hit opens a thread ON a message; everywhere else — the
    // notification route, the pickers, `demo_route` — the path alone still matches, and the thread opens
    // at its newest.
    const val CHAT = "chat/{conversationId}?messageId={messageId}"

    /**
     * [CHAT]'s arguments, declared by name and type. [leaveRemoved] pops by a filled-in route, and Navigation compares
     * only an argument it was told the type of: undeclared, every chat would match, whoever it is with.
     */
    val chatArguments =
        listOf(
            navArgument("conversationId") { type = NavType.StringType },
            navArgument("messageId") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
        )

    fun chat(conversationId: String) = "chat/$conversationId"

    // Message ids are FrameId base64url (or a demo id), so encoding is a no-op today; it stays because the
    // query string is the one place in the graph where an id carrying '&' or '#' would otherwise cut a route.
    fun chat(
        conversationId: String,
        messageId: String,
    ) = "chat/$conversationId?messageId=${Uri.encode(messageId)}"

    const val PROFILE_DETAILS = "profileDetails/{nodeId}"

    /** [PROFILE_DETAILS]'s argument, which [leaveRemoved] reads to tell whose profile is on top. */
    val profileDetailsArguments = listOf(navArgument("nodeId") { type = NavType.StringType })

    fun profileDetails(nodeId: String) = "profileDetails/$nodeId"

    const val GROUP_DETAILS = "groupDetails/{groupId}"

    fun groupDetails(groupId: String) = "groupDetails/$groupId"

    // A commons id is `c-` + 64 hex characters, so it needs no escaping.
    const val COMMONS_DETAILS = "commonsDetails/{conversationId}"

    fun commonsDetails(conversationId: String) = "commonsDetails/$conversationId"

    // A License's routeId is its lower-cased SPDX id (`gpl-3.0-or-later`) or a slug like it, so it needs no escaping.
    const val LICENSE = "license/{licenseId}"

    fun license(license: License) = "license/${license.routeId}"

    const val MESSAGE_DETAILS = "messageDetails/{messageId}"

    // Message ids are FrameId's 22-char base64url, so they need no escaping to ride a route.
    fun messageDetails(messageId: String) = "messageDetails/$messageId"
}

/**
 * App root: gates on permissions, then hosts the screen graph (chat list ⇄ contacts ⇄ chat ⇄ profile)
 * with Navigation Compose. The chat route carries a `conversationId` — the "Nearby" broadcast room, a
 * peer's node id for a 1:1 DM, or a group id. Starts the mesh foreground service once past onboarding.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun KnitApp(startRoute: String? = null) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val shareInbox = koinInject<ShareInbox>()
    val pendingShare by shareInbox.pending.collectAsStateWithLifecycle()
    val routeInbox = koinInject<RouteInbox>()
    val pendingRoute by routeInbox.pending.collectAsStateWithLifecycle()
    val conversationGate = koinInject<ConversationGate>()
    val contactCardInbox = koinInject<ContactCardInbox>()
    val pendingCard by contactCardInbox.pending.collectAsStateWithLifecycle()
    val relayInviteInbox = koinInject<RelayInviteInbox>()
    val pendingInvite by relayInviteInbox.pending.collectAsStateWithLifecycle()
    val reviewPrompter = koinInject<ReviewPrompter>()
    val reviewInbox = koinInject<ReviewPromptInbox>()
    val startGate = koinInject<MeshStartGate>()
    // Removing a contact deletes their DM; this leaves it however far down the stack it is (#415).
    LeaveRemovedContacts(navController, koinInject<ContactRemovals>())
    val showReviewPrompt by reviewInbox.pending.collectAsStateWithLifecycle()
    // Past onboarding once the radio permissions are granted (demo builds skip the gate). Radios only:
    // notifications and the battery exemption are optional rows on the onboarding permissions page, never a
    // gate. A plain val, recomputed on every recomposition — the pending-card effect below relies on the
    // recomposition that onReady's navigate triggers to see it flip.
    val onboarded = BuildConfig.SEED_DEMO || hasRadioPermissions(context)
    // Demo-screenshot mode skips the permission gate (and an optional [startRoute] jumps straight to a
    // screen for deterministic capture); otherwise gate on permissions as usual.
    val start =
        startRoute
            ?: if (onboarded) Routes.CHAT_LIST else Routes.ONBOARDING

    // Start the mesh service whenever the user is past onboarding and has not stopped it from the
    // notification. The flag is read from the store at each decision, never from a collected copy — see
    // [shouldStartMeshFromUi] for the stale-on-resume trap. The collected copy below only re-keys this
    // effect when the flag flips back on (the chat list's Start), which is how that button starts the
    // service without a second starter. Demo builds never start it — there is no real mesh and the seeded
    // data needs no transport.
    val backStackEntry by navController.currentBackStackEntryAsState()
    val settings = koinInject<SettingsStore>()
    val meshEnabledKey by settings.meshEnabled.collectAsStateWithLifecycle(initialValue = null)
    // Read by the ON_RESUME observer below, whose DisposableEffect keys only on the lifecycle owner and
    // would otherwise capture whichever route happened to be current when it was set up.
    val currentRoute by rememberUpdatedState(backStackEntry?.destination?.route)
    LaunchedEffect(backStackEntry?.destination?.route, meshEnabledKey) {
        val route = backStackEntry?.destination?.route
        if (shouldStartMeshFromUi(route != null && route != Routes.ONBOARDING, settings.meshEnabled.first())) {
            // The start can be refused outright when this lands after the app has been backgrounded — a task
            // switch, a screen-off, an incoming call — so it reports rather than throws, and the refusal is
            // recorded for [MeshStartGate] and retried on resume below. Work item #32.
            startGate.record(MeshService.start(context))
        }
    }

    // Nudge the mesh to rescan / re-advertise whenever the app returns to the foreground, so it
    // recovers quickly after another app (e.g. Quick Share) briefly seized the Nearby radios. heal()
    // no-ops when the mesh isn't running, so this is safe before onboarding; demo builds skip it.
    if (!BuildConfig.SEED_DEMO) {
        val meshManager = koinInject<MeshController>()
        val textModel = koinInject<MlTextModerator>()
        val appScope = koinInject<CoroutineScope>()
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val observer =
                LifecycleEventObserver { _, event ->
                    if (event != Lifecycle.Event.ON_RESUME) return@LifecycleEventObserver
                    // Warm the toxicity model now that someone can send: the first classify() loads a ~16 MB
                    // TFLite model, which on the send path freezes the composer. It used to run 5 s into
                    // every process start — including the foreground service's background restarts with no
                    // user and nobody nearby — so it lives here (and on a peer's arrival, in MeshService)
                    // instead. A no-op while the model is resident; it loads again after the ten-minute idle
                    // release. On the app scope so leaving mid-load doesn't cancel it.
                    appScope.launch { textModel.warmUp() }
                    // Foreground state is guaranteed here, so this is where a refused start gets its retry.
                    // Unconditional rather than gated on [MeshStartGate], because a refusal isn't the only
                    // way this composition can come back to a dead service (a stillbirth stopSelf'd into a
                    // process the Activity kept alive, an OEM sweep that took the service and not us) and the
                    // effect above only re-fires on a navigation the user may never make. Starting an
                    // already-running service is one binder call, and the service re-claims its foreground
                    // state on that start — which is not a no-op when the system has quietly demoted it
                    // (ADR 2026-09.f69x).
                    // On the app scope for the store read; the pre-check and the call-site catch in
                    // MeshService.start cover the foreground lapsing during that hop.
                    val route = currentRoute
                    appScope.launch {
                        if (shouldStartMeshFromUi(route != null && route != Routes.ONBOARDING, settings.meshEnabled.first())) {
                            startGate.record(MeshService.start(context))
                        }
                    }
                    meshManager.heal()
                }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
    }

    // A share arrived (cold start: pending at first composition; warm start: onNewIntent flips it), or
    // Diagnostics' Send in a chat offered a log from inside the app (#287).
    // Open the target picker over the current screen — so Back/abandon returns there. A share that lands
    // before onboarding is dropped rather than left to leak into a later chat. launchSingleTop keeps
    // the cold-start navigate from stacking a second picker.
    LaunchedEffect(pendingShare != null) {
        if (pendingShare == null) return@LaunchedEffect
        if (!onboarded) {
            shareInbox.clear()
            return@LaunchedEffect
        }
        navController.navigate(Routes.SHARE) { launchSingleTop = true }
    }

    // A notification tap deep-links to a thread (cold start: pending at first composition; warm start:
    // onNewIntent flips it). Nearby, groups and DMs all share the chat/{conversationId} destination, so
    // launchSingleTop here would REUSE the chat already on screen: Navigation replays the top entry under
    // its existing id, so the retained ChatViewModel stays bound to the old conversation and the tap
    // silently does nothing (it only appeared to work from the chat list, where the top destination
    // differs — the same trap as ProfileDetailsScreen's Message button below). Instead pop back to the
    // chat list and open the thread over it, so a tap behaves identically from any screen and Back returns
    // to the list rather than to whatever chat happened to be open. A tap for the thread already on top is
    // a no-op, keeping its draft and scroll position. A deep-link that lands before onboarding is dropped.
    LaunchedEffect(pendingRoute) {
        val route = pendingRoute ?: return@LaunchedEffect
        if (!onboarded) {
            routeInbox.clear()
            return@LaunchedEffect
        }
        // A shortcut, pinned or in the launcher's menu, and a notification left in the shade can outlive their
        // thread: a deleted chat, a blocked peer, a left group. Opening one would show an empty thread with a live
        // composer, where one message makes a removed contact a contact again or rejoins a left group (GitHub #33).
        // It lands on the chat list instead, with a word on why (ADR 2026-10.jbsa).
        val conversation = RouteInbox.conversationOf(route)
        if (conversation != null && !conversationGate.isOffered(conversation)) {
            routeInbox.consume()
            navController.popBackStack(Routes.CHAT_LIST, inclusive = false)
            Toast.makeText(context, R.string.chat_gone, Toast.LENGTH_SHORT).show()
            return@LaunchedEffect
        }
        val current = navController.currentBackStackEntry
        val alreadyOpen =
            current?.destination?.route == Routes.CHAT &&
                current.arguments?.getString("conversationId")?.let { Routes.chat(it) } == route
        // popUpTo is a no-op when the chat list isn't on the stack (debug -PstartRoute captures).
        if (!alreadyOpen) navController.navigate(route) { popUpTo(Routes.CHAT_LIST) }
        routeInbox.consume()
    }

    // A contact link arrived (a tapped getknit.app/c link, or a shared text carrying one). Unlike a share or a
    // notification route, a card that lands before onboarding is KEPT: a fresh install opened from a friend's
    // link is the primary way one arrives, so it waits for the permission gate and the effect re-fires once
    // `onboarded` flips. The Add-contact screen consumes it from the inbox itself.
    LaunchedEffect(pendingCard != null, onboarded) {
        if (pendingCard == null || !onboarded) return@LaunchedEffect
        navController.navigate(Routes.ADD_CONTACT) { launchSingleTop = true }
    }

    // A relay invite arrived (a tapped getknit.app/r link, or a shared text carrying one). Kept across
    // onboarding for the card's reason — an operator's link on a fresh install is the primary way one
    // arrives. It lands on the Internet-relays screen, whose ViewModel consumes it and raises the preview
    // sheet, so after Join the row it added is right there going green. In a build where the plane is dark
    // that route is not registered (below), so the invite is dropped rather than navigated into a wall.
    LaunchedEffect(pendingInvite != null, onboarded) {
        if (pendingInvite == null || !onboarded) return@LaunchedEffect
        if (!BuildConfig.INTERNET_PLANE) {
            relayInviteInbox.clear()
            return@LaunchedEffect
        }
        navController.navigate(Routes.INTERNET_RELAYS) {
            // From a relay's own screen, back to the list under it rather than a second list on top.
            popUpTo(Routes.INTERNET_RELAYS)
            launchSingleTop = true
        }
    }

    // One transition for the whole graph rather than per-destination overrides: every route here is a peer
    // of the others (a list, a thread, a settings page), so a screen arriving should look the same wherever
    // it arrived from. A fade carrying a small horizontal offset — a twenty-fourth of the width, not a
    // full-width page slide — reads as depth rather than as travel, which is what keeps it from getting
    // tiring on a screen the user opens dozens of times a day.
    val reduceMotion = LocalReduceMotion.current
    val fade = KnitMotion.effects<Float>()
    val slide = KnitMotion.spatial<IntOffset>()
    val enter =
        if (reduceMotion) {
            EnterTransition.None
        } else {
            fadeIn(animationSpec = fade) + slideInHorizontally(animationSpec = slide) { it / NAV_SLIDE_DIVISOR }
        }
    val exit =
        if (reduceMotion) {
            ExitTransition.None
        } else {
            fadeOut(animationSpec = fade) + slideOutHorizontally(animationSpec = slide) { -it / NAV_SLIDE_DIVISOR }
        }
    val popEnter =
        if (reduceMotion) {
            EnterTransition.None
        } else {
            fadeIn(animationSpec = fade) + slideInHorizontally(animationSpec = slide) { -it / NAV_SLIDE_DIVISOR }
        }
    val popExit =
        if (reduceMotion) {
            ExitTransition.None
        } else {
            fadeOut(animationSpec = fade) + slideOutHorizontally(animationSpec = slide) { it / NAV_SLIDE_DIVISOR }
        }
    // Every verified badge, by node id, for the avatars that show one (docs/SUPPORTER_BADGE.md §7): one process-wide
    // flow, re-verified at the local clock as it moves, handed down rather than collected per screen.
    val peerBadges by koinInject<PeerBadges>().shown.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalPeerBadges provides peerBadges) {
        NavHost(
            navController = navController,
            startDestination = start,
            // Surface Compose testTags as uiautomator resource-ids across the whole screen graph, so an
            // automation agent can locate elements (send button, message input, conversation rows) by a
            // stable id instead of pixel bounds. Set once at the root; the whole subtree inherits it.
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            enterTransition = { enter },
            exitTransition = { exit },
            popEnterTransition = { popEnter },
            popExitTransition = { popExit },
        ) {
            composable(Routes.ONBOARDING) { entry ->
                OnboardingScreen(
                    onReady = {
                        navController.navigateFrom(entry, Routes.CHAT_LIST) {
                            popUpTo(Routes.ONBOARDING) { inclusive = true }
                        }
                    },
                    onRestore = { navController.navigateFrom(entry, Routes.backup(restoreOnly = true)) },
                )
            }
            composable(
                Routes.BACKUP,
                arguments = listOf(navArgument("restore") { defaultValue = "false" }),
            ) { entry ->
                BackupScreen(
                    onBack = { navController.popFrom(entry) },
                    restoreOnly = entry.arguments?.getString("restore") == "true",
                )
            }
            composable(Routes.CHAT_LIST) { entry ->
                // Rate/review prompt: evaluated on each landing on the chat list — including returning from a
                // thread, right after the mesh visibly worked — and never mid-conversation. ReviewPrompter
                // self-gates (engagement policy, once per process, demo builds) and signals ReviewPromptInbox,
                // which surfaces RateReviewDialog at the app root below.
                LaunchedEffect(Unit) { reviewPrompter.maybePrompt() }
                ChatListScreen(
                    onOpenConversation = { id -> navController.navigateFrom(entry, Routes.chat(id)) },
                    onSearch = { navController.navigateFrom(entry, Routes.search()) },
                    onNewMessage = { navController.navigateFrom(entry, Routes.CONTACTS) },
                    onOpenSettings = { navController.navigateFrom(entry, Routes.SETTINGS) },
                    onOpenYourMesh = { navController.navigateFrom(entry, Routes.YOUR_MESH) },
                    onOpenDiagnostics = { navController.navigateFrom(entry, Routes.DIAGNOSTICS) },
                    onOpenMessageRequests = { navController.navigateFrom(entry, Routes.MESSAGE_REQUESTS) },
                    onOpenDonate = { navController.navigateFrom(entry, Routes.DONATE) },
                    onOpenAddContact = { navController.navigateFrom(entry, Routes.ADD_CONTACT) },
                    onOpenWhatsNew = { navController.navigateFrom(entry, Routes.WHATS_NEW) },
                )
            }
            composable(Routes.CONTACTS) { entry ->
                ContactsScreen(
                    onBack = { navController.popFrom(entry) },
                    onAddContact = { navController.navigateFrom(entry, Routes.ADD_CONTACT) },
                    // Open the chosen conversation (a peer's node id for a DM, or a freshly created group's
                    // id) and drop the picker from the back stack, so Back from the chat returns to the list.
                    onPick = { conversationId ->
                        navController.navigateFrom(entry, Routes.chat(conversationId)) {
                            popUpTo(Routes.CONTACTS) { inclusive = true }
                        }
                    },
                )
            }
            composable(Routes.SHARE) { entry ->
                // Read once on entry: Back clears the inbox before the picker leaves, and the rows must not
                // change under the exit animation.
                val fileOnly = remember(entry) { shareInbox.pending.value?.fileOnly == true }
                ShareTargetScreen(
                    fileOnly = fileOnly,
                    // Abandoning the share clears the inbox so it can't prefill a later chat. Popping returns to
                    // whatever the picker opened over: the chat list for another app's share, or the field log
                    // or crash report that Send in a chat came from (#287).
                    onBack = {
                        navController.ifOnTop(entry) {
                            shareInbox.clear()
                            popBackStack()
                        }
                    },
                    // Open the chosen conversation and drop the picker; ChatScreen drains the inbox into
                    // its draft on arrival.
                    onPick = { conversationId ->
                        navController.navigateFrom(entry, Routes.chat(conversationId)) {
                            popUpTo(Routes.SHARE) { inclusive = true }
                        }
                    },
                )
            }
            composable(
                route = Routes.SEARCH,
                arguments =
                    listOf(
                        navArgument("in") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    ),
            ) { entry ->
                val inConversation = entry.arguments?.getString("in")
                SearchScreen(
                    inConversation = inConversation,
                    onBack = { navController.popFrom(entry) },
                    // A plain navigate on purpose: the search entry — and its ViewModel, which holds the query —
                    // stays under the thread, so Back returns to the results as they were. No launchSingleTop,
                    // for the reason spelled out on the notification deep link above.
                    onOpenConversation = { id -> navController.navigateFrom(entry, Routes.chat(id)) },
                    onOpenMessage = { id, messageId ->
                        if (inConversation == null) {
                            navController.navigateFrom(entry, Routes.chat(id, messageId))
                        } else {
                            // Scoped: the thread is the entry underneath. Hand the hit back to it and pop, never
                            // navigate — a second entry for the same thread races the first over its draft.
                            navController.ifOnTop(entry) {
                                previousBackStackEntry?.savedStateHandle?.set(Routes.SEARCH_HIT, messageId)
                                popBackStack()
                            }
                        }
                    },
                )
            }
            composable(
                route = Routes.CHAT,
                arguments = Routes.chatArguments,
            ) { backStackEntry ->
                // conversationId is the Nearby room, a peer's node id (a 1:1 DM), or a group id.
                val conversationId =
                    backStackEntry.arguments?.getString("conversationId") ?: Conversations.NEARBY
                val handedJump by backStackEntry.savedStateHandle
                    .getStateFlow<String?>(Routes.SEARCH_HIT, null)
                    .collectAsStateWithLifecycle()
                ChatScreen(
                    conversationId = conversationId,
                    // Navigation hands the value back decoded.
                    jumpToMessageId = backStackEntry.arguments?.getString("messageId"),
                    handedJumpId = handedJump,
                    onHandedJumpConsumed = { backStackEntry.savedStateHandle.remove<String>(Routes.SEARCH_HIT) },
                    onSearch = { navController.navigateFrom(backStackEntry, Routes.search(conversationId)) },
                    onOpenMedia = { navController.navigateFrom(backStackEntry, Routes.chatMedia(conversationId)) },
                    onBack = { navController.popFrom(backStackEntry) },
                    onOpenProfile = { id -> navController.navigateFrom(backStackEntry, Routes.profileDetails(id)) },
                    onOpenGroupDetails = { id -> navController.navigateFrom(backStackEntry, Routes.groupDetails(id)) },
                    onOpenMessageDetails = { id -> navController.navigateFrom(backStackEntry, Routes.messageDetails(id)) },
                    onOpenCommonsDetails = { id -> navController.navigateFrom(backStackEntry, Routes.commonsDetails(id)) },
                )
            }
            composable(
                route = Routes.CHAT_MEDIA,
                arguments = listOf(navArgument("conversationId") { type = NavType.StringType }),
            ) { entry ->
                val conversationId = entry.arguments?.getString("conversationId") ?: return@composable
                ChatMediaScreen(
                    conversationId = conversationId,
                    onBack = { navController.popFrom(entry) },
                    // Show in chat hands the message back to the thread underneath and pops, never navigates: the
                    // scoped search's hand-back (ADR 2026-10.4cyt), so the thread is never opened twice.
                    onShowInChat = { messageId ->
                        navController.ifOnTop(entry) {
                            previousBackStackEntry?.savedStateHandle?.set(Routes.SEARCH_HIT, messageId)
                            popBackStack()
                        }
                    },
                )
            }
            composable(
                route = Routes.MESSAGE_DETAILS,
                arguments = listOf(navArgument("messageId") { type = NavType.StringType }),
            ) { backStackEntry ->
                val messageId = backStackEntry.arguments?.getString("messageId") ?: return@composable
                MessageDetailsScreen(
                    messageId = messageId,
                    onBack = { navController.popFrom(backStackEntry) },
                    onOpenProfile = { id -> navController.navigateFrom(backStackEntry, Routes.profileDetails(id)) },
                )
            }
            composable(
                route = Routes.PROFILE_DETAILS,
                arguments = Routes.profileDetailsArguments,
            ) { backStackEntry ->
                val nodeId = backStackEntry.arguments?.getString("nodeId") ?: return@composable
                ProfileDetailsScreen(
                    nodeId = nodeId,
                    onBack = { navController.popFrom(backStackEntry) },
                    onMessage = { id ->
                        // Nearby, groups, and DMs all share the chat/{conversationId} destination, so
                        // launchSingleTop here would reuse whatever chat sits under this profile — its
                        // retained ChatViewModel is still bound to that conversation — instead of opening
                        // the peer's DM (the reported "Message just returns to Nearby" bug). If we arrived
                        // straight from this peer's own DM, just return to it so we don't stack a duplicate;
                        // otherwise open it, replacing the profile so Back lands on the chat we came from.
                        navController.ifOnTop(backStackEntry) {
                            if (parentIsDmWith(id)) {
                                popBackStack()
                            } else {
                                navigate(Routes.chat(id)) {
                                    popUpTo(Routes.PROFILE_DETAILS) { inclusive = true }
                                }
                            }
                        }
                    },
                    // A shared group opens its details, stacked on this profile — unlike Message, which
                    // replaces it: you came here about the person, and Back should return to them.
                    onOpenGroup = { groupId -> navController.navigateFrom(backStackEntry, Routes.groupDetails(groupId)) },
                )
            }
            composable(
                route = Routes.GROUP_DETAILS,
                arguments = listOf(navArgument("groupId") { type = NavType.StringType }),
            ) { backStackEntry ->
                val groupId = backStackEntry.arguments?.getString("groupId") ?: return@composable
                GroupDetailsScreen(
                    groupId = groupId,
                    onBack = { navController.popFrom(backStackEntry) },
                    onOpenMemberProfile = { id -> navController.navigateFrom(backStackEntry, Routes.profileDetails(id)) },
                    // Leaving deletes the thread, so pop past this screen AND the chat, back to the list.
                    onLeft = { navController.popBackStack(Routes.CHAT_LIST, inclusive = false) },
                )
            }
            composable(
                route = Routes.COMMONS_DETAILS,
                arguments = listOf(navArgument("conversationId") { type = NavType.StringType }),
            ) { backStackEntry ->
                val conversationId = backStackEntry.arguments?.getString("conversationId") ?: return@composable
                CommonsDetailsScreen(
                    conversationId = conversationId,
                    onBack = { navController.popFrom(backStackEntry) },
                    onOpenMemberProfile = { id -> navController.navigateFrom(backStackEntry, Routes.profileDetails(id)) },
                    // Leaving deletes the thread, so pop past this screen AND the chat, back to the list.
                    onLeft = { navController.popBackStack(Routes.CHAT_LIST, inclusive = false) },
                )
            }
            composable(Routes.SETTINGS) { entry ->
                SettingsScreen(
                    onBack = { navController.popFrom(entry) },
                    onOpenProfile = { navController.navigateFrom(entry, Routes.PROFILE) },
                    onOpenChats = { navController.navigateFrom(entry, Routes.CHAT_SETTINGS) },
                    onOpenAppearance = { navController.navigateFrom(entry, Routes.APPEARANCE) },
                    onOpenStartingPoint = { navController.navigateFrom(entry, Routes.STARTING_POINT) },
                    onOpenBackgroundRunning = { navController.navigateFrom(entry, Routes.BACKGROUND_RUNNING) },
                    onOpenRelays = { navController.navigateFrom(entry, Routes.INTERNET_RELAYS) },
                    onOpenLora = { navController.navigateFrom(entry, Routes.LORA_RADIO) },
                    onOpenCalls = { navController.navigateFrom(entry, Routes.CALLS) },
                    onOpenPtt = { navController.navigateFrom(entry, Routes.PTT) },
                    onOpenAbout = { navController.navigateFrom(entry, Routes.ABOUT) },
                    onOpenLicenses = { navController.navigateFrom(entry, Routes.LICENSES) },
                    onOpenBackup = { navController.navigateFrom(entry, Routes.backup()) },
                    onOpenBlockedUsers = { navController.navigateFrom(entry, Routes.BLOCKED_USERS) },
                    onOpenWhatsNew = { navController.navigateFrom(entry, Routes.WHATS_NEW) },
                )
            }
            composable(Routes.APPEARANCE) { entry ->
                AppearanceScreen(onBack = { navController.popFrom(entry) })
            }
            composable(Routes.CHAT_SETTINGS) { entry ->
                ChatSettingsScreen(
                    onBack = { navController.popFrom(entry) },
                    onOpenStickerPacks = { navController.navigateFrom(entry, Routes.STICKER_PACKS) },
                )
            }
            // Only in a build that takes packs: its view model is di/StickerPackWiring's.
            if (STICKER_PACKS_WIRED) {
                composable(Routes.STICKER_PACKS) { entry ->
                    StickerPacksScreen(onBack = { navController.popFrom(entry) })
                }
            }
            composable(Routes.STARTING_POINT) { entry ->
                StartingPointScreen(onBack = { navController.popFrom(entry) })
            }
            composable(Routes.BACKGROUND_RUNNING) { entry ->
                BackgroundRunningScreen(onBack = { navController.popFrom(entry) })
            }
            composable(Routes.WHATS_NEW) { entry ->
                // Reading the screen reads the newest announcement, whichever door it came through.
                val settings = koinInject<SettingsStore>()
                LaunchedEffect(Unit) { WhatsNew.latest?.let { settings.markWhatsNewSeen(it.id) } }
                val context = LocalContext.current
                WhatsNewScreen(onBack = { navController.popFrom(entry) }, onOpenUrl = { openUrl(context, it) })
            }
            composable(Routes.PROFILE) { entry ->
                ProfileScreen(onBack = { navController.popFrom(entry) })
            }
            composable(Routes.ABOUT) { entry ->
                AboutScreen(
                    onBack = { navController.popFrom(entry) },
                    onOpenLicenses = { navController.navigateFrom(entry, Routes.LICENSES) },
                    onOpenLicense = { navController.navigateFrom(entry, Routes.license(it)) },
                )
            }
            composable(Routes.LICENSES) { entry ->
                LicensesScreen(
                    onBack = { navController.popFrom(entry) },
                    onOpenLicense = { navController.navigateFrom(entry, Routes.license(it)) },
                )
            }
            composable(
                route = Routes.LICENSE,
                arguments = listOf(navArgument("licenseId") { type = NavType.StringType }),
            ) { backStackEntry ->
                val license =
                    backStackEntry.arguments?.getString("licenseId")?.let(License::fromRouteId) ?: return@composable
                LicenseTextScreen(license = license, onBack = { navController.popFrom(backStackEntry) })
            }
            // The Internet-relay plane's editor exists only in builds that introduce the feature — the route
            // is not registered at all when it is dark, so nothing (a restored back stack, a future deep
            // link) can reach a screen whose switch would be inert anyway. Settings hides its row on the same
            // flag, so nothing navigates here. See app/build.gradle.kts for what INTERNET_PLANE gates.
            if (BuildConfig.INTERNET_PLANE) {
                composable(Routes.INTERNET_RELAYS) { entry ->
                    InternetRelayScreen(
                        onBack = { navController.popFrom(entry) },
                        onOpenRelay = { navController.navigateFrom(entry, Routes.relayDetail(it)) },
                    )
                }
                // A relay's own screen shares the list's view model, so it reads the same rows and its verbs are the
                // list's. It is only ever opened from the list; without that entry (nothing else navigates here) it
                // has nothing to show and goes. Its pop names itself, so leaving twice — Remove, then the row going
                // — cannot take the list with it.
                composable(
                    route = Routes.RELAY_DETAIL,
                    arguments = listOf(navArgument("relay") { type = NavType.StringType }),
                ) { backStackEntry ->
                    val leave = { navController.popBackStack(Routes.RELAY_DETAIL, inclusive = true) }
                    val relayKey = backStackEntry.arguments?.getString("relay")
                    val listEntry =
                        remember(backStackEntry) { runCatching { navController.getBackStackEntry(Routes.INTERNET_RELAYS) }.getOrNull() }
                    if (relayKey == null || listEntry == null) {
                        LaunchedEffect(Unit) { val _ = leave() }
                        return@composable
                    }
                    RelayDetailScreen(
                        relayKey = relayKey,
                        viewModel = koinViewModel(viewModelStoreOwner = listEntry),
                        onBack = { val _ = leave() },
                    )
                }
            }
            // The LoRa radio screen exists only in builds that introduce the feature; the route is not
            // registered when the flag is off, and Settings hides its row on the same flag.
            if (BuildConfig.LORA_PLANE) {
                composable(Routes.LORA_RADIO) { entry ->
                    LoraRadioScreen(onBack = { navController.popFrom(entry) })
                }
            }
            // Calls (experimental): only a build that wires live calls or speech has the screen, or the view model it
            // resolves — a build with mesh calls alone has nothing on it to set.
            if (CALL_SETTINGS_WIRED) {
                composable(Routes.CALLS) { entry ->
                    CallSettingsScreen(onBack = { navController.popFrom(entry) })
                }
            }
            // The hardware push-to-talk button (GitHub #71): only in a build that wires it, as its view model is
            // di/PttWiring's.
            if (PTT_WIRED) {
                composable(Routes.PTT) { entry ->
                    PttSettingsScreen(
                        onBack = { navController.popFrom(entry) },
                        onChooseTarget = { navController.navigateFrom(entry, Routes.PTT_TARGET) },
                    )
                }
                composable(Routes.PTT_TARGET) { entry ->
                    val pins = koinInject<PttPins>()
                    PttTargetScreen(
                        onBack = { navController.popFrom(entry) },
                        // Once: a second row tapped while the screen leaves must not replace the first.
                        onPick = { conversationId ->
                            navController.ifOnTop(entry) {
                                pins.use(conversationId)
                                popBackStack()
                            }
                        },
                    )
                }
            }
            composable(Routes.DIAGNOSTICS) { entry ->
                DiagnosticsScreen(
                    onBack = { navController.popFrom(entry) },
                    onOpenCrashLog = { navController.navigateFrom(entry, Routes.CRASH_LOG) },
                    onOpenFieldLog = { navController.navigateFrom(entry, Routes.FIELD_LOG) },
                )
            }
            if (DEV_VIEW_WIRED) {
                composable(Routes.DEV_CONSOLE) { entry ->
                    EventConsoleScreen(onBack = { navController.popFrom(entry) })
                }
            }
            composable(Routes.CRASH_LOG) { entry ->
                CrashLogScreen(onBack = { navController.popFrom(entry) })
            }
            composable(Routes.FIELD_LOG) { entry ->
                FieldLogScreen(onBack = { navController.popFrom(entry) })
            }
            composable(Routes.YOUR_MESH) { entry ->
                YourMeshScreen(
                    onBack = { navController.popFrom(entry) },
                    onOpenDiagnostics = { navController.navigateFrom(entry, Routes.DIAGNOSTICS) },
                )
            }
            composable(Routes.BLOCKED_USERS) { entry ->
                BlockedUsersScreen(onBack = { navController.popFrom(entry) })
            }
            composable(Routes.MESSAGE_REQUESTS) { entry ->
                MessageRequestsScreen(
                    onBack = { navController.popFrom(entry) },
                    // Tapping a request's avatar opens the sender's profile; its Message action accepts the
                    // request and opens the DM (see ProfileDetailsScreen.onMessage).
                    onOpenProfile = { navController.navigateFrom(entry, Routes.profileDetails(it)) },
                    // Accepting drops the user straight into the thread they just accepted — the row is gone
                    // from the inbox anyway, so the inbox leaves the back stack and Back lands on the chat
                    // list (reachable again via its badge for any remaining requests).
                    onOpenConversation = { id ->
                        navController.navigateFrom(entry, Routes.chat(id)) {
                            popUpTo(Routes.MESSAGE_REQUESTS) { inclusive = true }
                        }
                    },
                )
            }
            composable(Routes.DONATE) { entry ->
                DonateScreen(
                    onBack = { navController.popFrom(entry) },
                    rateUrl = remember { reviewPrompter.rateUrl() },
                )
            }
            composable(Routes.ADD_CONTACT) { entry ->
                AddContactScreen(
                    onBack = { navController.popFrom(entry) },
                    // Land on the new contact's profile — it shows the intro's progress and the Message button —
                    // and drop this screen, so Back returns to wherever the user came from.
                    onImported = { id ->
                        navController.navigateFrom(entry, Routes.profileDetails(id)) {
                            popUpTo(Routes.ADD_CONTACT) { inclusive = true }
                        }
                    },
                )
            }
        }
        // The developer view's mesh HUD (ADR 2026-10.s7wg), a movable bubble over every screen while it is switched on.
        // It is handed the whole safe area but takes no touch outside the bubble and its panel, so the screens under it
        // work as before.
        if (rememberDevViewOn()) {
            MeshHud(
                onOpenDiagnostics = { navController.navigate(Routes.DIAGNOSTICS) { launchSingleTop = true } },
                onOpenEvents = { navController.navigate(Routes.DEV_CONSOLE) { launchSingleTop = true } },
                modifier =
                    Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .semantics { testTagsAsResourceId = true },
            )
        }
    }

    // The rate/review prompt floats over whichever screen is showing (ReviewPrompter offered it from the
    // chat-list route). Positive → rate (Play listing or repo, per install source); "Not really" → private
    // feedback on the issue tracker; dismiss → just close. The attempt was already recorded when shown.
    if (showReviewPrompt) {
        RateReviewDialog(
            onPositive = {
                openUrl(context, reviewPrompter.rateUrl())
                reviewInbox.consume()
            },
            onNegative = {
                openUrl(context, reviewPrompter.feedbackUrl)
                reviewInbox.consume()
            },
            onDismiss = { reviewInbox.consume() },
        )
    }
}

/**
 * Pops [entry]'s screen, if it is still the one on top. See [ifOnTop].
 */
internal fun NavController.popFrom(entry: NavBackStackEntry) = ifOnTop(entry) { popBackStack() }

/**
 * Opens [route] from [entry]'s screen, if it is still the one on top. See [ifOnTop]. Every screen of the graph opens
 * the next one through this; detekt's `BareNavigate` fails one that does not.
 */
internal fun NavController.navigateFrom(
    entry: NavBackStackEntry,
    route: String,
    options: NavOptionsBuilder.() -> Unit = {},
) = ifOnTop(entry) { navigate(route, options) }

/**
 * Runs [action] only while [entry] is still the screen on top. A screen on its way out stays drawn, and takes taps,
 * through its exit transition, and its effects keep collecting until it leaves composition: a second tap on its Back,
 * or a saved or closed event landing after the user already left, would otherwise act on the screen under it. From a
 * screen one deep that pops the chat list and leaves an empty NavHost, the state Navigation's "ViewModels after the
 * NavBackStackEntry is destroyed" crash was reproduced from (GitHub #55). A screen opening another takes taps until that
 * one is laid out over it: a quick second tap opened a chat twice, two copies racing each other over its draft (#416).
 */
internal inline fun NavController.ifOnTop(
    entry: NavBackStackEntry,
    action: NavController.() -> Unit,
) {
    if (currentBackStackEntry?.id == entry.id) action()
}

/**
 * Leaves the screens of each contact just removed ([ContactRemovals]), whichever screen asked for the removal and whether
 * or not it is still open (#415). The record is read only while the app is started, so a removal that finished while
 * it was stopped is acted on when it comes back.
 */
@Composable
internal fun LeaveRemovedContacts(
    navController: NavController,
    removals: ContactRemovals,
) {
    val pending by removals.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pending) {
        for (nodeId in pending) {
            navController.leaveRemoved(nodeId)
            removals.consume(nodeId)
        }
    }
}

/**
 * Leaves the screens of [nodeId], a contact just removed: every copy of their DM on the stack, with whatever was opened
 * over it, since the removal deleted the DM and one message typed into what is left would make them a contact again
 * (ADR 2026-09.adgd). With no DM of theirs open, their profile goes if it is on top. Any other screen stays, so a
 * removal that lands after the user went Back from the profile moves nothing but the deleted DM.
 */
internal fun NavController.leaveRemoved(nodeId: String) {
    var closed = false
    // The filled-in route matches their DM however it was opened, at a message or not, and no other chat.
    while (popBackStack(Routes.chat(nodeId), inclusive = true)) closed = true
    if (closed) return
    val top = currentBackStackEntry ?: return
    if (top.destination.route == Routes.PROFILE_DETAILS && top.arguments?.getString("nodeId") == nodeId) popFrom(top)
}

/**
 * Whether the screen under the current one is [nodeId]'s own DM. Nearby, groups and DMs share the
 * `chat/{conversationId}` destination, so the route alone cannot tell; the argument does.
 */
private fun NavController.parentIsDmWith(nodeId: String): Boolean {
    val parent = previousBackStackEntry ?: return false
    return parent.destination.route == Routes.CHAT && parent.arguments?.getString("conversationId") == nodeId
}
