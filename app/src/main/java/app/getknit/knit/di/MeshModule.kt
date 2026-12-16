package app.getknit.knit.di

import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.room3.withWriteTransaction
import app.getknit.knit.BuildConfig
import app.getknit.knit.R
import app.getknit.knit.badge.BadgeIssuer
import app.getknit.knit.badge.BadgeKeys
import app.getknit.knit.call.CallManager
import app.getknit.knit.call.CallPhase
import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.call.GroupLaneController
import app.getknit.knit.call.GroupLaneTicket
import app.getknit.knit.call.LaneKeyLookup
import app.getknit.knit.call.TurnTargets
import app.getknit.knit.crash.ProcessExitReasons
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.data.MeshBlobStore
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerPqRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.data.meshcore.MeshcoreSetupStore
import app.getknit.knit.data.presencekey.PresenceKeyRepository
import app.getknit.knit.data.relay.FreeUploads
import app.getknit.knit.data.relay.RelayStatusRepository
import app.getknit.knit.data.settings.AwareSwitch
import app.getknit.knit.data.settings.BadgeStore
import app.getknit.knit.data.settings.DirectHostStore
import app.getknit.knit.data.settings.HomeStore
import app.getknit.knit.data.settings.LowPowerSwitch
import app.getknit.knit.data.settings.MeshcoreClaimStore
import app.getknit.knit.data.settings.NanJournalStore
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.data.settings.TicketKeyStore
import app.getknit.knit.device.DeviceImage
import app.getknit.knit.fieldlog.FIELD_LOG_SHARE_DIR
import app.getknit.knit.fieldlog.FieldEvent
import app.getknit.knit.fieldlog.FieldJournal
import app.getknit.knit.fieldlog.FieldLog
import app.getknit.knit.fieldlog.FieldLogExport
import app.getknit.knit.fieldlog.FieldTap
import app.getknit.knit.fieldlog.batteryEdges
import app.getknit.knit.fieldlog.netEdges
import app.getknit.knit.fieldlog.readBattery
import app.getknit.knit.identity.Identity
import app.getknit.knit.location.AndroidScanLocationGate
import app.getknit.knit.mesh.AcceptanceSnapshot
import app.getknit.knit.mesh.BlobExchange
import app.getknit.knit.mesh.CarryLedger
import app.getknit.knit.mesh.CompositeMeshTransport
import app.getknit.knit.mesh.ContributionLedger
import app.getknit.knit.mesh.CustodyProgress
import app.getknit.knit.mesh.MeshController
import app.getknit.knit.mesh.MeshManager
import app.getknit.knit.mesh.MeshMetrics
import app.getknit.knit.mesh.MeshPostSink
import app.getknit.knit.mesh.MeshStartGate
import app.getknit.knit.mesh.MeshTransport
import app.getknit.knit.mesh.NOT_CONTENDED
import app.getknit.knit.mesh.OffMainMeshController
import app.getknit.knit.mesh.PartialBlobs
import app.getknit.knit.mesh.PublicChannelSink
import app.getknit.knit.mesh.StoreDigest
import app.getknit.knit.mesh.SwitchableTransport
import app.getknit.knit.mesh.bluetooth.BleConnectArbiter
import app.getknit.knit.mesh.bluetooth.BleSideChannel
import app.getknit.knit.mesh.bluetooth.BleSlotReserve
import app.getknit.knit.mesh.bluetooth.BluetoothMeshTransport
import app.getknit.knit.mesh.bluetooth.CodedPhyMode
import app.getknit.knit.mesh.bluetooth.meshcore.MeshcoreGatt
import app.getknit.knit.mesh.bluetooth.meshtastic.BondedBoardDirectory
import app.getknit.knit.mesh.bluetooth.meshtastic.MeshtasticGatt
import app.getknit.knit.mesh.bluetooth.wear.WearStatusServer
import app.getknit.knit.mesh.crypto.LinkProver
import app.getknit.knit.mesh.crypto.LoraDirectSeal
import app.getknit.knit.mesh.crypto.MessageCrypto
import app.getknit.knit.mesh.crypto.pq.PostQuantumSwitch
import app.getknit.knit.mesh.crypto.pq.PqReadiness
import app.getknit.knit.mesh.crypto.pq.PqResetBudget
import app.getknit.knit.mesh.crypto.ratchet.AnsweredInitWriter
import app.getknit.knit.mesh.crypto.ratchet.GroupRatchetSessions
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
import app.getknit.knit.mesh.crypto.ratchet.SessionTransactor
import app.getknit.knit.mesh.crypto.ratchet.pinnedPrekeyOf
import app.getknit.knit.mesh.link.LinkClaims
import app.getknit.knit.mesh.lora.BoardDirectory
import app.getknit.knit.mesh.lora.BoardKind
import app.getknit.knit.mesh.lora.LoraConfig
import app.getknit.knit.mesh.lora.LoraDirectRouter
import app.getknit.knit.mesh.lora.LoraDirectSink
import app.getknit.knit.mesh.lora.LoraMeshTransport
import app.getknit.knit.mesh.lora.LoraPlaneStatus
import app.getknit.knit.mesh.lora.LoraStatusRepository
import app.getknit.knit.mesh.lora.MeshtasticGattDialer
import app.getknit.knit.mesh.lora.MeshtasticLink
import app.getknit.knit.mesh.lora.MeshtasticSession
import app.getknit.knit.mesh.lora.fieldSample
import app.getknit.knit.mesh.lora.loraFieldEdges
import app.getknit.knit.mesh.lora.meshcore.MeshcoreDialer
import app.getknit.knit.mesh.lora.meshcore.MeshcoreHooks
import app.getknit.knit.mesh.lora.meshcore.MeshcoreSession
import app.getknit.knit.mesh.lora.meshcore.meshcorePlane
import app.getknit.knit.mesh.lora.meshtasticPlane
import app.getknit.knit.mesh.meshExceptionHandler
import app.getknit.knit.mesh.power.AppVisibility
import app.getknit.knit.mesh.power.BatterySaverState
import app.getknit.knit.mesh.power.LowPowerSource
import app.getknit.knit.mesh.power.PowerMonitor
import app.getknit.knit.mesh.power.PowerStateSource
import app.getknit.knit.mesh.power.awareSwitchedOff
import app.getknit.knit.mesh.power.awareWontRun
import app.getknit.knit.mesh.spool.AccountIssuer
import app.getknit.knit.mesh.spool.FreeIssuers
import app.getknit.knit.mesh.spool.OkHttpSpoolDialer
import app.getknit.knit.mesh.spool.OkHttpTicketIssuer
import app.getknit.knit.mesh.spool.SpoolDialer
import app.getknit.knit.mesh.spool.TicketIssuer
import app.getknit.knit.mesh.wear.WearStatusSource
import app.getknit.knit.mesh.wifiaware.WifiAwareTransport
import app.getknit.knit.moderation.modelGuardStamp
import app.getknit.knit.net.AndroidInternetGate
import app.getknit.knit.net.AndroidPublicSpoolDirectory
import app.getknit.knit.net.InternetGate
import app.getknit.knit.transfer.AndroidDirectWifi
import app.getknit.knit.transfer.AndroidTransferFiles
import app.getknit.knit.transfer.DirectHostGuard
import app.getknit.knit.transfer.DirectHostJournal
import app.getknit.knit.transfer.DirectWifi
import app.getknit.knit.transfer.DirectWifiLease
import app.getknit.knit.transfer.GroupCredentials
import app.getknit.knit.transfer.TransferFiles
import app.getknit.knit.transfer.TransferManager
import app.getknit.knit.transfer.TransferModels
import app.getknit.knit.transfer.TransferSignals
import app.getknit.knit.ui.chat.notificationLabels
import app.getknit.knit.ui.devview.EventConsole
import app.getknit.knit.update.AndroidAppBuild
import app.getknit.knit.update.AndroidAppUpdateFiles
import app.getknit.knit.update.PeerUpdates
import app.getknit.knit.update.UpdateInstaller
import app.getknit.knit.update.UpdateSignals
import app.getknit.knit.update.UpdateStaging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import org.koin.android.ext.koin.androidContext
import org.koin.core.qualifier.named
import org.koin.dsl.module
import java.io.File

/** Qualifier for the single shared ratchet [Mutex] (DM + group session services). */
private val ratchetMutex = named("ratchetMutex")

val meshModule =
    module {
        // Application-lifetime scope for the mesh engine. The shared exception handler is the process-level
        // backstop for an uncaught throw in a top-level child (e.g. a FramedLink writer coroutine).
        single<CoroutineScope> { CoroutineScope(SupervisorJob() + Dispatchers.Default + meshExceptionHandler) }
        single { MeshMetrics() }
        // Who must prove the node id its link HELLO claims (ADR 2026-11.264w): one per process, shared by every link plane
        // and the inbound pipeline. Log.i: release keeps each refusal's line for a bugreport.
        single { LinkClaims(get(), log = { msg -> Log.i("LinkClaims", msg) }) }
        // What this phone does for other people's messages (the Your mesh screen's lifetime numbers): credited
        // at the router's relay fan-out and the custody re-serve, persisted through SettingsStore's journal slice.
        single { ContributionLedger(journal = get<SettingsStore>(), selfId = { get<Identity>().nodeId() }) }
        // Whether a MeshService.start the system refused is still owed a retry (work item #32).
        single { MeshStartGate() }
        // Content digest of this node's syncable state; shared between the forward-store impl (maintains the
        // message set), MeshManager (folds in profile changes), and WifiAwareTransport (cues it to neighbors) —
        // a singleton so none has to construct the other (MeshManager already depends on the transport).
        single { StoreDigest() }
        // Who holds each carried frame and what each proven peer did not keep (the custody-carry-policy contract's §3 and
        // §6): one per process, written by ForwardSync inside MeshManager and read by ForwardRepository's row cap, and the
        // custody progress the Wi-Fi Aware plane may read.
        single { CarryLedger(metrics = get()) }
        single<CustodyProgress> { get<CarryLedger>() }
        // Tracks screen/charge/battery state and feeds it to the transport's discovery duty cycle.
        single { PowerStateSource() }
        // Whether Knit's UI is on screen (KnitApplication attaches it to the process lifecycle); the BLE scan hunts
        // harder while Knit is in use.
        single { AppVisibility() }
        // Lets the Meshtastic board GATT dial pause the mesh BLE scan for its connect window (shared singleton).
        single { BleConnectArbiter() }
        // Where an armed push-to-talk button asks the mesh for one of its Bluetooth connections (ADR 2026-12.9f2t).
        single { BleSlotReserve(SystemClock::elapsedRealtime) }
        // Low-power mode's switch, and Battery Saver, which PowerMonitor writes and only low-power mode reads (ADR
        // 2026-10.d44b).
        single { LowPowerSwitch(get()) }
        // The person's Settings › Wi-Fi Aware switch (GitHub #44). Its one-time move from low-power mode is written at
        // the first resolve; until it lands, the switch already reads that answer, so nothing attaches only to stop.
        single {
            AwareSwitch(get()).also { switch ->
                get<CoroutineScope>().launch { val _ = runCatching { switch.migrateFromLowPower() } }
            }
        }
        // Built with the platform's answer, so the posture's first reading on a Battery Saver phone is already on.
        single { BatterySaverState(androidContext().getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) }
        single { PowerMonitor(androidContext(), get(), get()) }
        // Low-power mode's one reading: the user's switch or Battery Saver, lifted on the charger (ADR 2026-10.d44b).
        // SwitchableTransport switches Wi-Fi Aware off on it and MeshService drops the motion heal.
        single {
            LowPowerSource(
                switchOn = get<LowPowerSwitch>().on,
                batterySaver = get<BatterySaverState>().on,
                power = get<PowerStateSource>().state,
                scope = get<CoroutineScope>(),
                log = { msg -> Log.i("LowPower", msg) },
            )
        }
        // The field log (ADR 2026-10.a239): how this phone's radios behaved, kept under noBackupFilesDir and handed
        // over only by the user from Diagnostics. MeshManager drives its session half; the radios record into it.
        single {
            FieldLog(
                journal = FieldJournal(File(androidContext().noBackupFilesDir, FieldJournal.DIR)),
                metrics = get<MeshMetrics>()::snapshot,
                power = get<PowerStateSource>().state,
                enabled = get<SettingsStore>().fieldLogEnabled,
                versionCode = BuildConfig.VERSION_CODE.toLong(),
                staged = File(androidContext().cacheDir, FIELD_LOG_SHARE_DIR),
                lowPower = get<LowPowerSource>().posture,
                // The developer view's event console (ADR 2026-10.s7wg), only where the view is wired.
                tap = if (DEV_VIEW_WIRED) get<EventConsole>() else FieldTap.NONE,
            ).also { log ->
                if (BuildConfig.LORA_PLANE) {
                    // One stream per built board kind, named for the kind (`lora` is Meshtastic's, ADR 2026-11.gsqu Stage 2).
                    BUILT_BOARD_KINDS.forEach { board ->
                        // Resolved at each sample, never here: the plane's status is built from the transport, which this precedes.
                        log.sampler(board.fieldStream) { get<LoraPlaneStatus>(loraPlane(board)).status.value.fieldSample(board) }
                        // Its link edges, resolved at each session's start, on the board session's clock: a retry's due time is on it.
                        log.follower(board.fieldStream) {
                            loraFieldEdges(get<LoraPlaneStatus>(loraPlane(board)).status, board, SystemClock::elapsedRealtime)
                        }
                    }
                }
                // The Internet route every spool line reads against, followed for each mesh session.
                log.follower("net") { netEdges(get<InternetGate>()) }
                // The person's Wi-Fi Aware switch (GitHub #44): with it off, the Aware lines stop on purpose.
                log.follower("aware_switch") { get<AwareSwitch>().on.map { FieldEvent.AwareSwitch(it) } }
                // How Android treats the app's background battery use, at each session's start and on change.
                log.follower("battery") { batteryEdges({ readBattery(androidContext()) }) }
            }
        }
        single { FieldLogExport(androidContext(), get(), get(), get()) }
        // Bridges the mesh blob-exchange to the encrypted DB; materializes transfer temp files under cacheDir.
        single { MeshBlobStore(get(), get(), get(), File(androidContext().cacheDir, "blobtx")) }
        // The prefixes of attachments a link drop cut off, one store for both radios and BlobExchange (#116):
        // session-scoped (MeshManager.start purges it beside the blobtx copies), so no plaintext outlives a session.
        single { PartialBlobs(File(androidContext().cacheDir, "blob-partials"), log = { line -> Log.d("PartialBlobs", line) }) }
        // Demo-screenshot builds (debug-only, `-PseedDemo=true`) swap in a no-op transport that just reports a
        // few connected neighbors (so the UI looks "connected" against the seeded data); the seam returns null
        // in release, where the demo classes don't ship (see the per-variant di/DemoWiring). Production wraps
        // every hardware-supported plane in a CompositeMeshTransport behind the single-transport seam —
        // Bluetooth LE and Wi-Fi Aware, in descending send-preference. Each plane is gated on isSupported() so
        // an unsupported one is simply absent (a device with neither yields an inert, Degraded composite).
        single<MeshTransport> {
            demoTransportOrNull() ?: run {
                val ctx = androidContext()
                // WifiAwareTransport is @RequiresApi(31) (its NDP accept-any responder is API 31): isSupported()'s
                // verdict, with the literal SDK_INT comparison lint reads repeated at the constructor's line below.
                val awareSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && WifiAwareTransport.isSupported(ctx)
                // Knit's switch for the Wi-Fi Aware plane: the person's (Settings › Wi-Fi Aware), a debug build's own
                // (Diagnostics / the bridge's NANOFF; debugNanOff reads false in release) and low-power mode's (never,
                // while it is not offered). Read by the plane's SwitchableTransport and by the advert's flag below.
                val awareOff = awareSwitchedOff(get<AwareSwitch>().on, get<SettingsStore>().debugNanOff, get<LowPowerSource>().posture)
                // The plane's own half of "won't run here" (the radio off by evidence, attaching given up), written by
                // the plane once it is built below; the Bluetooth plane is built first, so it reads it through here.
                val awarePlaneWontRun = MutableStateFlow(false)

                // "This phone won't run Wi-Fi Aware" (GitHub #44), the complement of the Bluetooth advert's FLAG_AWARE:
                // switched off, or the plane says so — never for a plane that is merely dormant or lent to a Wi-Fi
                // Direct group. Constant true without the plane. Starts true: the advert clears the bit at once and
                // sets it only once "will run" has held, so an early true only delays a peer's wake.
                // The Bluetooth plane's constructor takes it, for the advert's flag and its debounce.
                val awareWontRunHere: StateFlow<Boolean> =
                    if (awareSupported) {
                        awareWontRun(awareOff, awarePlaneWontRun).stateIn(get<CoroutineScope>(), SharingStarted.Eagerly, true)
                    } else {
                        MutableStateFlow(true)
                    }
                val children =
                    buildList {
                        // Held for Wi-Fi Aware's ICM rule (GitHub #44): its audio monitor is the one A2DP signal we have.
                        var bluetooth: BluetoothMeshTransport? = null
                        // Descending send-preference: Bluetooth (persistent links) first, then Wi-Fi Aware (ephemeral).
                        if (BluetoothMeshTransport.isSupported(ctx)) {
                            // The side channel is the one seam its flag gates: null keeps every page dark.
                            val sideChannel =
                                if (BuildConfig.BLE_SIDE_PLANE) {
                                    BleSideChannel(ctx, get(), get(), log = { msg -> Log.d("BleSideChannel", msg) })
                                } else {
                                    null
                                }
                            // The debug link cap reads null in release (gated in the store's flow).
                            val linkCap = get<SettingsStore>().debugBleLinkCap
                            // The Coded PHY experiment's mode reads null while BLE_CODED_PHY keeps it dark: OFF here, the one seam.
                            val phyMode = get<SettingsStore>().debugBlePhyMode.map { it ?: CodedPhyMode.OFF }
                            // BLE_GATT_PEERS gates the iPhone reader, its scan filter and the advert flag together (A3).
                            val bt =
                                BluetoothMeshTransport(
                                    ctx,
                                    get(),
                                    get(),
                                    get(),
                                    get(),
                                    get(),
                                    get(),
                                    sideChannel,
                                    linkCap,
                                    gattPeers = BuildConfig.BLE_GATT_PEERS,
                                    phyMode = phyMode,
                                    appVisible = get<AppVisibility>().visible,
                                    // Cold far sightings start nothing under the low-power posture (ADR 2026-10.yvn6's
                                    // 2026-10-20 amendment, ADR 2026-10.d44b): read at each decision, never cached.
                                    lowPower = get<LowPowerSource>().let { source -> { source.current.active } },
                                    partials = get(),
                                    field = get<FieldLog>(),
                                    awareWontRun = awareWontRunHere,
                                    claims = get(),
                                    prover = get(),
                                    // The blinded advert's writer (ADR 2026-11.xp6d, step 5b): the build flag is its one seam,
                                    // the runtime switch and the controller's extended advertising the transport's own gates.
                                    blindAdvert = BuildConfig.BLIND_ADVERT,
                                    blindSwitch = get<SettingsStore>().debugBleBlindAdvert,
                                    tagMarks = get<PresenceKeyRepository>().markStore(get()),
                                    // Android 10/11's location gate on scans (GitHub #72): read on API 29-30 only, by the
                                    // transport; the switch and the app-op, never a position.
                                    scanLocation = AndroidScanLocationGate(ctx),
                                    slots = get(),
                                    slotSpares = pttSlotSpares(),
                                )
                            bluetooth = bt
                            add(bt)
                        }
                        // The explicit SDK_INT guard — redundant with awareSupported — is what lint reads to clear the
                        // @RequiresApi constructor call on this pre-31-reachable line.
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && awareSupported) {
                            // One store is both journals (the attach give-up and the initiator hold, ADR 055 / 2026-09.m8kc).
                            val journals = NanJournalStore(get())
                            val nan =
                                WifiAwareTransport(
                                    ctx,
                                    get(),
                                    get(),
                                    get(),
                                    get(),
                                    get(),
                                    journals,
                                    journals,
                                    get(),
                                    appVisible = get<AppVisibility>().visible,
                                    // A call running (live or walkie) holds the watchdog's Tier-2 kill, which would end it
                                    // (ADR 2026-09.9dnk's 2026-10-20 amendment). Late-bound like onCallSignal below, and
                                    // never true in a build that wires no calls.
                                    callLive = {
                                        val call =
                                            if (CALLS_WIRED) {
                                                runCatching {
                                                    getKoin().getOrNull<CallManager>()?.state?.value
                                                }.getOrNull()
                                            } else {
                                                null
                                            }
                                        call != null && call.phase != CallPhase.Ended
                                    },
                                    field = get<FieldLog>(),
                                    // No ICM while Bluetooth audio streams (A2DP, or a Bluetooth / LE Audio output with
                                    // music active); call audio on a headset (SCO, LE Audio) is not this signal (#362,
                                    // ADR 2026-10.486r). A phone without the Bluetooth plane has no such signal.
                                    audioStreaming = bluetooth?.radioContended ?: NOT_CONTENDED,
                                    // The 5 GHz ICM picks stay debug-only until a cross-band delivery trial passes.
                                    fiveGhzRules = BuildConfig.DEBUG,
                                    wontRunHere = awarePlaneWontRun,
                                    claims = get(),
                                    prover = get(),
                                    // Custody's word on each peer (the carry ledger): the hold-off's progress, and the
                                    // link held while an answer to its peer is live.
                                    custody = get(),
                                )
                            // The switch stops the plane live in every build. Log.i: release keeps it, so a bugreport
                            // shows the plane stopped for it.
                            add(SwitchableTransport(nan, awareOff, get(), { msg -> Log.i("WifiAwareTransport", msg) }))
                        }
                        // The LoRa planes ride LAST — lowest send-preference, fast-plane only: one child per built board kind
                        // (ADR 2026-11.gsqu, Stage 2; Meshtastic's alone until Stage 5). Gated on the flag; the classes stay
                        // in the APK but are never resolved when off.
                        if (BuildConfig.LORA_PLANE) BUILT_BOARD_KINDS.forEach { board -> add(get<LoraMeshTransport>(loraPlane(board))) }
                        // A contact's direct Internet links ride after every radio (ADR 2026-10.a5yj): the lowest
                        // preference, so a peer a radio also links is served by the radio, and in this place the plane
                        // is told which peers a radio links (suppressDataPath) while LoRa's election never sees it.
                        if (DIRECT_LINKS_WIRED) add(directLinkPlane())
                    }
                CompositeMeshTransport(children, get(), get()) { msg ->
                    Log.d("CompositeMeshTransport", msg)
                }
            }
        }
        // The E2E message cipher, built from this device's identity private keysets.
        single {
            val keys = get<IdentityKeyStore>().keys()
            MessageCrypto(keys.hybridPrivate, keys.sigPrivate)
        }
        // This phone's half of a link proof (ADR 2026-11.264w): its identity bundle's raw keys and its identity signer.
        single { LinkProver(get<IdentityKeyStore>().keys().publicBundle, get<MessageCrypto>()::signRaw) }
        // THE ratchet lock, shared by the DM and group session services: group seed adoption runs inside
        // a DM commit, so one instance makes the lock-order question vanish by construction.
        single(ratchetMutex) { Mutex() }
        // The other half of that contract: the transaction both services open BEFORE taking the lock, so
        // every critical section acquires the DB and the mutex in one global order. Room's withWriteTransaction
        // is reentrant per coroutine, so the decrypt path (which already wraps its commit) just joins.
        single<SessionTransactor> {
            val db = get<KnitDatabase>()
            object : SessionTransactor {
                override suspend fun <T> transact(block: suspend () -> T): T = db.withWriteTransaction { block() }
            }
        }
        // Option (d)'s coalesced writer of the answered-init record into `identity.key` (the session-set contract §3).
        single {
            val identityKeys = get<IdentityKeyStore>()
            val settings = get<SettingsStore>()
            AnsweredInitWriter(
                scope = CoroutineScope(get<CoroutineScope>().coroutineContext + Dispatchers.IO),
                write = identityKeys::recordAnsweredInits,
                forgetStored = identityKeys::forgetAnsweredWhere,
                clock = System::currentTimeMillis,
                log = { line -> Log.w("AnsweredInitWriter", line) },
                // `BlockListWatch` took the peer out of the record; its next init must not put it back.
                blocked = { peerId -> peerId in settings.blockedNodeIds.first() },
            )
        }
        // The DM epoch-ratchet session service (crypto scheme v2). Identity access is lambda-mediated so
        // the service itself stays Android-free and plain-JVM-testable; the store is the Room-backed
        // RatchetStore bound in appModule.
        single {
            val identityKeys = get<IdentityKeyStore>()
            val metrics = get<MeshMetrics>()
            val pqPins = PeerPqRepository(get<KnitDatabase>())
            RatchetSessions(
                store = get(),
                dhIdentityPriv = identityKeys::dhIdentityPrivate,
                spkPrivFor = identityKeys::prekeyPrivFor,
                // Post-quantum (ADR 2026-11.d97g): our KEM prekeys' seeds, the peer's lock and readiness read under the seal's
                // lock (the pin table, never the profile row), and the `pqRoots` counter.
                kemSeedFor = identityKeys::pqPrekeySeedFor,
                pqPeer = { peerId ->
                    val locked = pqPins.locked(peerId)
                    PqReadiness.ratchetPeer(
                        on = get<PostQuantumSwitch>().isOn(),
                        locked = locked,
                        held = if (locked) pqPins.keys(peerId) else null,
                        now = System.currentTimeMillis(),
                    )
                },
                onPqRoot = { metrics.onPqRoot() },
                // The lock binds only the keep set (contract §8, revision 10), read outside the facade's lock.
                pqKept = { peerId -> get<MeshManager>().pqKeepSet().keeps(peerId) },
                // pqxdh revision 16's group-only budget, drawn at a lock declaration's mint toward a peer whose DM isn't
                // accepted (kept only through a roster; the session-set contract's revisions 189 and 190), read outside the lock.
                groupOnlyBudget = PqResetBudget(RatchetSessions.GROUP_ONLY_RESETS_PER_HOUR),
                drawsOnGroupBudget = { peerId ->
                    !AcceptanceSnapshot
                        .of(get<SettingsStore>(), get<PeerRepository>(), get<MessageRepository>(), get<Identity>().nodeId())
                        .isAccepted(peerId)
                },
                mutex = get(ratchetMutex),
                transact = get(),
                log = { line -> Log.w("RatchetSessions", line) },
                onReclaimed = { metrics.onRatchetReclaimed() },
                // The session set (ADR 2026-12.p57z): its store is the Room repository bound as `store` (`RatchetRepository`
                // implements both seams), the peer's pinned prekey id for §5's candidacy, and a restore's held reset as §10's
                // state loss. Resolved at call time, like the rest.
                peerSpkId = { peerId -> get<PeerRepository>().find(peerId)?.prekeyId },
                // §5 (revision 175): the pinned signed prekey a set seal decides on, read under its lock.
                pinnedPrekey = { peerId -> get<PeerRepository>().find(peerId)?.let(::pinnedPrekeyOf) },
                stateLostToward = { peerId -> get<MeshManager>().restoreStateLost(peerId) },
                // Option (d)'s record (§3): each v4 init answered in the set joins `identity.key`, the rewrites coalesced.
                // The restored record reaches the entry through the restore mark (`ratchet_set_restored.answered`).
                onAnswered = get<AnsweredInitWriter>()::record,
                // §1's seal-side entry reads our own post-quantum switch; §12's counters (contract §12).
                pqOn = { get<PostQuantumSwitch>().isOn() },
                onSetCounted = { counter -> metrics.onSessionSet(counter) },
                // A session the peer started and we never sealed on exports only for a DM the user accepted (ADR
                // 2026-11.sc3w): the same predicate the intro answer gate reads. Resolved at call time, like the rest.
                exportsQuiet = { peerIds ->
                    val acceptance =
                        AcceptanceSnapshot.of(
                            get<SettingsStore>(),
                            get<PeerRepository>(),
                            get<MessageRepository>(),
                            get<Identity>().nodeId(),
                        )
                    peerIds.filterTo(HashSet()) { acceptance.isAccepted(it) }
                },
                // A set peer's scopes export only for a peer the user accepted (the session-set contract §11, revision 113):
                // its DM accepted, verified or written to, or a member of an active group the same rule accepts, and never a
                // peer in `blockedNodeIds`. One snapshot and one read of the groups per call.
                exportsSet = { peerIds ->
                    val acceptance =
                        AcceptanceSnapshot.of(
                            get<SettingsStore>(),
                            get<PeerRepository>(),
                            get<MessageRepository>(),
                            get<Identity>().nodeId(),
                        )
                    val active = get<GroupRepository>().active()
                    acceptance.admitsSetExport(peerIds, get<SettingsStore>().blockedNodeIds.first()) { active }
                },
            )
        }
        // The group sender-key session service (crypto scheme v2's group form, docs/GROUP_FORWARD_SECRECY.md).
        single { GroupRatchetSessions(store = get(), mutex = get(ratchetMutex), transact = get()) }
        // The LoRa (Meshtastic-over-BLE) plane. The GATT dialer is the only android.bluetooth importer for
        // the feature; the session is pure over it, and the transport is a fast-plane-only composite child.
        // All lazy — resolved only when BuildConfig.LORA_PLANE adds the child, so release never instantiates them.
        // Each per-kind definition carries its kind's qualifier (`loraPlane`, ADR 2026-11.gsqu Stage 2).
        single<MeshtasticGattDialer> { MeshtasticGatt(androidContext(), get()) }
        single<MeshtasticLink>(loraPlane(BoardKind.MESHTASTIC)) {
            MeshtasticSession(
                dialer = get(),
                scope = get(),
                now = SystemClock::elapsedRealtime,
                log = { line -> Log.d("MeshtasticLink", line) },
            )
        }
        // Demo builds fake the bonded list (no adapter on an emulator); production reads the real one.
        single<BoardDirectory> { demoBoardDirectoryOrNull() ?: BondedBoardDirectory(androidContext()) }
        single<MeshPostSink> { get<MeshManager>() }
        // Which kind's sink a compact DM goes through (ADR 2026-11.gsqu, Stage 2): the bound kind's, Meshtastic's with none
        // bound; never the board map. What MeshManager binds.
        single {
            LoraDirectRouter(
                planes = BUILT_BOARD_KINDS.associateWith { board -> { get<LoraDirectSink>(loraPlane(board)) } },
                boundKind = { get<SettingsStore>().boundBoardKind.first() },
            )
        }
        // The compact DM's pair seal (ADR 2026-10.x9fa): the transport seals and opens with it, and MeshManager keeps its
        // pair index on the peer table. Lazy like the rest of the plane, so a build without it never derives a pair.
        single { LoraDirectSeal(ownDhPrivate = get<IdentityKeyStore>()::dhIdentityPrivate) }
        // Meshtastic's plane, one call (ADR 2026-11.gsqu, Stage 5a-2): the transport, its sinks and its face. A demo build
        // reports a connected, Knit-provisioned board without dialling one (see DemoWiring).
        loraPlaneOf(
            BoardKind.MESHTASTIC,
            logTag = "LoraMeshTransport",
            plane = { log ->
                meshtasticPlane(
                    link = get(loraPlane(BoardKind.MESHTASTIC)),
                    scope = get(),
                    metrics = get(),
                    clock = SystemClock::elapsedRealtime,
                    log = log,
                    onPublicPost = { post -> get<MeshPostSink>().onPublicPostHeard(post) },
                    // The bound board's node number and its CRC-bound key, persisted so the profile can advertise them
                    // (ProfileContent.loraNode / loraKey) in one write — one profile republish, not two. Under the address
                    // the reporting session dialled, and only while that is still the bound one, compared inside the
                    // settings edit: a handshake that finishes after an unbind, a cross-kind bind or a rebind to another
                    // board writes nothing back. None configured, nothing written.
                    onBoardBound = { board ->
                        bindingAddress(board.dialled, get<LoraMeshTransport>(loraPlane(BoardKind.MESHTASTIC)).configuredAddress)?.let {
                            get<SettingsStore>().setLoraBoard(board.nodeNum.toLong(), board.key, dialled = it)
                        }
                    },
                )
            },
            // The two per-plane switches are folded first so the whole config stays inside `combine`'s typed five-flow
            // arity — the same fold ChatListViewModel/ChatViewModel make for the same reason.
            config = { settings ->
                combine(
                    settings.loraEnabled,
                    settings.loraDeviceAddress,
                    settings.loraChannelIndex,
                    combine(settings.loraDmEnabled, settings.loraRoomEnabled, ::Pair),
                ) { on, addr, ch, (dms, room) ->
                    if (on && addr != null) LoraConfig(addr, ch, dms, room) else null
                }
            },
            boardMap = { flow { emitAll(get<MeshManager>().loraBoardMap()) } },
            face = { demoLoraPlaneOrNull() },
        )
        // MeshCore's plane (ADR 2026-11.gsqu, Stage 5a-2), only where the build carries it (`BuildConfig.MESHCORE_PLANE`,
        // debug-only): the NUS GATT client, the session over it, and the plane over the session. A release build defines
        // none of it. The board's inbox is Knit's (the maintainer's Stage 5 decisions); teaching contacts and the inbox
        // claim are Stage 5b's, so no DM goes yet (an empty board map) and `bindMeshcoreDirect` stays unbound.
        if (BoardKind.MESHCORE in BUILT_BOARD_KINDS) {
            single<MeshcoreDialer> { MeshcoreGatt(androidContext(), get()) }
            // The setup records under SQLCipher (ADR 2026-11.gsqu's Stage 5b-2 amendment): the consent gate's half on this phone.
            // The DAO is its own definition, as every other DAO is (`appModule`), so `KoinGraphVerifyTest` resolves the store.
            single { get<KnitDatabase>().meshcoreSetupDao() }
            single { MeshcoreSetupStore(get()) }
            single(loraPlane(BoardKind.MESHCORE)) {
                MeshcoreSession(
                    dialer = get(),
                    scope = get(),
                    now = SystemClock::elapsedRealtime,
                    wallClock = System::currentTimeMillis,
                    log = { line -> Log.d("MeshcoreSession", line) },
                    // The setup records, the single source of consent, read and written by the session's actor alone.
                    records = get<MeshcoreSetupStore>(),
                    // What the board binds its key to for the sealed profile's proof (ADR 2026-11.gsqu, Stage 5d).
                    ownNode = { get<Identity>().nodeId() },
                )
            }
            loraPlaneOf(
                BoardKind.MESHCORE,
                logTag = "MeshcorePlane",
                plane = { log ->
                    meshcorePlane(
                        session = get(loraPlane(BoardKind.MESHCORE)),
                        scope = get(),
                        clock = SystemClock::elapsedRealtime,
                        log = log,
                        wallClock = System::currentTimeMillis,
                        // The board's public key and the bind's signature under the address its session dialled, while
                        // that is still the bound one (`MeshcoreClaimStore.setBoardKey`'s rule), only while this phone's setup
                        // record consents for that board; null withdraws both (a board never set up, a Restore, an unbind:
                        // security S2). Both off the session's consent alone (Stage 5d). Never in a log or the bridge.
                        onBoardKey = { key, sig, dialled ->
                            bindingAddress(dialled, get<LoraMeshTransport>(loraPlane(BoardKind.MESHCORE)).configuredAddress)?.let {
                                writeMeshcoreClaim(get(), { get<Identity>().nodeId() }, key, sig, dialled = it)
                            }
                        },
                        // The MeshCore room's inbound half (ADR 2026-11.gsqu's Stage 6 amendment): a judged stranger's post off
                        // slot 0, delivered into `Conversations.MESHCORE_PUBLIC` across the seam as the room's own value, read
                        // for a mention of the board's name as its face carries it now (the 2026-11-19 amendment).
                        onPublicPost = { post ->
                            val ownName =
                                get<LoraMeshTransport>(loraPlane(BoardKind.MESHCORE))
                                    .status.value.meshcore
                                    ?.handle
                            get<MeshPostSink>().onMeshcorePostHeard(meshcoreHeard(post, ownName))
                        },
                    )
                },
                // The board reports its own Knit slot (`MeshcoreHooks.boundSlot`): the config's index is never read.
                config = { settings ->
                    combine(
                        settings.loraEnabled,
                        settings.meshcoreDeviceAddress,
                        settings.loraDmEnabled,
                        settings.meshcoreRoomEnabled,
                    ) { on, addr, dms, room ->
                        if (on && addr != null) LoraConfig(addr, MeshcoreHooks.NO_CONFIGURED_SLOT, dms, room) else null
                    }
                },
                // The direct contacts' MeshCore keys (`MeshManager.meshcoreBoardMap`), in the core's form. Its first emission
                // is the stores' real state (Room and DataStore flows, combined), never a placeholder: an empty map is a taught
                // set of nothing, which the Ready reconcile turns into removals (`meshcoreBoardHolders` adds no start value).
                boardMap = { meshcoreBoardHolders(flow { emitAll(get<MeshManager>().meshcoreBoardMap()) }) },
                // The custom-name post consent lasts until the board is under its default again (ADR 2026-11.f4d3): watched
                // on the app's scope for as long as the plane exists, whatever screen is open.
                onBuilt = { transport ->
                    val settings = get<SettingsStore>()
                    get<CoroutineScope>().launch {
                        meshcoreCustomNameConsentReset(transport.status, settings::clearMeshcoreCustomNameConsent)
                    }
                },
            )
            // The Forget (ADR 2026-11.gsqu's Stage 7 amendment): the radio screen's and the bridge's one path, on the app's scope.
            single {
                meshcoreForget(
                    scope = get(),
                    settings = get(),
                    hooks = { get<LoraMeshTransport>(loraPlane(BoardKind.MESHCORE)).kindHooks as MeshcoreHooks },
                    log = { line -> Log.d("MeshcorePlane", line) },
                )
            }
        }
        // The Internet (spool) plane's socket factory. Cleartext `ws://` is a debug-build affordance for a
        // LAN daemon (which terminates no TLS of its own); release and staging accept `wss://` only, so a
        // shipped build cannot be pointed at a plaintext relay. The plane itself stays dark until the user
        // opts in AND configures a spool — see SettingsStore.spoolEnabled.
        // The socket's keepalive follows the route: a 25 s ping on Wi-Fi, four minutes on cellular, chosen per
        // dial off the gate's snapshot (net/AndroidInternetGate is the one reader of NetworkCapabilities).
        single<SpoolDialer> {
            OkHttpSpoolDialer(allowCleartext = BuildConfig.DEBUG, clientFor = OkHttpSpoolDialer.clientFor(get<InternetGate>()::routeKind))
        }
        // The ticket key swap (experimental, ADR 2026-10.3sk7): one POST to the issuer an invite named, bound to the
        // validated default network as the link-preview fetch is. Defined only where Knit Anywhere is (ANYWHERE_WIRED).
        if (ANYWHERE_WIRED) {
            single<TicketIssuer> {
                val gate = get<AndroidInternetGate>()
                val base = OkHttpTicketIssuer.baseClient()
                OkHttpTicketIssuer(
                    clientFor = { gate.currentNetwork()?.let { OkHttpTicketIssuer.bound(base, it) } },
                    allowCleartext = BuildConfig.DEBUG,
                )
            }
        }
        // Constructor order: transport, messages, receipts, groups, reactions, pins, peers, metPeers, identity,
        // settings, blobs, imageScreening, blobStore, partials, forwardStore, notifier, textModeration,
        // messageCrypto, ratchet, groupRatchet, groupRoots, scope, metrics, ledger, db, spoolDialer.
        single {
            MeshManager(
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                // The commons store is the feature's one seam into the mesh: null while the build hides the
                // feature (`BuildConfig.COMMONS`), so no room is derived into the scope table, subscribed,
                // posted to, or swept for members — the plane behaves exactly as it did before §7.4.
                commons = if (BuildConfig.COMMONS) get() else null,
                // The one carry ledger, the forward store's reader too (di/AppModule).
                carryLedger = get(),
                // The platform's validated-default-network stream (net/AndroidInternetGate): a new route
                // re-dials a relay the plane is backing off from at once (work item 50).
                routeChanges = get<InternetGate>().routeChanges,
                // The TURN servers to measure (C-7.6-52), for the call graph's measurer, where live calls are wired.
                onTurnHosts = { hosts -> if (LIVE_CALLS_WIRED) getKoin().getOrNull<TurnTargets>()?.hosts?.value = hosts },
                // ...and the snapshot the plane reads before each dial: no validated route, no dial.
                online = get<InternetGate>()::isOnline,
                // Whether this phone's network is metered: a fast-only blob want asks over a contact's direct link only
                // from an unmetered one (ADR 2026-10.js2p, a5yj).
                blobMetered = get<InternetGate>()::isMetered,
                publicChannel = { body -> get<PublicChannelSink>(loraPlane(BoardKind.MESHTASTIC)).postToPublicChannel(body) },
                // The MeshCore room's (Stage 6): its own kind's plane, and only while a MeshCore board is the bound one.
                meshcorePublicChannel = { body, consented ->
                    postToMeshcorePublic(
                        bound = get<SettingsStore>().boundBoardKind.first(),
                        postPublic =
                            if (BoardKind.MESHCORE in
                                BUILT_BOARD_KINDS
                            ) {
                                get<LoraMeshTransport>(loraPlane(BoardKind.MESHCORE))::postPublic
                            } else {
                                null
                            },
                        body = body,
                        consented = consented,
                    )
                },
                // ...and what became of a post it queued: resolved at collection, as the plane is lazy.
                meshcorePostsEnded =
                    if (BoardKind.MESHCORE in BUILT_BOARD_KINDS) {
                        flow { emitAll(meshcorePostEnds(get<LoraMeshTransport>(loraPlane(BoardKind.MESHCORE)).publicPostsEnded)) }
                    } else {
                        emptyFlow()
                    },
                onTransferSignal = { sender, payload, sentAt -> get<TransferManager>().onSignal(sender, payload, sentAt) },
                // Peer updates (ADR 2026-11.29m7), resolved late like the transfer hook; nothing in a build without them.
                onAppUpdateSignal = { sender, payload, fromOwnLink ->
                    if (BuildConfig.PEER_UPDATE) get<PeerUpdates>().onSignal(sender, payload, fromOwnLink) else null
                },
                // Voice calls (experimental, `CALLS_WIRED` — di/CallWiring): resolved late like the transfer hook, and
                // never allowed to throw into the inbound path (rules/mesh.md). Nothing in a build that wires no calls.
                onCallSignal = { sender, payload, sentAt ->
                    if (CALLS_WIRED) {
                        runCatching { getKoin().getOrNull<CallManager>()?.onSignal(sender, payload, sentAt) }
                            .onFailure { Log.w("KnitCall", "call signal dropped: ${it.javaClass.simpleName}") }
                    }
                },
                // A walkie chunk (§3.11) goes the same late-bound, never-throwing way, where the walkie is wired.
                onCallTalk = { sender, chunk, sentAt, frameBytes, viaRelay ->
                    if (WALKIE_WIRED) {
                        runCatching { getKoin().getOrNull<CallManager>()?.onTalk(sender, chunk, sentAt, frameBytes, viaRelay) }
                            .onFailure { Log.w("KnitCall", "walkie chunk dropped: ${it.javaClass.simpleName}") }
                    }
                },
                // The group walkie's beacons and chunks (ADR 2026-11.ry36, `GROUP_WALKIE_WIRED`) go the same late-bound,
                // never-throwing way, to the group session and the call layer; nothing without it. Every beacon of a group
                // this phone holds reaches the call layer, joined or not: one for a session it is not in is an offer.
                groupWalkieWired = GROUP_WALKIE_WIRED,
                // ADR 2026-12.f92p: where group casts are wired, every group-form HERE carries its cast flag.
                groupCastsWired = GROUP_CASTS_WIRED,
                groupTalkWanted = { groupId, sender ->
                    GROUP_CASTS_WIRED && getKoin().getOrNull<GroupCallManager>()?.hearsFrom(groupId, sender) == true
                },
                onGroupBeacon = { sender, groupId, beacon, stamp, cast ->
                    GROUP_WALKIE_WIRED &&
                        runCatching { getKoin().getOrNull<GroupCallManager>()?.onBeacon(sender, groupId, beacon, stamp, cast) == true }
                            .onFailure { Log.w("KnitCall", "group call beacon dropped: ${it.javaClass.simpleName}") }
                            .getOrDefault(false)
                },
                // A member's own committed rejoin of a group, the same late-bound, never-throwing way: the call layer
                // hands them its HERE pairwise while it is in a session there (ADR 2026-11.ry36's amendment).
                onGroupRejoin = { groupId, member, floored ->
                    if (GROUP_WALKIE_WIRED) {
                        runCatching { getKoin().getOrNull<GroupCallManager>()?.onRejoin(groupId, member, floored) }
                            .onFailure { Log.w("KnitCall", "group call rejoin dropped: ${it.javaClass.simpleName}") }
                    }
                },
                groupTalkKey = { sender, kid ->
                    if (GROUP_WALKIE_WIRED) {
                        runCatching {
                            getKoin().getOrNull<GroupCallManager>()?.talkKey(
                                sender,
                                kid,
                            )
                        }.getOrNull()
                    } else {
                        null
                    }
                },
                // A lane invite's key (ADR 2026-12.fc65), the same late-bound, never-throwing way: the sender's newest key in
                // the joined session; and the opened invite, to the lane's controller where the lane is wired.
                groupLaneKey = { sender, kid ->
                    if (GROUP_WALKIE_WIRED) {
                        runCatching { getKoin().getOrNull<GroupCallManager>()?.laneKey(sender, kid) }.getOrNull() ?: LaneKeyLookup.NotJoined
                    } else {
                        LaneKeyLookup.NotJoined
                    }
                },
                onGroupLaneInvite = { sender, groupId, sid, kid, invite ->
                    if (GROUP_LANE_WIRED) {
                        runCatching {
                            val ticket =
                                GroupLaneTicket(GroupCredentials(invite.s, invite.p), invite.o, invite.k.copyOf(), kid)
                            getKoin().getOrNull<GroupLaneController>()?.onInvite(sender, groupId, sid, ticket)
                        }.onFailure { Log.w("KnitCall", "group lane invite dropped: ${it.javaClass.simpleName}") }
                    }
                },
                onGroupCallTalk = { sender, kid, chunk, sentAt, frameBytes, viaRelay ->
                    if (GROUP_WALKIE_WIRED) {
                        runCatching { getKoin().getOrNull<CallManager>()?.onGroupTalk(sender, kid, chunk, sentAt, frameBytes, viaRelay) }
                            .onFailure { Log.w("KnitCall", "group walkie chunk dropped: ${it.javaClass.simpleName}") }
                    }
                },
                // A direct link's offer or answer (ADR 2026-10.a5yj) goes the same late-bound, never-throwing way.
                onLinkSignal = { sender, signal, sentAt, viaRadio -> onLinkSignal(sender, signal, sentAt, viaRadio) },
                extraCapabilities = CALL_CAPABILITIES or DIRECT_LINK_CAPABILITIES,
                postQuantum = get(),
                // Getting tickets is Knit Anywhere's (ANYWHERE_WIRED): without it this phone holds no key and asks no issuer.
                ticketKeys = if (ANYWHERE_WIRED) get<TicketKeyStore>() else null,
                ticketIssuer = if (ANYWHERE_WIRED) get<TicketIssuer>() else null,
                freeKeys = if (ANYWHERE_WIRED) get<TicketKeyStore>() else null,
                accountIssuer = if (ANYWHERE_WIRED) get<TicketIssuer>() as? AccountIssuer else null,
                deviceKeys = if (ANYWHERE_WIRED) get<TicketKeyStore>().devices else null,
                allowCleartext = BuildConfig.DEBUG,
                // The supporter badge (ADR 2026-10.r99s): the journal in every build, the issuer beside the ticket swap's.
                badgeJournal = get<BadgeStore>(),
                // The sealed profile's MeshCore claim (ADR 2026-11.gsqu, Stage 4): read in every build, claimed only once
                // `bindMeshcoreDirect` is bound, which Stage 5 does here beside `bindLoraDirect`.
                meshcoreClaims = get<MeshcoreClaimStore>(),
                badgeIssuer = if (ANYWHERE_WIRED) get<TicketIssuer>() as? BadgeIssuer else null,
                badgePins = BadgeKeys.forBuild(BuildConfig.DEBUG),
                identities = get(),
                quotes = get(),
                notificationLabels = { notificationLabels(androidContext()) },
                // The ThumbHashes messages carried (ADR 2026-11.sv25): the one store the chat UI reads too (di/AppModule).
                previewThumbs = get(),
                // Ask the best holder of a blob rather than the likeliest (ADR 2026-10.6e5t).
                blobHolderQuery = BlobExchange.HolderQuery(enabled = BuildConfig.BLOB_QUERY),
                fieldLog = get(),
                // The home relay (ADR 2026-10.8kfx); the directory is read only where the build says it is live.
                homes = get<HomeStore>(),
                directory = if (BuildConfig.SPOOL_DIRECTORY) AndroidPublicSpoolDirectory(get()) else null,
                // The presence key (ADR 2026-11.xp6d): handed to direct contacts only, its daily advance floor on a clock that
                // counts deep sleep. This phone's own keys are minted and sent where the build says (`PRESENCE_KEYS`).
                directContacts = get(),
                elapsedRealtime = SystemClock::elapsedRealtime,
                sendsPresenceKeys = BuildConfig.PRESENCE_KEYS,
                // The reader's read marks (ADR 2026-11.z6jw): the Koin single the UI's mark path shares.
                readMarks = get(),
                // The session set's answered-init writer (§3): flushed at stop, told by `BlockListWatch` and a removal.
                answeredInits = get(),
                // A lost database key's mark (revision 176): read at start, before the transport, then cleared.
                databaseLoss = get(),
                // A DM's "session was reset" lines: a diagnostic, in debug builds only.
                sessionResetNotices = BuildConfig.DEBUG,
            ).also { manager ->
                // The compact LoRa DM (ADR 2026-10.x9fa), where the build carries the plane: the transport is reached at
                // call time, the seam the two constructions need one late edge for. Unbound, the profile never claims it.
                if (BuildConfig.LORA_PLANE) {
                    manager.bindLoraDirect(sinkFor = { peerId -> get<LoraDirectRouter>().sinkFor(peerId) }, seal = get())
                }
                // The MeshCore DM door (ADR 2026-11.gsqu, Stage 5b-2), bound here, before anything starts the manager
                // (`bindMeshcoreDirect`'s KDoc: bound after `start()` every start mints twice), and only where the MeshCore
                // child is built. This is what lets our sealed profile claim the door — and makes Stage 5b-1's accepted leak
                // live: an audience-only mint seals only the peers whose answer changed (the maintainer, 2026-11-13).
                if (bindsMeshcoreDirect(BUILT_BOARD_KINDS)) manager.bindMeshcoreDirect()
            }
        }
        // UI ViewModels, MeshService, and the notification/debug entry points bind this narrow facade (not
        // the concrete orchestrator) so they can be tested against a fake. It wraps the MeshManager single: its
        // start, stop and restart run on one worker thread, never the main thread their callers are on (ADR 2026-11.tmkt).
        single<MeshController> { OffMainMeshController(get<MeshManager>(), OffMainMeshController.newWorker()) }
        // Direct Wi-Fi file transfer (transfer/): the radio and storage seams, the sealed-DM signaling seam
        // (MeshManager) and the one state machine. Its inbound half reaches it through MeshManager's
        // onTransferSignal hook above, resolved late so neither singleton constructs the other. The radio is
        // shared with a call between neighbours (call/DirectCallPath) through one lease; the transfer holds its view.
        // A phone where hosting a group takes the phone down never hosts one (ADR 2026-10.w3dw): a generic system image
        // over an older vendor, known at start, or a latch after it died hosting twice. The lease asks it before every
        // group of ours goes up; KnitApplication settles what the previous process left.
        single<DirectHostJournal> { DirectHostStore(get()) }
        single {
            DirectHostGuard(
                journal = get(),
                exits = get<ProcessExitReasons>()::lastExit,
                stamp = modelGuardStamp(BuildConfig.VERSION_CODE, Build.FINGERPRINT.orEmpty()),
                genericImage = get<DeviceImage>().genericOnOlderVendor,
                elapsed = SystemClock::elapsedRealtime,
                log = { line -> Log.i("KnitTransfer", line) },
            )
        }
        single { DirectWifiLease(AndroidDirectWifi(androidContext(), get<MeshTransport>()), gate = get<DirectHostGuard>()) }
        single<DirectWifi> { get<DirectWifiLease>().leasedTo(DirectWifiLease.TRANSFER) }
        single<TransferFiles> { AndroidTransferFiles(androidContext()) }
        single<TransferSignals> { get<MeshManager>() }
        single {
            TransferManager(
                messages = get(),
                signals = get(),
                wifi = get(),
                files = get(),
                scope = get<CoroutineScope>(),
                selfId = { get<Identity>().nodeId() },
                peerNearby = { id -> get<MeshController>().neighbors.value.any { it.nodeId == id } },
                log = { line -> Log.i("KnitTransfer", line) },
                // Translation models over the same link (ADR 2026-11.ejn8), where the build packages translation.
                models = getOrNull<TransferModels>(),
                // This app's own update over the same link (ADR 2026-11.29m7), where the build takes peer updates.
                app =
                    if (BuildConfig.PEER_UPDATE) {
                        AndroidAppUpdateFiles(
                            build = get(),
                            staging = get(),
                            updates = { get<PeerUpdates>() },
                            ownPackage = androidContext().packageName,
                            log = { line -> Log.i("KnitUpdate", line) },
                        )
                    } else {
                        null
                    },
            )
        }
        // Peer updates (ADR 2026-11.29m7): the staging is defined in every build, since any update clears it
        // (`BootReceiver`); the rest is read only where `BuildConfig.PEER_UPDATE` is on.
        single { UpdateStaging(File(androidContext().noBackupFilesDir, "update")) }
        single { AndroidAppBuild(androidContext(), mayHost = { get<TransferManager>().mayOffer() }) }
        single<UpdateSignals> { get<MeshManager>() }
        single {
            val scope = get<CoroutineScope>()
            PeerUpdates(
                local = { get<AndroidAppBuild>().local() },
                signals = get(),
                neighbors =
                    get<MeshController>()
                        .neighbors
                        .map { near -> near.mapTo(HashSet()) { peer -> peer.nodeId } }
                        .stateIn(scope, SharingStarted.Eagerly, emptySet()),
                candidate = { id -> get<MeshManager>().mayAnnounceUpdateTo(id) },
                scope = scope,
                sdkInt = Build.VERSION.SDK_INT,
                log = { line -> Log.i("KnitUpdate", line) },
                blocked = get<SettingsStore>().blockedNodeIds,
                // The newer phone's card for each ask (29m7's amendment). The repository is resolved at the first
                // write, not here: the encrypted database may not be open yet. A failed write loses that one change.
                rows = { peer, record, askedAt ->
                    try {
                        get<MessageRepository>().save(record.toEntity(peer, get<Identity>().nodeId(), askedAt))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (
                        @Suppress("TooGenericExceptionCaught") e: Exception,
                    ) {
                        Log.i("KnitUpdate", "update: the ask's card was not saved (${e.javaClass.simpleName})")
                    }
                },
            )
        }
        single { UpdateInstaller(androidContext(), get(), get()) { line -> Log.i("KnitUpdate", line) } }
        // One place that turns settings + `spoolStatus()` into the relay facts the chat indicator, the
        // relay settings screen and Diagnostics all read.
        single { RelayStatusRepository(get(), get()) }
        // Free accounts' notice and switch (docs/VOICE_CALLS.md C-7.6-34): defined only where Knit Anywhere is.
        if (ANYWHERE_WIRED) {
            single {
                FreeUploads(
                    get<RelayStatusRepository>().statuses,
                    get<TicketKeyStore>(),
                    get<TicketKeyStore>(),
                    get<SettingsStore>(),
                    FreeIssuers.expectedAm(androidContext().resources.getStringArray(R.array.free_issuer_am)),
                )
            }
        }
        // The LoRa plane's UI face is each kind's own (`loraPlaneOf`): the transport where the build ships the plane, a dark
        // stand-in otherwise, the demo plane for Meshtastic's in a demo build. Its facts feed the header glyph, the DM
        // notice and the composer hint.
        // The aggregate every screen reads, over each built kind's face: the bound kind's facts, and each kind's apart.
        single { LoraStatusRepository(get(), BUILT_BOARD_KINDS.associateWith { board -> get<LoraPlaneStatus>(loraPlane(board)) }) }
        // The Wear OS status service (ADR 2026-09.wetm, `BuildConfig.WEAR_STATUS`): defined only while lit, so a dark
        // build has nothing for `MeshService` to resolve — its `getOrNull` is the one seam. It reads the same
        // repositories the header does, and nothing it serves is framed onto the mesh. It serves only while the
        // user's Settings › Watch switch is on.
        if (BuildConfig.WEAR_STATUS) {
            single { WearStatusSource(get(), get(), get(), get(), get(), get<ForwardRepository>(), get()) }
            single {
                WearStatusServer(
                    androidContext(),
                    get(),
                    get<CoroutineScope>(),
                    get<SettingsStore>().wearStatusEnabled,
                    // `BuildConfig.WEAR_STATUS_LE`'s one seam: off (a shipped build), no GATT service and no pause advert.
                    leFallback = BuildConfig.WEAR_STATUS_LE,
                )
            }
        }
    }
