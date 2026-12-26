package app.getknit.knit.ui.ptt

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.flowWithLifecycle
import app.getknit.knit.R
import app.getknit.knit.ptt.PttDisarm
import app.getknit.knit.ptt.PttLinkState
import app.getknit.knit.ptt.PttMode
import app.getknit.knit.ui.components.BarTitle
import app.getknit.knit.ui.components.PermissionDeniedDialog
import app.getknit.knit.ui.components.snackbarMessages
import app.getknit.knit.ui.preview.KnitPreview
import app.getknit.knit.ui.settings.ChoiceRow
import app.getknit.knit.ui.settings.NavigatingRow
import app.getknit.knit.ui.settings.SettingsSection
import app.getknit.knit.ui.settings.ToggleRow
import app.getknit.knit.ui.settings.alignedToText
import app.getknit.knit.ui.voice.rememberMicGate
import org.koin.androidx.compose.koinViewModel

/**
 * Settings › Push-to-talk button (GitHub #71, ADR 2026-12.9f2t): arming the paired button, the chat its voice notes go to,
 * and hold or press twice. The one place that arms it: Android opens the microphone to a background press only for a service
 * started while Knit is on screen, so the switch here starts it, straight away or on the answer to the permission dialog.
 */
@Composable
internal fun PttSettingsScreen(
    onBack: () -> Unit,
    onChooseTarget: () -> Unit,
    viewModel: PttSettingsViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val say = rememberCoroutineScope().let { scope -> remember(scope) { scope.snackbarMessages(snackbarHostState) } }
    val armFailed = stringResource(R.string.ptt_settings_arm_failed)
    val noBluetooth = stringResource(R.string.ptt_settings_bluetooth_denied)
    val micDenied = stringResource(R.string.ptt_settings_mic_denied)
    var micDeniedForGood by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(armFailed, noBluetooth) {
        viewModel.events.collect { event ->
            when (event) {
                PttSettingsEvent.ARM_FAILED -> say(armFailed)
                PttSettingsEvent.NO_BLUETOOTH -> say(noBluetooth)
            }
        }
    }
    val mic =
        rememberMicGate(
            onDenied = { permanently -> if (permanently) micDeniedForGood = true else say(micDenied) },
        )
    if (micDeniedForGood) {
        PermissionDeniedDialog(
            icon = Icons.Filled.Mic,
            title = R.string.chat_voice_mic_denied_title,
            body = R.string.ptt_settings_mic_denied_settings,
            onDismiss = { micDeniedForGood = false },
        )
    }
    val context = LocalContext.current
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val list =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            viewModel.onChosen(result.resultCode, result.data)
        }
    LaunchedEffect(viewModel, lifecycle) {
        // Only while on screen: Android opens nothing for an app in the background.
        viewModel.lists.flowWithLifecycle(lifecycle).collect { list.launch(IntentSenderRequest.Builder(it).build()) }
    }
    LifecycleResumeEffect(viewModel) {
        viewModel.onReturn()
        onPauseOrDispose {}
    }
    PttSettingsScreenContent(
        state = state,
        canArm = mic.hasMicrophone,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onArm = { on -> if (on) mic.runOrRequestThen(viewModel::arm) else viewModel.disarm() },
        onForget = viewModel::forget,
        onChoose = { activity?.let(viewModel::choose) },
        onOpenSettings = { action -> openSettings(context, action) },
        onChooseTarget = onChooseTarget,
        onStopSendingTo = viewModel::stopSendingTo,
        onMode = viewModel::setMode,
    )
}

@Composable
internal fun PttSettingsScreenContent(
    state: PttSettingsState,
    onBack: () -> Unit,
    // False on a device with no microphone, where nothing here could ever record.
    canArm: Boolean = true,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onArm: (Boolean) -> Unit = {},
    onForget: () -> Unit = {},
    onChoose: () -> Unit = {},
    onOpenSettings: (action: String) -> Unit = {},
    onChooseTarget: () -> Unit = {},
    onStopSendingTo: (conversationId: String) -> Unit = {},
    onMode: (PttMode) -> Unit = {},
) {
    Scaffold(
        modifier = Modifier.testTag("screen_ptt_settings"),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { BarTitle(stringResource(R.string.settings_ptt_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Nothing until the store was read: "No button chosen" over a chosen one would be wrong, if only for a moment.
            if (!state.loaded) return@Column
            val button = state.button
            if (button == null) {
                Text(
                    text = stringResource(R.string.ptt_settings_no_button),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("ptt_no_button"),
                )
                Choosing(state.choice, first = true, enabled = true, onChoose, onOpenSettings)
            } else {
                val looking = state.choice == PttChoice.LOOKING
                ButtonStatus(button, canForget = !looking, onForget)
                Choosing(state.choice, first = false, enabled = !button.arming, onChoose, onOpenSettings)
                ArmRows(button, state.disarmedToChoose && !looking, canArm && !looking, onArm)
                TargetRows(button.target, onChooseTarget, onStopSendingTo)
                ChoiceRow(
                    title = stringResource(R.string.ptt_settings_mode_title),
                    subtitle = stringResource(R.string.ptt_settings_mode_subtitle),
                    choices =
                        listOf(
                            PttMode.HOLD to R.string.ptt_settings_mode_hold,
                            PttMode.TOGGLE to R.string.ptt_settings_mode_tap,
                        ),
                    selected = button.mode,
                    onSelect = onMode,
                    modifier = Modifier.testTag("ptt_mode"),
                )
            }
            Help()
        }
    }
}

/** Opens Android's own list of nearby devices, and says how that went. [first]: no button is chosen yet. */
@Composable
private fun Choosing(
    choice: PttChoice,
    first: Boolean,
    enabled: Boolean,
    onChoose: () -> Unit,
    onOpenSettings: (action: String) -> Unit,
) {
    // With a button already chosen, a phone that can't choose has nothing more to say.
    if (choice == PttChoice.UNSUPPORTED && !first) return
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val canChoose = enabled && choice != PttChoice.LOOKING
        if (first && choice != PttChoice.UNSUPPORTED) {
            Button(onClick = onChoose, enabled = canChoose, modifier = Modifier.testTag("ptt_choose")) {
                Text(stringResource(R.string.ptt_settings_choose))
            }
        } else if (!first) {
            TextButton(onClick = onChoose, enabled = canChoose, modifier = Modifier.alignedToText().testTag("ptt_choose")) {
                Text(stringResource(R.string.ptt_settings_choose_another))
            }
        }
        // Beside a chosen button the line waits until there is something to say.
        if (first || choice != PttChoice.IDLE) {
            Text(
                text = stringResource(choiceText(choice)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("ptt_choice"),
            )
        }
        settingsFor(choice)?.let { action ->
            TextButton(onClick = { onOpenSettings(action) }, modifier = Modifier.alignedToText().testTag("ptt_choice_settings")) {
                Text(stringResource(R.string.action_open_settings))
            }
        }
    }
}

@StringRes
internal fun choiceText(choice: PttChoice): Int =
    when (choice) {
        PttChoice.IDLE -> R.string.ptt_settings_choose_hint
        PttChoice.LOOKING -> R.string.ptt_settings_choosing
        PttChoice.BLUETOOTH_OFF -> R.string.ptt_settings_choose_bluetooth_off
        PttChoice.LOCATION_OFF -> R.string.ptt_settings_choose_location_off
        PttChoice.NOTHING_FOUND -> R.string.ptt_settings_choose_nothing
        PttChoice.FAILED -> R.string.ptt_settings_choose_failed
        PttChoice.UNSUPPORTED -> R.string.ptt_settings_choose_unsupported
    }

/** The switch that stands in the way, by Android's settings action. */
private fun settingsFor(choice: PttChoice): String? =
    when (choice) {
        PttChoice.BLUETOOTH_OFF -> Settings.ACTION_BLUETOOTH_SETTINGS
        PttChoice.LOCATION_OFF -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
        else -> null
    }

private fun openSettings(
    context: Context,
    action: String,
) {
    try {
        context.startActivity(Intent(action))
    } catch (_: ActivityNotFoundException) {
        // A phone without that page: the line above the button already names the switch.
    }
}

/** Where the button stands, its battery, and the way to forget it. */
@Composable
private fun ButtonStatus(
    button: PttButtonUi,
    canForget: Boolean,
    onForget: () -> Unit,
) {
    var forgetting by rememberSaveable { mutableStateOf(false) }
    val broken = button.armed && (button.link == PttLinkState.NEEDS_PAIRING || button.link == PttLinkState.FAILED)
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(if (button.armed) statusText(button.link) else R.string.ptt_settings_not_armed),
            style = MaterialTheme.typography.titleMedium,
            color = if (broken) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag("ptt_status"),
        )
        if (button.armed && button.battery != null) {
            Text(
                text = stringResource(R.string.ptt_settings_battery, button.battery),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("ptt_battery"),
            )
        }
        TextButton(
            onClick = { forgetting = true },
            // An arming under way would arm the button that was just forgotten.
            enabled = canForget && !button.arming,
            modifier = Modifier.alignedToText().testTag("ptt_forget"),
        ) {
            Text(stringResource(R.string.ptt_settings_forget))
        }
    }
    if (forgetting) {
        AlertDialog(
            onDismissRequest = { forgetting = false },
            title = { Text(stringResource(R.string.ptt_settings_forget_title)) },
            text = { Text(stringResource(R.string.ptt_settings_forget_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        forgetting = false
                        onForget()
                    },
                    modifier = Modifier.testTag("ptt_forget_confirm"),
                ) {
                    Text(stringResource(R.string.ptt_settings_forget_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { forgetting = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun ArmRows(
    button: PttButtonUi,
    disarmedToChoose: Boolean,
    canArm: Boolean,
    onArm: (Boolean) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        ToggleRow(
            title = stringResource(R.string.ptt_settings_arm_title),
            subtitle =
                stringResource(
                    when {
                        button.armed -> R.string.ptt_settings_arm_on
                        button.arming -> R.string.ptt_settings_arming
                        else -> R.string.ptt_settings_arm_off
                    },
                ),
            enabled = button.armed || button.arming,
            onToggle = onArm,
            canToggle = !button.arming && (canArm || button.armed),
            modifier = Modifier.testTag("ptt_arm"),
        )
        val disarmed = if (disarmedToChoose) R.string.ptt_settings_disarmed_choosing else button.disarmed?.let(::disarmedText)
        if (disarmed != null && !button.armed && !button.arming) {
            Text(
                text = stringResource(disarmed),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 8.dp).testTag("ptt_disarmed"),
            )
        }
    }
}

@Composable
private fun TargetRows(
    target: PttTargetUi,
    onChoose: () -> Unit,
    onStopSendingTo: (conversationId: String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        NavigatingRow(
            title = stringResource(R.string.ptt_settings_target_title),
            subtitle =
                when (target) {
                    PttTargetUi.None -> stringResource(R.string.ptt_settings_target_none)
                    PttTargetUi.Gone -> stringResource(R.string.ptt_settings_target_gone)
                    is PttTargetUi.Named -> target.name
                },
            subtitleColor = if (target == PttTargetUi.Gone) MaterialTheme.colorScheme.error else Color.Unspecified,
            onClick = onChoose,
            modifier = Modifier.testTag("ptt_target"),
        )
        if (target is PttTargetUi.Named) {
            TextButton(
                onClick = { onStopSendingTo(target.id) },
                modifier = Modifier.alignedToText().testTag("ptt_target_clear"),
            ) {
                Text(stringResource(R.string.ptt_settings_target_clear))
            }
        }
    }
}

@Composable
private fun Help() {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSection(stringResource(R.string.ptt_settings_help_title))
        listOf(
            R.string.ptt_settings_help_use,
            R.string.ptt_settings_help_limit,
            R.string.ptt_settings_help_wake,
            R.string.ptt_settings_help_sound,
        ).forEach { line ->
            Text(
                text = stringResource(line),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** What the screen says of an armed button's link: the notification's words where they fit both hold and press twice. */
@StringRes
internal fun statusText(link: PttLinkState): Int =
    when (link) {
        PttLinkState.IDLE, PttLinkState.DIALING -> R.string.ptt_settings_connecting
        PttLinkState.WAITING -> R.string.ptt_notif_waiting
        PttLinkState.NO_SLOT -> R.string.ptt_notif_no_slot
        PttLinkState.SLOT_FREED -> R.string.ptt_notif_slot_freed
        PttLinkState.CONNECTED -> R.string.ptt_settings_connected
        PttLinkState.NEEDS_PAIRING -> R.string.ptt_notif_needs_pairing
        PttLinkState.FAILED -> R.string.ptt_notif_failed
    }

@StringRes
internal fun disarmedText(why: PttDisarm): Int =
    when (why) {
        PttDisarm.EXPIRED -> R.string.ptt_settings_disarmed_expired
        PttDisarm.CAPPED -> R.string.ptt_settings_disarmed_capped
        PttDisarm.STORM -> R.string.ptt_settings_disarmed_storm
    }

@Preview(showBackground = true)
@Composable
fun PttSettingsScreenArmedPreview() =
    KnitPreview {
        PttSettingsScreenContent(
            state =
                PttSettingsState(
                    loaded = true,
                    button =
                        PttButtonUi(
                            link = PttLinkState.CONNECTED,
                            battery = 80,
                            armed = true,
                            target = PttTargetUi.Named("dm-1", "Ada Lovelace"),
                        ),
                ),
            onBack = {},
        )
    }

/** While the service starts: the switch and Forget take no tap. Beside it, a name with nowhere to break. */
@Preview(showBackground = true)
@Composable
fun PttSettingsScreenArmingPreview() =
    KnitPreview {
        PttSettingsScreenContent(
            state =
                PttSettingsState(
                    loaded = true,
                    button = PttButtonUi(arming = true, target = PttTargetUi.Named("dm-1", "Wolfeschlegelsteinhausenbergerdorffsmith")),
                ),
            onBack = {},
        )
    }

@Preview(showBackground = true)
@Composable
fun PttSettingsScreenDisarmedPreview() =
    KnitPreview {
        PttSettingsScreenContent(
            state =
                PttSettingsState(
                    loaded = true,
                    button = PttButtonUi(disarmed = PttDisarm.STORM, target = PttTargetUi.Gone, mode = PttMode.TOGGLE),
                ),
            onBack = {},
        )
    }

@Preview(showBackground = true)
@Composable
fun PttSettingsScreenFaultPreview() =
    KnitPreview {
        PttSettingsScreenContent(
            state =
                PttSettingsState(
                    loaded = true,
                    button = PttButtonUi(link = PttLinkState.NEEDS_PAIRING, armed = true),
                ),
            onBack = {},
        )
    }

@Preview(showBackground = true)
@Composable
fun PttSettingsScreenNoButtonPreview() =
    KnitPreview {
        PttSettingsScreenContent(state = PttSettingsState(loaded = true), onBack = {})
    }

/** The longest line under the choose button, with the way to the switch it names. */
@Preview(showBackground = true)
@Composable
fun PttSettingsScreenLocationOffPreview() =
    KnitPreview {
        PttSettingsScreenContent(state = PttSettingsState(loaded = true, choice = PttChoice.LOCATION_OFF), onBack = {})
    }

/** Choosing another button: neither Forget nor the switch takes a tap. */
@Preview(showBackground = true)
@Composable
fun PttSettingsScreenLookingPreview() =
    KnitPreview {
        PttSettingsScreenContent(
            state =
                PttSettingsState(
                    loaded = true,
                    button = PttButtonUi(target = PttTargetUi.Named("dm-1", "Ada Lovelace")),
                    choice = PttChoice.LOOKING,
                ),
            onBack = {},
        )
    }
