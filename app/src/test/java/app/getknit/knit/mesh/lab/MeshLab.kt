package app.getknit.knit.mesh.lab

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room3.PooledConnection
import androidx.room3.Room
import androidx.room3.Transactor
import androidx.room3.executeSQL
import androidx.room3.useReaderConnection
import androidx.room3.useWriterConnection
import androidx.room3.withWriteTransaction
import androidx.test.core.app.ApplicationProvider
import app.getknit.knit.TextLimits
import app.getknit.knit.badge.BadgeKeys
import app.getknit.knit.badge.PeerBadges
import app.getknit.knit.call.CallManager
import app.getknit.knit.call.CallPhase
import app.getknit.knit.call.CallSignals
import app.getknit.knit.call.CallWalkie
import app.getknit.knit.call.GroupCallLeft
import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.call.TurnServer
import app.getknit.knit.call.TurnSource
import app.getknit.knit.call.beaconRound
import app.getknit.knit.call.castAsk
import app.getknit.knit.clampToUtf16
import app.getknit.knit.contacts.ContactCards
import app.getknit.knit.contacts.ContactImporter
import app.getknit.knit.contacts.ContactRemover
import app.getknit.knit.contacts.DirectContacts
import app.getknit.knit.data.AttachmentIdentities
import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.BlobRepository
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.data.LabelAnchors
import app.getknit.knit.data.LabelFade
import app.getknit.knit.data.LocalMessageDelete
import app.getknit.knit.data.MeshBlobStore
import app.getknit.knit.data.MessageReceiptRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerPqRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.PinRepository
import app.getknit.knit.data.ReactionRepository
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.data.backup.BackupTables
import app.getknit.knit.data.backup.SettingsSnapshot
import app.getknit.knit.data.commons.CommonsMemberEntity
import app.getknit.knit.data.commons.CommonsRepository
import app.getknit.knit.data.crypto.AnsweredInit
import app.getknit.knit.data.crypto.DatabaseLossMark
import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.data.crypto.KeystoreSecret
import app.getknit.knit.data.crypto.PqSpoolWrapper
import app.getknit.knit.data.crypto.PublishedPqKeys
import app.getknit.knit.data.crypto.Unwrapped
import app.getknit.knit.data.draft.DraftRepository
import app.getknit.knit.data.forward.ForwardEntity
import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.group.toGroupInfo
import app.getknit.knit.data.meshcore.MeshcoreSetupStore
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.DeliveryPlane
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.message.StatusNotices
import app.getknit.knit.data.message.album
import app.getknit.knit.data.peer.MetPeerRepository
import app.getknit.knit.data.peer.PeerEntity
import app.getknit.knit.data.peer.PeerPqKeysEntity
import app.getknit.knit.data.presencekey.PresenceKeyRepository
import app.getknit.knit.data.ratchet.GroupRatchetRepository
import app.getknit.knit.data.ratchet.GroupRootRepository
import app.getknit.knit.data.ratchet.RatchetRepository
import app.getknit.knit.data.relay.RelayInviteApplier
import app.getknit.knit.data.settings.BadgeStore
import app.getknit.knit.data.settings.CallTombStore
import app.getknit.knit.data.settings.ContributionTotals
import app.getknit.knit.data.settings.HomeStore
import app.getknit.knit.data.settings.LoraPlaneStateStore
import app.getknit.knit.data.settings.MeshcoreClaimStore
import app.getknit.knit.data.settings.SettingsKeys
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.data.settings.TicketKeyStore
import app.getknit.knit.di.bindingAddress
import app.getknit.knit.di.loraAuthorIds
import app.getknit.knit.di.meshcoreBoardHolders
import app.getknit.knit.di.meshcoreForget
import app.getknit.knit.di.meshcoreHeard
import app.getknit.knit.di.meshcorePostEnds
import app.getknit.knit.di.pinnedAuthorCheck
import app.getknit.knit.di.postToMeshcorePublic
import app.getknit.knit.di.writeMeshcoreClaim
import app.getknit.knit.identity.Identity
import app.getknit.knit.identity.NodeId
import app.getknit.knit.mesh.AcceptanceSnapshot
import app.getknit.knit.mesh.BlobExchange
import app.getknit.knit.mesh.BlockedFrames
import app.getknit.knit.mesh.CARRIER_BLOB_BUDGET_BYTES
import app.getknit.knit.mesh.CarriedFrame
import app.getknit.knit.mesh.CarryLedger
import app.getknit.knit.mesh.CarryReader
import app.getknit.knit.mesh.CarrySnapshot
import app.getknit.knit.mesh.CompositeMeshTransport
import app.getknit.knit.mesh.ContributionLedger
import app.getknit.knit.mesh.CustodyPace
import app.getknit.knit.mesh.DmAckCoalescer
import app.getknit.knit.mesh.DmReSealCause
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.EditOutcome
import app.getknit.knit.mesh.ForwardStore
import app.getknit.knit.mesh.ForwardSync
import app.getknit.knit.mesh.HeldReceipts
import app.getknit.knit.mesh.InboundPipeline
import app.getknit.knit.mesh.IngressBudget
import app.getknit.knit.mesh.IntroState
import app.getknit.knit.mesh.MeshManager
import app.getknit.knit.mesh.MeshMetrics
import app.getknit.knit.mesh.MeshTransport
import app.getknit.knit.mesh.MeshcoreReactionOutcome
import app.getknit.knit.mesh.PartialBlobs
import app.getknit.knit.mesh.PublicChannelAnswer
import app.getknit.knit.mesh.PublicPostEnd
import app.getknit.knit.mesh.PublicPostOutcome
import app.getknit.knit.mesh.PublicPostReply
import app.getknit.knit.mesh.RatchetPeerState
import app.getknit.knit.mesh.ReadSync
import app.getknit.knit.mesh.SPOOL_COVER_MS
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.StoreDigest
import app.getknit.knit.mesh.bluetooth.BackoffConfig
import app.getknit.knit.mesh.crypto.AttachmentCrypto
import app.getknit.knit.mesh.crypto.ContactCard
import app.getknit.knit.mesh.crypto.LinkProver
import app.getknit.knit.mesh.crypto.LoraDirectSeal
import app.getknit.knit.mesh.crypto.MeshcoreBind
import app.getknit.knit.mesh.crypto.MeshcoreBindFixture
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.MessageContentV2
import app.getknit.knit.mesh.crypto.MessageCrypto
import app.getknit.knit.mesh.crypto.PublicKeyBundle
import app.getknit.knit.mesh.crypto.b64
import app.getknit.knit.mesh.crypto.b64d
import app.getknit.knit.mesh.crypto.pq.PostQuantumSwitch
import app.getknit.knit.mesh.crypto.pq.PqReadiness
import app.getknit.knit.mesh.crypto.pq.PqResetBudget
import app.getknit.knit.mesh.crypto.ratchet.GroupRatchetSessions
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
import app.getknit.knit.mesh.crypto.ratchet.SessionSetRecord
import app.getknit.knit.mesh.crypto.ratchet.SessionTransactor
import app.getknit.knit.mesh.crypto.ratchet.pinnedPrekeyOf
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.inet.DirectLinkTransport
import app.getknit.knit.mesh.inet.DirectLinks
import app.getknit.knit.mesh.inet.FakeLinkNet
import app.getknit.knit.mesh.inet.LinkArq
import app.getknit.knit.mesh.inet.LinkDemand
import app.getknit.knit.mesh.inet.LinkPeers
import app.getknit.knit.mesh.inet.LinkSession
import app.getknit.knit.mesh.inet.MeshLinkPending
import app.getknit.knit.mesh.inet.MeshLinkScope
import app.getknit.knit.mesh.link.FileIntake
import app.getknit.knit.mesh.link.FrameKey
import app.getknit.knit.mesh.link.LinkSocket
import app.getknit.knit.mesh.lora.BoardKind
import app.getknit.knit.mesh.lora.BoardState
import app.getknit.knit.mesh.lora.DirectDm
import app.getknit.knit.mesh.lora.DirectKind
import app.getknit.knit.mesh.lora.FakeMeshtasticAir
import app.getknit.knit.mesh.lora.FakeMeshtasticLink
import app.getknit.knit.mesh.lora.LoraConfig
import app.getknit.knit.mesh.lora.LoraDirectRouter
import app.getknit.knit.mesh.lora.LoraDirectSource
import app.getknit.knit.mesh.lora.LoraMeshTransport
import app.getknit.knit.mesh.lora.LoraPacePolicy
import app.getknit.knit.mesh.lora.ProvisionMode
import app.getknit.knit.mesh.lora.ProvisionResult
import app.getknit.knit.mesh.lora.meshcore.FakeMeshcoreAir
import app.getknit.knit.mesh.lora.meshcore.FakeMeshcoreBoard
import app.getknit.knit.mesh.lora.meshcore.FakeMeshcoreDialer
import app.getknit.knit.mesh.lora.meshcore.FakeNusChannel
import app.getknit.knit.mesh.lora.meshcore.MeshcoreDialer
import app.getknit.knit.mesh.lora.meshcore.MeshcoreForget
import app.getknit.knit.mesh.lora.meshcore.MeshcoreForgetResult
import app.getknit.knit.mesh.lora.meshcore.MeshcoreHandle
import app.getknit.knit.mesh.lora.meshcore.MeshcoreHooks
import app.getknit.knit.mesh.lora.meshcore.MeshcoreSession
import app.getknit.knit.mesh.lora.meshcore.NusChannel
import app.getknit.knit.mesh.lora.meshcore.NusDialResult
import app.getknit.knit.mesh.lora.meshcore.meshcorePlane
import app.getknit.knit.mesh.lora.node
import app.getknit.knit.mesh.protocol.Album
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.DeclaredLangs
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.LinkSignal
import app.getknit.knit.mesh.protocol.MemoryRatchetStore
import app.getknit.knit.mesh.protocol.PqWant
import app.getknit.knit.mesh.protocol.PrekeyInfo
import app.getknit.knit.mesh.protocol.ProfileContent
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.ScopeConfigPayload
import app.getknit.knit.mesh.protocol.StyleSpan
import app.getknit.knit.mesh.protocol.VideoInfo
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.sha256Hex
import app.getknit.knit.mesh.spool.FakeSpool
import app.getknit.knit.mesh.spool.PublicSpool
import app.getknit.knit.mesh.spool.PublicSpools
import app.getknit.knit.mesh.spool.RelayInvite
import app.getknit.knit.mesh.spool.ScopeConfig
import app.getknit.knit.mesh.spool.ScopeRegistry
import app.getknit.knit.mesh.spool.ScopeStatus
import app.getknit.knit.mesh.spool.ScopeSync
import app.getknit.knit.mesh.spool.hex
import app.getknit.knit.mesh.spool.spoolRoutePeers
import app.getknit.knit.moderation.ImageModerator
import app.getknit.knit.moderation.ImageScreeningService
import app.getknit.knit.moderation.ImageVerdict
import app.getknit.knit.moderation.ScopedTextModerator
import app.getknit.knit.moderation.TextVerdict
import app.getknit.knit.normalizeSingleLine
import app.getknit.knit.notifications.NotifMessage
import app.getknit.knit.notifications.Notifier
import app.getknit.knit.notifications.reactionNotificationKey
import app.getknit.knit.ui.contacts.contactStanding
import app.getknit.knit.ui.contacts.observeContactSignals
import app.getknit.knit.update.LocalBuild
import app.getknit.knit.update.PeerUpdates
import app.getknit.knit.update.UpdateTimings
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/**
 * **Mesh in a box**: N complete, real Knit stacks in one JVM — the real [MeshManager] (and so the real
 * `InboundPipeline`, `MeshRouter`, `ForwardSync`, `KeyExchange`, `AckSync`, ratchets), the Room-backed
 * repositories over Robolectric's in-memory SQLite, a real [IdentityKeyStore] over an in-memory secret, and a
 * DataStore-backed [SettingsStore] — linked through [LabTransport], an in-process [app.getknit.knit.mesh.MeshTransport]
 * with no radio behind it. The only doubles are the leaves with a hardware or UI side: the notifier, the tflite
 * text moderators and the image moderator.
 *
 * What it is for: the bug that lives *between* two nodes — A's real send order meeting B's real state — which
 * neither `MeshManagerTest` (real sender, recording transport, mocked repos) nor `InboundPipelineTest` (real
 * receiver, hand-built frames, mocked repos) can see, because each half is checked against a stand-in for the
 * other. The seed-before-roster race (cf94a06: the creator floods a group's sender-key seed before the frame
 * that carries its roster, and the receiver's DM ratchet consumed the seed for good) is the founding case.
 * Scenarios are written at user level (`createGroup`, `sendGroup`) and end in [assertConverged], the
 * universal oracle — every member holds the same decrypted messages — so a scenario catches what its author
 * did not think to assert.
 *
 * Time is real: `MeshManager.start` builds its session on `Dispatchers.Default`, so a scenario waits with
 * [await] rather than virtual time (the same reason `MeshManagerTest.await` exists). Nothing here is Koin;
 * the wiring mirrors `di/AppModule` + `di/MeshModule` by hand, so a constructor change shows up as a compile
 * error in this file rather than as a silently narrower rig.
 */
class MeshLab {
    /**
     * The newest sealed profile copy a holder sent a viewer, as [assertConverged]'s `sealedTo` names it: its [version] and the
     * MeshCore key it carried ([meshcoreKey], canonical, null keyless). Never logged.
     */
    class SealedCopy(
        val version: Long,
        val meshcoreKey: String?,
    ) {
        override fun toString(): String = "SealedCopy(v=$version, keyed=${meshcoreKey != null})"
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dir: File = Files.createTempDirectory("meshlab").toFile()

    // Copy-on-write: a node's answers-ended read ([LabTransport.answersLive]) iterates it from the threads that await.
    private val nodes = CopyOnWriteArrayList<LabNode>()

    /** The calendar every node reads; `clock.advance(ms)` moves it for all of them at once (see [LabClock]). */
    val clock = LabClock()

    /**
     * A relay whose store ages out what was pushed [lifeMs] ago on this lab's clock, as a real one does (spec §12's scope TTL,
     * 48 h by default; iOS's fake relay expires on its own clock): for a scenario with a restore or a long absence, where a
     * relay that keeps everything would hand a returning peer what no store still holds.
     */
    fun agingSpool(lifeMs: Long = ScopeRegistry.DEFAULT_TTL_MS): FakeSpool = FakeSpool(lifeMs = lifeMs, lifeClock = clock::now)

    /**
     * The seeded scheduling noise this scenario runs under ([LabChaos]), or null — the default — for a plain
     * run. Printed at once so a scenario that dies before any report still names its seed in its output.
     */
    internal val chaos: LabChaos? = LabChaos.current?.also { println("meshlab $it") }

    /**
     * Every node a board on one shared air, when the run asks for it (`KNIT_LAB_BOARDS=1`): the sweep that runs the
     * session, custody and restore scenarios with compact LoRa DMs in play (ADR 2026-10.x9fa) without a copy of each.
     * A scenario that hands a node its own air keeps it. Null — the default — leaves every other node board-less.
     */
    private val boardsAir: FakeMeshtasticAir? =
        if (System.getenv(BOARDS_ENV) == "1") quickAir().also { println("meshlab every node a board ($BOARDS_ENV)") } else null

    // Every MeshCore air's scope and serial context (ADR 2026-11.gsqu's Stage 5c-2b amendment): the lab's, never a node's,
    // so one node's restart cannot cancel another board's pending repeats and notifies; through the chaos dispatcher, so the
    // air's timers and deliveries take the run's noise; one at a time, so the boards' state is never torn (5c-2a).
    private val meshcoreDispatcher: CoroutineDispatcher = chaos?.dispatcher(Dispatchers.Default) ?: Dispatchers.Default
    internal val meshcoreScope = CoroutineScope(SupervisorJob() + meshcoreDispatcher)
    internal val meshcoreSerial: CoroutineDispatcher = meshcoreDispatcher.limitedParallelism(1)
    internal val meshcoreAirs = CopyOnWriteArrayList<FakeMeshcoreAir>()

    /**
     * Creates and starts a node — its own identity, database and settings file — and returns once its router
     * is listening, so a link made next cannot lose the profile push (see [LabTransport.collecting]).
     */
    internal suspend fun node(
        name: String,
        limits: LabLimits = LabLimits(),
        // A board on a shared air: the node gets the real LoRa plane beside its radio (ADR 2026-09.y5f3).
        air: FakeMeshtasticAir? = null,
        // A relay the node dials: the node gets the real Internet plane (`ScopeSync` over an in-process spool).
        spool: FakeSpool? = null,
        // Whether the rig opts the node into that relay at boot, as the relay editor would. False leaves the
        // plane off with the relay unknown — the state a relay invite (docs/RELAY_INVITE.md) starts from.
        spoolOptIn: Boolean = true,
        // A commons store (§7.4) behind the manager, so the node can join and post to a spool's room. Off by
        // default: every other scenario runs the manager exactly as it did before the commons existed.
        commons: Boolean = false,
        // The BLE side channel's air (ADR 2026-09.sjaa): the node's radio grows the fast plane the shipped
        // Bluetooth plane has — the link copy plus a page every member in range hears. Null keeps the radio bare.
        pages: LabPages? = null,
        // A second phone on ANOTHER node's identity — one backup restored twice (ADR 2026-09.ypcc). Same key,
        // same node id, its own database and settings; the two can never link (`LabTransport.connect` refuses
        // its own node id, as the radios do), they only meet each other's frames through a third node.
        sameIdentityAs: LabNode? = null,
        // A free issuer for the node's relay (docs/VOICE_CALLS.md §2.6): the node holds ticket keys, the person has
        // allowed free tickets, and the refresher makes a free account when an upload waits. Null wires no tickets.
        freeIssuer: LabFreeIssuer? = null,
        // The house relays and this node's [home] among them (ADR 2026-10.8kfx): the node holds the seeded public-1,
        // the real home store and the issuer, in place of [spool]. Null keeps every scope at every relay, as before.
        publicRelays: LabPublicRelays? = null,
        home: String? = null,
        // False keeps a boards-everywhere run ([boardsAir]) off this node: a scenario whose subject is a radio path the
        // compact LoRa copy would short-cut (an epoch filter on a link, a node that must read only through the ratchet).
        board: Boolean = true,
        // A contact's direct Internet link plane beside the radio (ADR 2026-10.a5yj): the real `DirectLinkTransport`, whose
        // links [directLink] makes over in-memory streams — no punch, no relay. False builds the node as before.
        directLinks: Boolean = false,
        // A MeshCore board on this air ([meshcoreAir], ADR 2026-11.gsqu's Stage 5c-2b amendment): the node gets the real
        // MeshCore plane — its session, hooks and transport as `di/MeshModule` builds them — and never the boards sweep's
        // Meshtastic one. Null builds none.
        meshcore: FakeMeshcoreAir? = null,
        // With [meshcore]: the plane's fragment-id source (production's is SecureRandom); every id it draws is logged.
        fragIds: (() -> Int)? = null,
        // A place on the lab's Internet ([LabInternet]) behind a NAT of this kind: the node also runs the real
        // `DirectLinks` — offers and answers sent as sigs through [spool], the punch over the fake NATs, the lane, the stream
        // handed to its link plane — and a `LinkDemand` a scenario drives by [LabNode.demand]. Null builds none.
        internet: FakeLinkNet.Nat? = null,
        // With [internet]: the home network the node joins ([lan]), shared with the nodes already on it. Null puts it
        // behind a NAT of its own.
        lan: LabInternet.Lan? = null,
        // A group mesh call's frames cast through [spool] into the group's scope (ADR 2026-12.f92p), as
        // `GROUP_CASTS_WIRED` builds the manager: every group-form HERE carries its cast flag, and the group sends cast for
        // the members no radio reaches. False builds the node as before.
        groupCasts: Boolean = false,
    ): LabNode {
        val started = System.nanoTime()
        require(air == null || meshcore == null) { "$name: one board kind a node" }
        // A MeshCore node never takes the sweep's Meshtastic air: two LoRa planes would race each other's counters.
        val boardAir = air ?: boardsAir?.takeIf { board && meshcore == null }
        // A boards-everywhere run holds a DM's tick a second, not the field's 45 s: the scenarios' own waits are the lab's.
        // Only on a node it gives a board (`boardAir` is the shared air here): one built `board = false` is a plain node.
        val held =
            if (air == null &&
                boardAir != null
            ) {
                limits.copy(dmAckHoldMs = minOf(limits.dmAckHoldMs, BOARDS_ACK_HOLD_MS))
            } else {
                limits
            }
        val node =
            LabNode(
                name,
                context,
                File(dir, name).apply { mkdirs() },
                held,
                boardAir,
                spool,
                spoolOptIn,
                commons,
                clock,
                pages,
                seedIdentity = sameIdentityAs?.identityBytes(),
                chaos = chaos,
                freeIssuer = freeIssuer,
                publicRelays = publicRelays,
                home = home,
                directLinks = directLinks,
                internet = internet?.let { labInternet().phone(it, lan) },
                meshcoreAir = meshcore,
                meshcoreFragIds = fragIds,
                groupCasts = groupCasts,
            )
        nodes += node
        node.answerPeers = { nodes.mapNotNull { other -> other.nodeId.takeIf { it != node.nodeId } } }
        node.boot()
        // The keygen, the Room build and the start, for the sweep's per-run timing ([LabChaos.noteBoot]).
        chaos?.noteBoot(System.nanoTime() - started, fresh = true)
        return node
    }

    /**
     * Links two started nodes both ways, as a data path coming up would; each side then pushes its profile. [arm]
     * runs once the pipes exist and before either end lists the link — in `neighbors.value` or to a collector — the
     * moment to hold or stream what the link-up itself will send (a re-ask on a newcomer is answered before a
     * scenario could arm after the link).
     */
    fun link(
        a: LabNode,
        b: LabNode,
        // The link's airtime ([LinkAir]): null delivers as it sends, as every lab link did before.
        air: LinkAir? = null,
        arm: () -> Unit = {},
    ) {
        listOf(a, b).forEach { check(!it.meshPaused) { "${it.name}'s mesh is paused: its radios are down until resumeMesh()" } }
        a.transport.connect(b.transport, arm = arm, air = air)
    }

    /**
     * Takes a link down (out of range). Frames parked on it are lost, as a torn-down link loses them. Returns
     * only once both sides' neighbor collectors have been handed the departure ([LabTransport.awaitNeighborsObserved]):
     * `neighbors` is a conflating `StateFlow`, and a link that comes back inside a collector's wake-up is a
     * link that never went down to it — no newcomer, so no profile push, no digest exchange, no re-send of an
     * owed group seed. No radio flaps that fast; the lab can, and on one slow core a collector's wake-up is
     * long. A node with a board also waits for its LoRa child to hold the new link set
     * ([LabNode.awaitBoardSawLinks]) and for the composite's own merged `neighbors`: each is handed over from a
     * coroutine of its own, and a send that outruns it meets a stale election or a peer still counted as
     * linked. Both ends then finish every frame they were handed before the cut ([LabTransport.awaitInboundDrained]),
     * as [LabNode.restart]'s peers do: a receipt sealed after the cut goes to no one, and reaches the peer only
     * through the re-link's digest exchange, which must not run before the receipt and its custody row exist (#137).
     * Last, each manager must have acted on the departure ([LabNode.awaitLinksActedOn]) — on a board node it
     * collects the composite's `StateFlow`, a second conflation the radio's hand-off record cannot see.
     * The [SETTLE_MS] pause stays for the composite's other `StateFlow`s (`reachable`, the status), and as margin for
     * what a handled frame launches (a relay in its jitter, a debounced tick). Behind a composite's `merge` the drain is
     * counted at the router ([LabTransport.handledDownstream]), so it is not early there.
     */
    suspend fun unlink(
        a: LabNode,
        b: LabNode,
    ) {
        // An air link's queue would be cut or drained by the order of two threads, which no scenario pinned: say which.
        check(!a.transport.airLinkTo(b.transport)) {
            "${a.name}–${b.name} is an air link: cut it with transport.disconnect, or wait with awaitAirDrained first ([LinkAir])"
        }
        a.transport.disconnect(b.transport)
        a.transport.awaitNeighborsObserved()
        b.transport.awaitNeighborsObserved()
        withContext(Dispatchers.Default) {
            a.transport.awaitInboundDrained()
            b.transport.awaitInboundDrained()
        }
        a.awaitBoardSawLinks()
        b.awaitBoardSawLinks()
        a.awaitLinksActedOn()
        b.awaitLinksActedOn()
        settle()
    }

    /** See [unlink]. */
    internal suspend fun settle() = withContext(Dispatchers.Default) { delay(SETTLE_MS) }

    /**
     * Brings a whole topology up at once: every link exists before any node's `neighbors` moves. With links
     * made one at a time, a relay fired in the gap between two of them (the router's 0–150 ms jitter) can
     * miss a node that is not linked yet, and the frame then waits for the 60 s custody re-offer — real-world
     * latency, but a stall in a scenario that only wants the topology to exist.
     */
    fun linkAll(
        vararg links: Pair<LabNode, LabNode>,
        // Every link's airtime ([LinkAir]): null delivers as it sends.
        air: LinkAir? = null,
    ) {
        links.forEach { (a, b) -> a.transport.connect(b.transport, publish = false, air = air) }
        links.flatMap { it.toList() }.distinct().forEach { it.transport.publishNeighbors() }
    }

    // The streams of every direct link made: ended at [close], which returns the IO threads `FramedLink`'s readers park in
    // their blocking reads — cancelling a node's scope cannot reach a thread inside runBlocking.
    private val linkStreams = java.util.Collections.synchronizedList(ArrayList<LinkArq>())
    private val linkScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // The lab's Internet for nodes built with `internet`, made by the first of them; [close] ends its streams.
    private var internetNet: LabInternet? = null

    @Synchronized
    private fun labInternet(): LabInternet = internetNet ?: LabInternet().also { internetNet = it }

    /** A home network on the lab's Internet that nodes built with `internet` join by `lan` ([LabInternet.Lan]). */
    internal fun lan(offline: Boolean = false): LabInternet.Lan = labInternet().lan(offline)

    /** The lab's Internet, for a scenario that isolates the home networks' clients ([LabInternet.lanDown]). */
    internal val internet: LabInternet get() = labInternet()

    // The latest direct link [directLink] made per pair of node ids (the lower id first), for [cutDirectLink].
    private val directLinks = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, LabDirectLink>()

    private fun pairKey(
        a: LabNode,
        b: LabNode,
    ): Pair<String, String> = if (a.nodeId < b.nodeId) a.nodeId to b.nodeId else b.nodeId to a.nodeId

    /**
     * Joins two nodes built with `directLinks` by a contact's direct link (ADR 2026-10.a5yj): two in-memory streams, each
     * datagram delivered on its own coroutine as a path would, handed to each node's link plane as `DirectLinks` hands an
     * up link's stream over ([a] offers, so it writes the first HELLO). Returns once both managers have acted on the link,
     * with the link's handle ([LabDirectLink.hold]). A pair linked again — after [cutDirectLink], or after one end's
     * restart ended the link — gets a fresh link, as a re-punch would.
     */
    suspend fun directLink(
        a: LabNode,
        b: LabNode,
    ): LabDirectLink {
        lateinit var toB: LinkArq
        lateinit var toA: LinkArq
        val clock = { System.nanoTime() / 1_000_000L }
        val joined = LabDirectLink(a, b)
        val aStream =
            LinkArq(
                { bytes -> joined.carry(a.nodeId) { linkScope.launch { toB.take(bytes) } } },
                linkScope,
                clock,
                onClose = { toB.end() },
            )
        val bStream =
            LinkArq(
                { bytes -> joined.carry(b.nodeId) { linkScope.launch { toA.take(bytes) } } },
                linkScope,
                clock,
                onClose = { toA.end() },
            )
        toB = bStream
        toA = aStream
        joined.aStream = aStream
        joined.bStream = bStream
        linkStreams += aStream
        linkStreams += bStream
        directLinks[pairKey(a, b)] = joined
        a.linkUps.incrementAndGet()
        b.linkUps.incrementAndGet()
        checkNotNull(a.link) { "${a.name} has no direct-link plane" }.adopt(b.nodeId, aStream, offerer = true)
        checkNotNull(b.link) { "${b.name} has no direct-link plane" }.adopt(a.nodeId, bStream, offerer = false)
        // The link planes themselves, never the merged set, which a radio entry left over could already satisfy.
        await(1) { if (a.linkPlaneHolds(b) && b.linkPlaneHolds(a)) 1 else 0 }
        a.awaitLinksActedOn()
        b.awaitLinksActedOn()
        return joined
    }

    /**
     * Cuts the direct link between [a] and [b] (the path went away): what it parked is lost, both streams end, and this
     * returns once neither plane holds the link and both managers have acted on its going ([LabNode.awaitLinksActedOn]),
     * the departure [unlink] waits for on a radio. A link one end's stop already ended is cut all the same.
     */
    suspend fun cutDirectLink(
        a: LabNode,
        b: LabNode,
    ) {
        checkNotNull(directLinks.remove(pairKey(a, b))) { "${a.name} and ${b.name} hold no direct link" }.cut()
        await(1) { if (!a.linkPlaneHolds(b) && !b.linkPlaneHolds(a)) 1 else 0 }
        a.awaitLinksActedOn()
        b.awaitLinksActedOn()
    }

    /** Stops every node and drops its state. */
    fun close() {
        synchronized(linkStreams) { linkStreams.forEach { it.end() } }
        linkScope.cancel()
        internetNet?.close()
        // Every node goes down even when one fails its shutdown: a node left running leaks its collectors into the
        // next test class in this JVM. The first failure is rethrown, the rest ride along as suppressed. A gate a failed
        // scenario left holding is released first: the delivery parked at it cannot be cancelled (ADR 2026-10.f82h),
        // and the scope join would wait out its bound on it and bury the scenario's own failure under that one.
        nodes.forEach {
            it.custodyGate.release()
            it.custodyGate.reveal()
            it.custodyGate.stopRefusing()
            it.linkFileGate.release()
            it.linkHelloGate.release()
            it.releaseRelayPushes()
        }
        // What the boards-everywhere sweep exercised, so a green run says whether a DM ever went compact in it.
        if (boardsAir != null) {
            println(
                "meshlab boards: " +
                    nodes.joinToString { n ->
                        "${n.name} direct=${n.metrics.lora().loraDirectSent}/${n.metrics.lora().loraDirectDelivered}"
                    },
            )
        }
        val failures = nodes.mapNotNull { runCatching { it.shutdown() }.exceptionOrNull() }
        // The boards' air after every node: a node's shutdown closes its NUS channel on it.
        meshcoreScope.cancel()
        dir.deleteRecursively()
        failures.firstOrNull()?.let { first -> throw first.apply { failures.drop(1).forEach(::addSuppressed) } }
    }

    /**
     * Takes a node out of the mesh for good — the phone signed out, was wiped or lost. Its links drop as a
     * shutdown's do; [close] no longer sees it. A lab identity cannot change in place ([LabNode.nodeId] is
     * fixed at construction), so this is what "Sign out here" (ADR 2026-09.ypcc) is to a scenario.
     */
    fun retire(node: LabNode) {
        node.shutdown()
        nodes -= node
    }

    /**
     * Polls [have] until it reaches [count] or [timeoutMs] elapses, on a real dispatcher (the session scopes
     * run on `Dispatchers.Default`, so virtual time can't see them). Returns whether it got there; the caller
     * asserts, with a message that says what the node actually holds. For a wait whose failure needs no
     * bespoke wording — the DM that must land before its reply, the post a node must hear before the next
     * step — use [await], which fails the scenario itself.
     */
    suspend fun tryAwait(
        count: Int,
        timeoutMs: Long = AWAIT_MS,
        have: suspend () -> Int,
    ): Boolean =
        withContext(Dispatchers.Default) {
            withTimeoutOrNull(timeoutMs) {
                while (have() < count) delay(POLL_MS)
                true
            } == true
        }

    /**
     * [tryAwait] that fails the scenario where the wait ran out, with every node's counters and sends. A
     * bare wait whose result was dropped used to let the scenario carry on — a reply sent before the first
     * DM had landed became the both-initiate race the fixture was written to avoid, and the failure that
     * surfaced was the oracle's, a step or two later and with the wrong name on it.
     */
    suspend fun await(
        count: Int,
        timeoutMs: Long = AWAIT_MS,
        have: suspend () -> Int,
    ) {
        if (!tryAwait(count, timeoutMs, have)) {
            throw AssertionError("never reached $count within $timeoutMs ms (have ${have()})\n${report(nodes)}")
        }
    }

    /**
     * What a failed wait reads next: every node's router and pipeline counters, every frame each transport
     * handed a peer, and the warnings the stacks logged — the inbound path never throws out of `onDeliver`
     * (`InboundPipeline`'s no-throw contract), it logs `Log.w` and drops, so a frame that vanished into a
     * swallowed exception is visible nowhere else. Robolectric records every `Log` call per test.
     */
    fun report(nodes: List<LabNode>): String =
        chaos?.let { "$it\n" }.orEmpty() +
            nodes.joinToString("\n") { it.metricsLine() } + "\n" +
            nodes.joinToString("\n") { n -> "  ${n.name} sent: ${n.transport.sent}" } + "\n" +
            meshcoreReport(meshcoreAirs, nodes) +
            "  warnings:\n" +
            ShadowLog
                .getLogs()
                .filter { it.type >= Log.WARN }
                .takeLast(WARNINGS_KEPT)
                .joinToString("\n") { "    ${it.tag}: ${it.msg}${it.throwable?.let { t -> " ($t)" }.orEmpty()}" }

    /**
     * The universal oracle, in four parts, each awaited (the thing under test is exactly whether it happens)
     * and then asserted with a per-node listing so a failure reads as a diff:
     *
     * 1. **Messages.** Every node in [nodes] holds the same set of ordinary (decrypted) messages in the thread
     *    [conversation] names on it (a group id is the same everywhere; a DM thread is named after the *other*
     *    party, so it differs per node) — at least [atLeast] of them, none stranded as `pendingKey`.
     * 2. **Ticks.** Every message a node authored has been acked by every other node in [nodes] — the sealed
     *    receipt (ADR 018) is a second cross-node protocol under every message, and "the sender never saw a
     *    tick" was cf94a06's user-visible half.
     * 3. **Reactions, attachments, the group row.** Under every converged message the same (reactor, emoji)
     *    set; behind every message with an attachment the same bytes, held and unflagged, on every node;
     *    for a group thread the same roster, departed set, name and photo everywhere.
     * 4. **Custody.** The store-and-forward stores of [nodes] and [carriers] hold the same live id set
     *    (`liveFingerprint` parity, the same oracle the device soaks use). Two stores that quietly disagree
     *    while delivery looks fine are the "NAN churns forever" class (the self-frame wipe divergence).
     * 5. **Profiles.** Every node presents every other exactly as that node presents itself (name, status,
     *    flag, avatar, profile version) — the cleartext `profile` and the sealed `CTL_PROFILE` writers land
     *    on one row and must agree.
     * 6. **Sessions.** Every pair that holds a DM session on both sides holds *one* session: both confirmed,
     *    the same root, the same era, opposite roles — two devices confirmed on different roots is the
     *    "neither can read the other" class (ADR 023/024/027).
     * 7. No node is sitting on a parked group seed or a parked frame that never replayed, no node pinned its
     *    own key, and no custody holds a frame its sender addressed to themselves (the self-pin loop).
     *
     * [carriers] are nodes that relayed and custodied but are not party to the thread — they take part in the
     * custody and per-store checks only. [custodyAcross] narrows the custody leg alone, for a partition the
     * design does not close: a relay carries only your own scopes, so a node on the far island never holds
     * the DM-form frames two near-island nodes mint to each other (a seed or root re-send on the 60 s
     * re-offer) until they meet by radio again.
     *
     * [custody] false leaves the custody parity of part 4 out, for a scenario whose stores the row cap binds: the cap's
     * choice of row reads the carry ledger, which is each node's own (ADR 2026-11.bmks), so two full stores may keep
     * different rows for good and their digests never match. In its place every store is at or under its cap
     * ([LabNode.custodyCap]); every other part, the per-store checks of part 7 included, still runs. Only where the cap
     * binds: below it, stores that hold the same frames keep the same ones (ADR 006), and parity is the oracle.
     *
     * [sessions] false leaves the one-session agreement out (and nothing else), for a pair whose end state is the session-set
     * contract §13's clock-step split (revisions 5 and 147): each side seals under a session the other holds and opens
     * the other's frames, so their active sessions differ for as long as the split lasts. The caller checks the split.
     *
     * [lapsedSeeds] is how many of a node's parked group seeds a clock jump of the scenario's aged out ([LabNode.parkedSeeds]
     * read after the jump's sweep): the park lasts an hour, so those never replay. Exact, so a seed stranded since still fails.
     *
     * [sealedTo] is the profile leg's parity mode for a sender that spares sessions a sealed profile (ADR 2026-11.gsqu,
     * Stage 5b-1): given (holder, viewer), the newest copy the holder sealed the viewer ([SealedCopy]), or null to ask for the
     * holder's newest. A viewer that holds the holder's presentation at that version, every visible field equal, **and** the
     * MeshCore key that copy carried (`PeerEntity.meshcoreKey`, which the presentation does not show: a wrong spare that
     * differs only in the key would otherwise pass; the 5b-1 mesh-lab review), has converged: an audience-only mint marks an
     * unchanged session sent without sealing it the newer number. Null, the default, keeps the oracle exact.
     */
    suspend fun assertConverged(
        nodes: List<LabNode>,
        atLeast: Int,
        carriers: List<LabNode> = emptyList(),
        timeoutMs: Long = AWAIT_MS,
        custodyAcross: List<LabNode> = nodes + carriers,
        sealedTo: (suspend (holder: LabNode, viewer: LabNode) -> SealedCopy?)? = null,
        custody: Boolean = true,
        // False skips only the one-session agreement ([assertSessionsAgree]): for a pair whose end state is the session-set
        // contract §13's clock-step split (revisions 5 and 147), each side sealing under a session the other holds.
        sessions: Boolean = true,
        lapsedSeeds: (LabNode) -> Long = { 0L },
        conversation: (LabNode) -> String,
    ) {
        val names = nodes.map { it.name }
        val landed =
            tryAwait(1, timeoutMs) {
                val sets = nodes.map { it.decrypted(conversation(it)) }
                if (sets.all { it.size >= atLeast } && sets.distinct().size == 1) 1 else 0
            }
        assertTrue(
            "messages did not converge across $names within ${timeoutMs}ms:\n${listing(nodes, conversation)}\n${report(nodes)}",
            landed,
        )
        nodes.forEach { n ->
            val pending =
                n.messages
                    .observeNewestMessages(conversation(n), WINDOW)
                    .first()
                    .filter { it.pendingKey }
            assertTrue("${n.name} has messages stranded on pendingKey: ${pending.map { it.id }}", pending.isEmpty())
        }

        // The converged id set, read once: every node holds the same ids, so the first node's listing names them.
        val ids =
            nodes
                .first()
                .decrypted(conversation(nodes.first()))
                .map { it.first }
                .sorted()
        assertReactionsAgree(nodes, ids, timeoutMs)
        assertAttachmentsAgree(nodes, ids, timeoutMs, conversation)
        assertGroupAgrees(nodes, conversation(nodes.first()), timeoutMs)

        val ticked = tryAwait(1, timeoutMs) { if (nodes.all { n -> n.missingAcks(conversation(n), nodes).isEmpty() }) 1 else 0 }
        val owed = nodes.map { n -> "  ${n.name}: ${n.missingAcks(conversation(n), nodes)}" }.joinToString("\n")
        assertTrue(
            "delivery ticks did not converge across $names within ${timeoutMs}ms (message → who never acked):\n$owed\n${report(nodes)}",
            ticked,
        )

        val stores = nodes + carriers
        assertCustodyAgrees(stores, if (custody) custodyAcross else null, timeoutMs)

        assertProfilesAgree(nodes, timeoutMs, sealedTo)
        if (sessions) assertSessionsAgree(nodes, timeoutMs)

        stores.forEach { n ->
            val snap = n.metrics.snapshot()
            val seedsOwed = snap.groups.groupSeedsHeld - lapsedSeeds(n)
            assertEquals("${n.name} parked a group seed that never replayed", seedsOwed, snap.groups.groupSeedsReplayed)
            assertEquals("${n.name} parked a frame for a missing key that never replayed", snap.keys.framesHeld, snap.keys.framesReplayed)
            // A node never pins its own key: its own profile loops back through every peer's custody, and a
            // self row turns every seal-to-a-pinned-peer path on ourselves (the hourly self-addressed frames
            // found in the lab fleet's custody, 2026-09-13). The custody rows are the same bug seen from a carrier.
            assertTrue("${n.name} pinned a peer row for itself", n.peers.find(n.nodeId) == null)
            assertTrue("${n.name} holds a ratchet session with itself", n.db.ratchetDao().session(n.nodeId) == null)
            assertTrue(
                "${n.name} custodies frames a sender addressed to themselves: ${n.selfAddressedCustody()}",
                n.selfAddressedCustody().isEmpty(),
            )
        }
    }

    private suspend fun assertReactionsAgree(
        nodes: List<LabNode>,
        ids: List<String>,
        timeoutMs: Long,
    ) {
        val reacted = tryAwait(1, timeoutMs) { if (ids.all { id -> nodes.map { it.reactions(id) }.distinct().size == 1 }) 1 else 0 }
        assertTrue(
            "reactions did not converge across ${nodes.map { it.name }} within ${timeoutMs}ms (message → per-node sets):\n" +
                ids.map { id -> "  $id: ${nodes.map { "${it.name}=${it.reactions(id)}" }}" }.joinToString("\n"),
            reacted,
        )
    }

    private suspend fun assertAttachmentsAgree(
        nodes: List<LabNode>,
        ids: List<String>,
        timeoutMs: Long,
        conversation: (LabNode) -> String,
    ) {
        val held = tryAwait(1, timeoutMs) { if (nodes.all { n -> ids.all { n.attachmentHeld(conversation(n), it) } }) 1 else 0 }
        if (!held) {
            // Who asked whom for the missing bytes and who served them: the two halves a lost pull can fail in.
            val missing = nodes.associateWith { n -> ids.filterNot { n.attachmentHeld(conversation(n), it) } }
            val hashes = missing.flatMap { (n, gone) -> gone.mapNotNull { n.attachmentHash(conversation(n), it) } }.toSet()
            throw AssertionError(
                "attachment bytes did not land on every node within ${timeoutMs}ms:\n" +
                    missing.entries.joinToString("\n") { (n, gone) -> "  ${n.name}: missing $gone" } + "\n" +
                    nodes.joinToString("\n") { n ->
                        "  ${n.name} asked ${n.transport.blobAsks.filter { it.hash in hashes }}, " +
                            "served ${n.transport.files.filter { f -> hashes.any { f.contains(it) } }}"
                    } + "\n" + report(nodes),
            )
        }
        // A lab that allows every picture never flags one; a node told to mind them all flags by design (#109).
        nodes.filterNot { it.picturesExplicit }.forEach { n ->
            ids.forEach { id -> assertTrue("${n.name} flagged the attachment on $id", !n.attachmentFlagged(conversation(n), id)) }
        }
        ids.forEach { id ->
            val plains = nodes.map { it.attachmentPlain(conversation(it), id)?.contentHashCode() }
            assertEquals("the attachment on $id reads differently across ${nodes.map { it.name }}: $plains", 1, plains.distinct().size)
        }
    }

    /** For a group thread only: every node's roster, departed set, name and photo agree (see [LabNode.groupShape]). */
    private suspend fun assertGroupAgrees(
        nodes: List<LabNode>,
        thread: String,
        timeoutMs: Long,
    ) {
        if (!thread.startsWith(Conversations.GROUP_ID_PREFIX)) return
        val agreed = tryAwait(1, timeoutMs) { if (nodes.map { it.groupShape(thread) }.distinct().size == 1) 1 else 0 }
        assertTrue(
            "the group's roster, name or photo did not converge across ${nodes.map { it.name }} within ${timeoutMs}ms:\n" +
                nodes.map { "  ${it.name}: ${it.groupShape(thread)}" }.joinToString("\n"),
            agreed,
        )
    }

    private suspend fun assertProfilesAgree(
        nodes: List<LabNode>,
        timeoutMs: Long,
        sealedTo: (suspend (holder: LabNode, viewer: LabNode) -> SealedCopy?)?,
    ) {
        val pairs = nodes.flatMap { a -> nodes.filter { it !== a }.map { b -> a to b } }
        val presented = tryAwait(1, timeoutMs) { if (pairs.all { (a, b) -> presentsAsItIs(a, b, sealedTo?.invoke(b, a)) }) 1 else 0 }
        assertTrue(
            "profiles did not converge across ${nodes.map { it.name }} within ${timeoutMs}ms:\n" +
                pairs
                    .map { (a, b) -> "  ${a.name} holds ${b.name} as ${a.presentationOf(b)}; ${b.name} is ${b.ownPresentation()}" }
                    .joinToString("\n") + "\n${report(nodes)}",
            presented,
        )
    }

    private suspend fun assertSessionsAgree(
        nodes: List<LabNode>,
        timeoutMs: Long,
    ) {
        val unordered = nodes.indices.flatMap { i -> (i + 1 until nodes.size).map { j -> nodes[i] to nodes[j] } }
        val oneSession = tryAwait(1, timeoutMs) { if (unordered.all { (a, b) -> pairAgrees(a, b) }) 1 else 0 }
        assertTrue(
            "DM sessions disagree across ${nodes.map { it.name }} within ${timeoutMs}ms:\n" +
                unordered
                    .map { (a, b) -> "  ${a.name}↔${b.name}: ${a.session(b).describe()} / ${b.session(a).describe()}" }
                    .joinToString("\n"),
            oneSession,
        )
    }

    private fun RatchetPeerState?.describe(): String =
        when {
            this == null -> "no row"
            !hasSession -> "no session"
            else -> "root=$rootHash era=$establishedAt confirmed=$confirmed initiator=$weAreInitiator epoch=$sendEpoch"
        }

    private suspend fun listing(
        nodes: List<LabNode>,
        conversation: (LabNode) -> String,
    ): String = nodes.map { n -> "  ${n.name}: ${n.decrypted(conversation(n)).map { it.second }}" }.joinToString("\n")

    /**
     * Waits until [node]'s relay lists the DM scope it shares with [peer] as converged — derived the moment
     * the session confirms (`RatchetSessions.rootChanges`, ADR 2026-09.dcah), healed on the SUB's digest.
     */
    suspend fun awaitDmScope(
        node: LabNode,
        peer: LabNode,
        // A scope the wait must not be satisfied by — the one the pair was on before a reset moved it (ADR
        // 2026-10.j67x): the table re-derives on its own coroutine, so the old scope is still listed, converged,
        // for a moment after the root moved.
        notScope: String? = null,
    ) = awaitScope(node, peer.nodeId, peer, notScope = notScope)

    /** Waits until [node]'s relay lists the scope of [groupId] as converged; [others] are listed on failure. */
    suspend fun awaitGroupScope(
        node: LabNode,
        groupId: String,
        vararg others: LabNode,
    ) = awaitScope(node, groupId, *others)

    private suspend fun awaitScope(
        node: LabNode,
        label: String,
        vararg peers: LabNode,
        notScope: String? = null,
    ) {
        // The live scope only: a retiring one is drained and never converges on what the pair says now.
        val ok =
            tryAwait(1, timeoutMs = SPOOL_AWAIT_MS) {
                val live =
                    node.manager
                        .spoolStatus()
                        .flatMap { it.scopes }
                        .firstOrNull { it.label == label && !it.pair && !it.retiring }
                if (live != null && live.scopeHex != notScope && live.converged) 1 else 0
            }
        if (ok) return
        val peer = peers.firstOrNull() ?: node
        // A scope that will not converge is nearly always one frame id held as two byte-variants (the
        // profile case ADR 2026-09.y5f3 fixed); the per-row listing shows which, the id sets whether it is
        // that or a frame one side simply never got.
        val mine = node.custodyFrames()
        val theirs = peer.custodyFrames()
        throw AssertionError(
            "${node.name}'s relay never converged the scope $label: ${node.manager.spoolStatus().map { spool ->
                "${spool.url} connected=${spool.connected} err=${spool.lastError} scopes=${spool.scopes.map {
                    "${it.label.take(
                        8,
                    )} local=${it.localCount} spool=${it.spoolCount} converged=${it.converged} invalid=${it.invalidCount} accounted=${it.accountedCount}"
                }}"
            }}\n  ${node.name}-only rows: ${mine - theirs.toSet()}\n  ${peer.name}-only rows: ${theirs - mine.toSet()}",
        )
    }

    /**
     * Two nodes that know each other, hold DM sessions both ways (the DM scope derives from the confirmed
     * ratchet root) and have each heard the other **through the relay**: a link, a DM each way, the link
     * gone, both scopes converged, then — with [air] made lossy so the relay is the only path — one more DM
     * each way until presence is stamped (it is stamped only on a frame the spool *pulls*, and everything
     * from the link phase is already in both custodies). Returns with every receipt landed, so a scenario
     * reads its baselines from a settled pair. Without an [air] the presence half is skipped: no board, no
     * cover to prove. With one, a DM that fans out before its peer's presence reaches the sender's board goes
     * as that board's probe into the dark air (ADR 2026-10.a4pm) and spends the window, so a scenario that
     * later needs a DM on the air has the peer's board heard first rather than count on the probe.
     */
    internal suspend fun meetOnTheRelay(
        alice: LabNode,
        bob: LabNode,
        air: FakeMeshtasticAir? = null,
    ) {
        link(alice, bob)
        awaitAcquainted(alice, bob)
        // A reply, not a both-initiate race: bob answers the session alice opened, so both sides confirm it
        // at once and each derives the scope on its own confirmation.
        assertTrue(alice.sendDm(bob, "hello"))
        await(1) { bob.decrypted(bob.dmWith(alice)).size }
        assertTrue(bob.sendDm(alice, "hi"))
        assertConverged(listOf(alice, bob), atLeast = 2) { it.dmWith(if (it === alice) bob else alice) }
        unlink(alice, bob)
        awaitDmScope(alice, bob)
        awaitDmScope(bob, alice)
        if (air == null) return
        air.lossy = { _, _ -> true }
        assertTrue(alice.sendDm(bob, "are you on the relay?"))
        assertTrue(bob.sendDm(alice, "i am"))
        awaitSpoolPresent(alice, bob)
        awaitSpoolPresent(bob, alice)
        air.lossy = { _, _ -> false }
        // Settled before the scenario reads any baseline: the receipts for those two DMs are frames too.
        assertConverged(listOf(alice, bob), atLeast = 4) { it.dmWith(if (it === alice) bob else alice) }
    }

    /**
     * Three nodes on one relay — alice, bob and carol — linked, acquainted and holding DM sessions both ways, so
     * every DM scope derives. Still linked on return: a scenario parts whichever radios it means to.
     */
    internal suspend fun threeOnOneRelay(
        spool: FakeSpool,
        limits: LabLimits = LabLimits(),
    ): Triple<LabNode, LabNode, LabNode> {
        val alice = node("alice", limits, spool = spool).apply { setDisplayName("Alice") }
        val bob = node("bob", limits, spool = spool).apply { setDisplayName("Bob") }
        val carol = node("carol", limits, spool = spool).apply { setDisplayName("Carol") }
        linkAll(alice to bob, bob to carol, alice to carol)
        awaitAcquainted(alice, bob, carol)
        listOf(alice to bob, alice to carol, bob to carol).forEach { (a, b) ->
            assertTrue(a.sendDm(b, "hello"))
            await(1) { b.decrypted(b.dmWith(a)).size }
            assertTrue(b.sendDm(a, "hi"))
            assertConverged(listOf(a, b), atLeast = 2) { it.dmWith(if (it === a) b else a) }
        }
        return Triple(alice, bob, carol)
    }

    /**
     * Takes [node] off its relay and waits until no worker is left — a phone with no route to the Internet, its
     * radios untouched, and a restart meanwhile keeps it off. [rejoinRelay] brings it back. The settings write is the
     * relay editor's own switch.
     */
    suspend fun leaveRelay(node: LabNode) {
        node.relayLeft = true
        node.settings.setSpoolEnabled(false)
        node.manager.refreshRelays()
        val gone = tryAwait(1) { if (node.manager.spoolStatus().isEmpty()) 1 else 0 }
        assertTrue("${node.name}'s relay workers never stopped: ${node.manager.spoolStatus().map { it.url }}", gone)
    }

    /** Puts [node] back on its relay and waits for the hello. */
    suspend fun rejoinRelay(node: LabNode) {
        node.relayLeft = false
        node.settings.setSpoolEnabled(true)
        node.manager.refreshRelays()
        val back = tryAwait(1, timeoutMs = SPOOL_AWAIT_MS) { if (node.manager.spoolStatus().any { it.connected }) 1 else 0 }
        assertTrue("${node.name} never reconnected to its relay", back)
    }

    /** Waits until [node]'s spool has heard from [peer] recently enough for the mesh to route on it (`peerLiveAt`). */
    suspend fun awaitSpoolPresent(
        node: LabNode,
        peer: LabNode,
    ) {
        // The scope is derived the moment the session confirms, healed on its SUB's digest, then the
        // profiles cross.
        val ok = tryAwait(1, timeoutMs = SPOOL_AWAIT_MS) { if (node.spoolPresent(peer)) 1 else 0 }
        assertTrue("${node.name} never saw ${peer.name} on the spool", ok)
    }

    /** Waits until [author]'s row for [messageId] carries [acker]'s receipt, and returns the plane it came over. */
    suspend fun awaitReceipt(
        author: LabNode,
        messageId: String,
        acker: LabNode,
    ): DeliveryPlane {
        val ok = tryAwait(1) { if (author.receiptPlanes(messageId).containsKey(acker.nodeId)) 1 else 0 }
        assertTrue(
            "${author.name} never got ${acker.name}'s tick for $messageId\n${report(nodes)}\n" +
                nodes.filter { it.loraLog.isNotEmpty() }.joinToString("\n") { "  ${it.name} lora: ${it.loraLog.takeLast(WINDOW_LORA)}" },
            ok,
        )
        return author.receiptPlanes(messageId).getValue(acker.nodeId)
    }

    /**
     * Waits until the custody stores of [nodes] agree — what a link's digest exchange settles a moment after
     * the profiles cross. [awaitAcquainted] folds this in, so a scenario that takes a link down the moment
     * the nodes have met cannot strand the later profile stamps on one side (no plane fans an old stamp
     * again); this stays for the fixtures that settle the stores at other points.
     */
    suspend fun awaitCustodyParity(vararg nodes: LabNode) {
        val ok = tryAwait(1) { if (nodes.map { it.custodyFingerprint() }.distinct().size == 1) 1 else 0 }
        assertTrue(
            "custody never settled among ${nodes.map { it.name }}:\n" +
                nodes.map { "  ${it.name}: ${it.custodyIds().sorted()}" }.joinToString("\n") + "\n${report(nodes.toList())}",
            ok,
        )
    }

    /**
     * Makes [nodes] people who know each other: each accepts every other's DM, as the Requests inbox's Accept does. A
     * message request's attachments are not fetched until it is accepted (ADR 2026-11.qu98, #282), so a scenario whose
     * nodes stand for contacts calls this after [awaitAcquainted]; one whose subject is a stranger or a request leaves those
     * nodes out. Each accept is awaited through the re-arm it sets off (`MeshManager`'s acceptance collector, counted as
     * `Files.acceptanceRearms`), once the collector has finished the round for its first value: a round still running
     * when the scenario sends would read the rows before a delivery wrote its row and hold the delivery's want to Wi-Fi
     * Aware (the js2p window, `StrandedAttachmentLabTest`'s flake of 2026-11-04). An id a node already accepted is
     * skipped, since it moves nothing the collector sees.
     */
    suspend fun befriend(vararg nodes: LabNode) {
        for (node in nodes) {
            // The collector's first round (its first value, launched after the start's sweeps, which a boot does not await)
            // bumps the same counter: a baseline read while it still runs would take its finish for the accept's round.
            val first = tryAwait(1) { if (node.metrics.files().acceptanceRearms >= 1) 1 else 0 }
            assertTrue("${node.name}'s acceptance collector never acted on its first value", first)
            for (other in nodes.filter { it !== node }) {
                // An id already accepted changes nothing the collector sees (`distinctUntilChanged`): no round to await.
                if (other.nodeId in node.settings.acceptedConversations.first()) continue
                val before = node.metrics.files().acceptanceRearms
                node.accept(other.nodeId)
                val ok = tryAwait(1) { if (node.metrics.files().acceptanceRearms > before) 1 else 0 }
                assertTrue("${node.name}'s acceptance of ${other.name} never re-armed", ok)
            }
        }
    }

    /**
     * Waits until the link-up among [nodes] is over: every pair has pinned the other's key, the custody stores
     * agree, every node's newcomer hooks have run, and what those hooks sent has been handled. A scenario may act
     * on the link the moment this returns — cut it, hold it, mint a group, count frames — on a node without a board. On
     * one with a board the newcomer-hooks wait returns early (the composite re-publishes the link set to its manager), so
     * that node's own originated count can still move.
     *
     * - **Keys and custody.** The profile push and the digest exchange are the handshake's two halves, and met
     *   means both: a node with a board and no link has nothing to fan an old profile stamp with
     *   (`RoomTickPlanesLabTest` cut the link on the pins alone and found the stores still settling on one slow core).
     * - **The newcomer hooks.** Parity does not mean a node's own hooks ran, since the other end's digest can settle
     *   it. Per newcomer, `MeshManager.watchNeighbors` runs the profile push, the digest, the key re-ask, the tick
     *   re-offer and the group-seed flush (`flushPendingGroupKeysFor`), so each node's link-up pass must return
     *   ([LabTransport.awaitNeighborsHandled]). A late flush once re-sent a seed into a scenario's hold and stamped the
     *   seed floor, and the scenario's key request then went unanswered (#201; #141's chaos seed 804399168).
     * - **What the hooks sent.** Every node's pass returns before anything is drained: a hook's send has landed on the
     *   peer by the time it returns. Each node then answers every digest it was handed
     *   ([LabTransport.awaitDigestsAnswered]) and handles every frame ([LabTransport.awaitInboundDrained]). The reply
     *   to a link-up digest reads the store when it is computed, so one a stall held back served a DM the scenario sent
     *   after this returned, into a link it had just made lossy (`ReofferLoopLabTest`, chaos seed 297158421). Handling
     *   a frame or a digest sends inline (a DM's receipt, the reply's frames), so the pass repeats until it has handed
     *   none of [nodes] a new frame or digest, and fails if that takes longer than [AWAIT_MS]. A launched send is not
     *   covered: a relay in its jitter, a tick behind `AckSync`'s debounce, a re-offer round.
     * - **A node with a board gains nothing from those waits.** Its manager reads the link set through the composite's
     *   `combine` and the digests and frames through its `merge`, so each signal comes early for it. It waits instead
     *   for its LoRa child to hold the radio's links ([LabNode.awaitBoardSawLinks]), as [unlink] does for a departure:
     *   the composite hands the link set over from a coroutine of its own, and under a stall the handshake can finish
     *   first. A DM sent next then met a board that still counted its peer as unlinked, and aired it
     *   (`LoraPocketLabTest`'s linked-DM gate under chaos seed 279241075, 2026-09-28).
     */
    suspend fun awaitAcquainted(vararg nodes: LabNode) {
        val pairs = nodes.flatMap { a -> nodes.filter { it !== a }.map { b -> a to b } }
        val ok = tryAwait(1) { if (pairs.all { (a, b) -> a.knows(b) }) 1 else 0 }
        val missing = pairs.filterNot { (a, b) -> a.knows(b) }.map { (a, b) -> "${a.name}→${b.name}" }
        assertTrue("profiles never exchanged among ${nodes.map { it.name }}; missing $missing\n${report(nodes.toList())}", ok)
        awaitCustodyParity(*nodes)
        nodes.forEach { it.awaitBoardSawLinks() }
        val handed = { nodes.sumOf { it.transport.framesReceived + it.transport.digestsReceived } }
        val quiet =
            withContext(Dispatchers.Default) {
                nodes.forEach { it.transport.awaitNeighborsHandled() }
                withTimeoutOrNull(AWAIT_MS) {
                    do {
                        val before = handed()
                        // The link-up's presence-key pass runs after its own short wait and may send a ctl 11.
                        nodes.forEach { it.awaitPresencePasses() }
                        nodes.forEach { it.transport.awaitDigestsAnswered() }
                        nodes.forEach { it.transport.awaitInboundDrained() }
                    } while (handed() != before)
                } != null
            }
        check(quiet) {
            "the link-up among ${nodes.map { it.name }} never went quiet: " +
                nodes.joinToString { "${it.name} frames=${it.transport.framesReceived} digests=${it.transport.digestsReceived}" }
        }
        awaitMeshcorePairsTaught(nodes.toList())
    }

    companion object {
        /**
         * The preset every lab MeshCore board reports and a channel air airs at: SF7 / 250 kHz / CR 4/5, a 181-B packet in
         * about 160 ms, wholly inside the 869.4–869.65 MHz 10 % sub-band the fake boards sit on (869.525 MHz).
         */
        const val LAB_SF = 7
        const val LAB_BW_HZ = 250_000

        /** The environment switch for a boards-everywhere run ([boardsAir]). */
        const val BOARDS_ENV = "KNIT_LAB_BOARDS"

        /** The DM tick hold a boards-everywhere run gives a node with no limits of its own for it. */
        const val BOARDS_ACK_HOLD_MS = 1_000L

        /** The Knit channel's slot on every lab board: a provisioned secondary, as ADR 045 leaves a real one. */
        const val KNIT_SLOT = 1

        /**
         * An air whose boards answer in lab time rather than LongFast's: the destination's ACK 50 ms after a unicast
         * lands and a retry every 300 ms, so a board that is off gives up in 1.5 s instead of the field's ~40 s. Only the
         * timing is shortened; every outcome, retry and airing is the firmware's (`FakeMeshtasticAir`).
         */
        internal fun quickAir(): FakeMeshtasticAir =
            FakeMeshtasticAir().apply {
                ackDelayMs = 50L
                retransmitMs = 300L
            }

        /**
         * How long a scenario waits for anything it expects. A convergence takes a few hundred ms on a
         * workstation and a few seconds on one core, so this is headroom for the CI runner — one shared
         * vCPU with 2 GB and swap, where a GC or a page-in can stall the whole JVM for seconds — not a
         * budget any scenario is meant to spend. A real failure costs one of these per unmet await.
         */
        const val AWAIT_MS = 30_000L
        const val POLL_MS = 25L
        const val WINDOW = 500

        /**
         * A group tick toward an absent author batches this long before it escalates into custody. The field
         * value is 45 s ([app.getknit.knit.mesh.AckSync.TICK_BATCH_DEBOUNCE_MS]); the lab shortens it so a tick
         * crossing a relay converges inside [AWAIT_MS] without changing which path it takes.
         */
        const val TICK_DEBOUNCE_MS = 300L

        /**
         * The ride hold, shortened the same way ([app.getknit.knit.mesh.AckSync.RIDE_HOLD_MS] is 60 s): a
         * scenario that wants the ride to win passes a longer one through [LabLimits.rideHoldMs].
         */
        const val RIDE_HOLD_MS = 300L

        /**
         * The field's re-offer interval (`MeshManager.NEIGHBOR_REOFFER_INTERVAL_MS`, private to its companion): a node
         * boots with it unless a scenario about the loop shortens it ([LabLimits.reofferIntervalMs]).
         */
        const val REOFFER_INTERVAL_MS = 60_000L

        /**
         * A blob round's first ask, lengthened ([app.getknit.knit.mesh.BlobExchange.FIRST_ASK_GRACE_MS] is 5 s): its
         * timer runs on wall time, and a scenario that counts copies must not race a slow runner's stall. A scenario
         * widens a round by advancing the clock this far and running a tick. Below
         * [app.getknit.knit.mesh.BlobExchange.ROUND_MS], so that jump never also opens the next round.
         */
        const val FIRST_ASK_GRACE_MS = 20_000L

        /**
         * The lab's proof round ([app.getknit.knit.mesh.spool.AttachmentDeferPolicy.PROOF_WAIT_MS], ADR 2026-10.vy27).
         * The hold runs on wall time, and a scenario that asserts nothing went up must not race a slow runner's stall;
         * the happy path settles on the next re-look once the answer is in, so a longer bound costs it nothing. A
         * scenario that means to push past the round advances the clock this far.
         */
        const val PROOF_WAIT_MS = 30_000L

        /**
         * How long a held pipe's feed reads as live before it counts as stalled (`FeedMeter.STALL_MS` is 15 s on a
         * phone; ADR 2026-10.nsr7), shortened: a holder parks every other asker behind a live feed for as long as it
         * lasts, and a scenario that holds one peer's files would otherwise stall the rest. A scenario about parking
         * boots its holder with a long one.
         */
        const val FEED_STALL_MS = 2_000L

        /**
         * What a phone queues for its router before a link's reader waits for room (`LabLimits.inboundSlots`, #331, ADR
         * 2026-11.43f7): the Bluetooth plane's inbound buffer of 256, the frame the composite's `merge` took from it and
         * waits to put in its channel of 64, that channel, and the frame the router is handling.
         */
        const val PHONE_INBOUND_SLOTS = 256 + 1 + 64 + 1

        /**
         * How long a fetch waits for its holder queries' answers, lengthened the same way
         * ([app.getknit.knit.mesh.BlobExchange.QUERY_WAIT_MS] is 5 s; ADR 2026-10.6e5t): a scenario that counts asks
         * must not race a slow runner's answer. With [FIRST_ASK_GRACE_MS] it stays under
         * [app.getknit.knit.mesh.BlobExchange.CYCLE_MS], so a wait and a grace never also open the next cycle.
         */
        const val QUERY_WAIT_MS = 15_000L

        /**
         * When a fetch queries again a neighbour that said it is fetching the blob, or that it asked to pull it through,
         * lengthened the same way ([app.getknit.knit.mesh.BlobExchange.FETCHING_RECHECK_MS] is 10 s): only a scenario's
         * clock jump and tick move it, never a slow run's wall clock. Below [app.getknit.knit.mesh.BlobExchange.CYCLE_MS]; on a run slow
         * enough that the jump also opens the next cycle, that cycle queries the same neighbour again, to the same end.
         */
        const val FETCHING_RECHECK_MS = 30_000L

        /**
         * Long enough for the scope reconcile (15 s) and a worker that missed an event and waits for its own
         * 60 s tick — the slow path a real relay client takes too; the fast path is a second or two.
         */
        const val SPOOL_AWAIT_MS = 90_000L

        /** What a node with a [FakeSpool] dials; the fake ignores the address. */
        const val SPOOL_URL = "wss://lab.spool/spool/v1"

        /**
         * The Internet plane's timed round and attachment re-look under [LabLimits.calendarRounds] — fields
         * 60 s and 15 s. Long enough that a round is never back to back with the event-driven one before it.
         */
        const val CALENDAR_ROUND_MS = 1_000L

        /** A link-up's wait before its presence-key reconcile, in place of the field's random 2–20 s ([LabLimits]). */
        const val PRESENCE_LINK_UP_MS = 20L

        /** How long a departure is left visible before the next topology change ([unlink], [LabNode.restart]). */
        const val SETTLE_MS = 100L

        /** The newest warnings a failure report quotes ([report]); the stacks log a lot at boot. */
        const val WARNINGS_KEPT = 40

        /** How many of a board's last log lines a failed wait prints. */
        const val WINDOW_LORA = 40
    }
}

/**
 * The storage and ingress policy numbers a node boots with. Production takes the field defaults; a flood
 * scenario shrinks them so a handful of posts is a flood — same rules, same paths, smaller numbers.
 */
data class LabLimits(
    /** Newest posts a room keeps ([MessageRepository]'s `nearbyMaxMessages`). */
    val roomMaxMessages: Int = 2_000,
    /** Newest posts a room keeps per stranger ([MessageRepository]'s `roomMaxPerStranger`). */
    val roomMaxPerStranger: Int = 200,
    /** Newest rows a request thread keeps ([MessageRepository]'s `maxPerPendingThread`). */
    val maxPerPendingThread: Int = 50,
    /** `blocked_frames` entries kept per bucket ([MessageRepository]'s `blockedPerEntry`, revision 180's 2,048). */
    val blockedPerEntry: Int = MessageRepository.BLOCKED_KEPT_PER_ENTRY,
    /** Room posts one link may hand over at once ([IngressBudget]'s `burst`). */
    val ingressBurst: Int = IngressBudget.DEFAULT_BURST,
    /** Room posts per minute one link may sustain ([IngressBudget]'s `perMinute`). */
    val ingressPerMinute: Int = IngressBudget.DEFAULT_PER_MINUTE,
    /**
     * How long a room tick waits for a ride before it goes on its own
     * ([app.getknit.knit.mesh.AckSync.RIDE_HOLD_MS], ADR 2026-09.y5f3).
     */
    val rideHoldMs: Long = MeshLab.RIDE_HOLD_MS,
    /** How long a blob round's first ask has before every other neighbour is asked ([MeshLab.FIRST_ASK_GRACE_MS]). */
    val firstAskGraceMs: Long = MeshLab.FIRST_ASK_GRACE_MS,
    /** The carrier budget (`CARRIER_BLOB_BUDGET_BYTES`, 128 MiB): what a scenario fills with a few pictures (#282). */
    val carrierBlobBudgetBytes: Long = CARRIER_BLOB_BUDGET_BYTES,
    /**
     * How long a send of ours with nothing else to defer on holds for its proof round ([MeshLab.PROOF_WAIT_MS]; ADR
     * 2026-10.vy27): on the wall clock, so longer than production's, which a stalled node could outlast.
     */
    val proofWaitMs: Long = MeshLab.PROOF_WAIT_MS,
    /**
     * How often the manager's re-offer round runs ([MeshLab.REOFFER_INTERVAL_MS], the field value by default, so no
     * scenario's loop moves). A scenario about the loop itself shortens it; every other one pokes a round
     * with [LabNode.reoffer].
     */
    val reofferIntervalMs: Long = MeshLab.REOFFER_INTERVAL_MS,
    /**
     * How many reopened DM ids the router's guard table holds ([SeenSet.REOPENED_MAX], the field value by default). A
     * scenario about a full table shrinks it, so a flood of tens fills it rather than a thousand.
     */
    val reopenedMax: Int = SeenSet.REOPENED_MAX,
    /**
     * How many ids the router's seen set keeps ([SeenSet.DEFAULT_MAX_SIZE], the field value by default). A scenario that
     * flushes it (#233) shrinks it, so a burst of hundreds turns it over rather than four thousand frames, each one a
     * chaos-delayed dispatch.
     */
    val seenMax: Int = SeenSet.DEFAULT_MAX_SIZE,
    /**
     * The one-minute floor on a peer's flagged reset ([RatchetSessions.RESET_REPLACEMENT_MIN_INTERVAL_MS], ADR 023), as the
     * node applies it and as it models its peer's before it sends a reset (ADR 2026-09.qerd). The field value by default.
     * The open path stamps it on the wall clock, which a lab clock jump never moves, so a scenario that must outwait it
     * (the re-open of a floored reset, ADR 2026-11.sfms) shortens it — on every node of the scenario, or the sender's model
     * and the receiver's floor disagree.
     */
    val resetFloorMs: Long = RatchetSessions.RESET_REPLACEMENT_MIN_INTERVAL_MS,
    /**
     * How long a held pipe's feed reads as live before it stalls ([MeshLab.FEED_STALL_MS]; ADR 2026-10.nsr7): a parked
     * ask waits that long behind it. Short by default: a held pipe is a feed that never ends, and only a scenario about
     * parking means to wait on one.
     */
    val feedStallMs: Long = MeshLab.FEED_STALL_MS,
    /**
     * Whether the node queries its neighbours for a blob's holders before it asks (ADR 2026-10.6e5t;
     * `BuildConfig.BLOB_QUERY`, on in debug and off in release). Off by default, so every other scenario asks blind,
     * exactly as before the query existed.
     */
    val blobQuery: Boolean = false,
    /** How long its fetch waits for the answers ([MeshLab.QUERY_WAIT_MS]). */
    val queryWaitMs: Long = MeshLab.QUERY_WAIT_MS,
    /** When it queries a neighbour fetching the blob again ([MeshLab.FETCHING_RECHECK_MS]). */
    val fetchingRecheckMs: Long = MeshLab.FETCHING_RECHECK_MS,
    /**
     * Whether the node's link advertises that it answers a holder query (`CAP_BLOB_HAVE`) — every build does. False
     * plays a neighbour that predates it, the iOS port today: never queried, asked blind.
     */
    val answersHolderQueries: Boolean = true,
    /**
     * Whether the node's blob exchange carries the pull budget and deadline (ADR 2026-10.2drc). False plays the iOS port's
     * rules today, with [answersHolderQueries] false and [blobQuery] off beside it: its asks name no `pull` or `until`,
     * any ask refreshes its wants, and every echo of its pulls through without bound.
     */
    val pullBudgets: Boolean = true,
    /**
     * The custody store's bounds ([ForwardRepository]'s constructor). Give every node in a scenario the
     * same numbers: the content digest is folded over what these keep, and the bound must be identical
     * everywhere or the stores diverge by construction (`rules/mesh.md`).
     */
    val custodyTtlMs: Long = ForwardRepository.DEFAULT_TTL_MS,
    val custodyBroadcastTtlMs: Long = ForwardRepository.DEFAULT_BROADCAST_TTL_MS,
    val custodyMaxRows: Int = ForwardRepository.DEFAULT_MAX_ROWS,
    val custodyMaxPerSender: Int = ForwardRepository.DEFAULT_MAX_PER_SENDER,
    val custodyMaxPerGroup: Int = ForwardRepository.DEFAULT_MAX_PER_GROUP,
    val custodyMaxBroadcast: Int = ForwardRepository.DEFAULT_MAX_BROADCAST,
    val custodyMaxSignedBytes: Int = ForwardRepository.DEFAULT_MAX_SIGNED_BYTES,
    /** The profile cap (#234): custody's, and the door's, which reads the same value. */
    val custodyMaxProfileSignedBytes: Int = ForwardRepository.DEFAULT_MAX_PROFILE_SIGNED_BYTES,
    /**
     * The round each carrying plane's custody answers are cut to (the custody-carry-policy contract's §2, release on drain):
     * production's table. A plain lab pipe delivers as it sends, so it reads drained after every frame and an answer goes
     * in back-to-back rounds; a held pipe or an air link holds the next round until it drains under one. A scenario whose
     * subject is a round's size may pass a table of its own.
     */
    val custodyPace: CustodyPace = CustodyPace.CONTRACT,
    /**
     * Whether the re-offer tick's custody digest backs off while this node's offers draw nothing (§7). Off by default: a
     * scenario that shortens [reofferIntervalMs] to run the real loop ticks on the wall clock, and would sit out the
     * back-off's 30 s tolerance. A scenario about the back-off turns it on and ticks with [LabNode.tick]. [LabNode.reoffer]
     * offers whatever this says.
     */
    val custodyReofferBackoff: Boolean = false,
    /**
     * Whether the global cap's choice of row reads every spread as 0 (the custody-carry-policy contract's §5, key 2 off):
     * the node's carry ledger is still fed and still read by the serve order, the memo and the re-offer, and only the
     * repository's [app.getknit.knit.mesh.CarryReader.snapshot] reads nothing, so the cap orders by `(sentAt, id)` within
     * the largest bucket as before the ledger. Off by default; the simulator's `knit.meshSimZeroSpread` turns it on, to
     * measure the eviction key apart from the serve order and the pace.
     */
    val custodyZeroSpread: Boolean = false,
    /**
     * How long the ✓✓ for a DM that arrived over the board batches ([DmAckCoalescer.HOLD_MS], ADR 054). The
     * field value by default: a scenario that waits for that tick shortens it.
     */
    val dmAckHoldMs: Long = DmAckCoalescer.HOLD_MS,
    /**
     * Read receipts' deadlines (ADR 2026-11.z6jw): an owed read toward a linked author, and toward an absent one before it
     * doubles (`ReadSync`). The field values by default; `ReadReceiptLabTest` lengthens both so only its own clock jump
     * ends them, never a slow run's real-time wake.
     */
    val readLinkedDeadlineMs: Long = ReadSync.LINKED_DEADLINE_MS,
    val readAbsentBaseMs: Long = ReadSync.ABSENT_BASE_MS,
    /** Read receipts' daily budget of standalone custodied frames (`ReadSync.DAILY_BUDGET` by default). */
    val readBudget: Int = ReadSync.DAILY_BUDGET,
    /**
     * How long after a read the best-effort quick copy goes to a near author (`ReadSync.QUICK_DELAY_MS`, real time). A
     * scenario about another route sets it out of reach, so a quick copy in flight never lands inside its baselines.
     */
    val readQuickDelayMs: Long = ReadSync.QUICK_DELAY_MS,
    /**
     * How often the board's linger sweep re-reads its heard set (`LoraMeshTransport.LINGER_SWEEP_MS`, a minute in the
     * field). A scenario that moves the calendar past `REACHABLE_LINGER_MS` shortens it, so the boards forget each
     * other inside an await — the jump moves the decision, never the `delay` that asks it.
     */
    val loraLingerSweepMs: Long = LoraMeshTransport.LINGER_SWEEP_MS,
    /**
     * A MeshCore session's reconnect backoff base, or null for the field's 5 s (`MeshcoreSession`'s default): a scenario that
     * powers a board off and on waits it out on the wall clock, so it may shorten it.
     */
    val meshcoreBackoffMs: Long? = null,
    /**
     * The Internet plane's timed round and attachment re-look ([ScopeSync.TICK_INTERVAL_MS],
     * [ScopeSync.ATTACHMENT_RETRY_MS]). The field values by default, so every spool scenario still converges on
     * the events and a lost wake shows as a slow scenario (`scripts/lab-chaos.sh` names those). Only a scenario
     * whose step waits on a timer no poke reaches shortens them: a calendar transition — a [LabClock.advance] the
     * next timed round must notice, as [calendarRounds] does, since the jump cannot move a `delay` — or the spool's
     * ask-only attachment presence, where a first look before the upload lands waits out the re-look alone.
     */
    val spoolTickMs: Long = ScopeSync.TICK_INTERVAL_MS,
    val spoolAttachmentRetryMs: Long = ScopeSync.ATTACHMENT_RETRY_MS,
    /**
     * Whether the node reads blinded adverts (`Protocol.CAP_BLIND_ADVERT`, ADR 2026-11.xp6d) — in its profile and its radio
     * link HELLO, as a build that ships the bit does. Off by default, so a lab node models a build from before the Bluetooth
     * reader shipped it: the bit is withheld from its profile (`MeshManager.withheldCapabilities`), though
     * `LOCAL_CAPABILITIES` carries it now. Not from a direct link's lane HELLO, which is the build's own (`Protocol.hello`
     * writes `LOCAL_CAPABILITIES`): over a direct link every lab node reads as a tag reader, as every build since the
     * reader does, and the link-up's presence-key pass may send a ctl 11 across it, a late use a scenario timing the link's
     * idle close must allow. [LabNode.blindAdvert] moves it across a restart.
     */
    val blindAdvert: Boolean = false,
    /**
     * Whether a node with links ([MeshLab.node]'s `internet`) takes a link's signal over its radio links
     * (`Protocol.CAP_LINK_SIG_RADIO`, docs/DIRECT_LINKS.md L-2-8), as every build with links does since #237. False models
     * a build from before it: its profile carries `CAP_INET_LINK` alone, so its signals ride the spools' sigs only.
     */
    val linkSignalOverRadio: Boolean = true,
    /**
     * How many frames the node's router queues before a link frame waits on its pipe for room and a page is dropped, as a
     * phone's Bluetooth plane does ([MeshLab.PHONE_INBOUND_SLOTS], [LabTransport.inboundSlots]). Null, the default, queues
     * every frame at once: a scenario about what crosses a link, not about a router that fell behind.
     */
    val inboundSlots: Int? = null,
    /**
     * Whether the node mints and sends its own presence keys, as `BuildConfig.PRESENCE_KEYS` decides (ADR 2026-11.xp6d's
     * staging): on, every build as shipped; off, a build that reads tags and receives, stores and resolves its contacts'
     * keys but mints and sends none of its own (`MeshManager.sendsPresenceKeys`).
     */
    val sendsPresenceKeys: Boolean = true,
    /** How long a link-up waits before its presence-key reconcile (a random 2–20 s in the field). */
    val presenceLinkUpDelayMs: Long = MeshLab.PRESENCE_LINK_UP_MS,
    /**
     * The link door the node's build opens when [MeshLab.doorLink] links it (#313): this build's sealed form by default,
     * or an older build's ([LinkDoor.PROOF] for v2.11.x, [LinkDoor.PLAIN] for v2.10.x), whose proof and seal bits its
     * profile then withholds too. A node linked by [MeshLab.link] runs no door, whatever this says.
     */
    val linkDoor: LinkDoor = LinkDoor.SEALED,
    /**
     * The node's radio for its air links ([NodeAir], [LinkAir]): every record in or out of the node on an air link takes
     * its bytes at this rate too, as a phone's controller serves all its connections from one set of connection events.
     * Null, the default, bounds an air link by its own rate alone; a link with no air is never bounded.
     */
    val nodeAirBytesPerSecond: Long? = null,
    /**
     * Whether the node's build has post-quantum on (ADR 2026-11.d97g, the pqxdh contract §2): the switch's build default,
     * one `PostQuantumSwitch` per boot handed to the identity key store, the manager and the DM ratchet as `di/AppModule` and
     * `di/MeshModule` hand theirs. Off by default, so a lab node is a build from before the flip: it mints, publishes and
     * pins nothing post-quantum and only relays `pqkeys`. Once its identity has published or pinned, the switch stays on
     * whatever this says (contract §2), as a phone's does. [LabNode.postQuantum] moves it across a restart.
     */
    val postQuantum: Boolean = false,
    /**
     * Whether the node's downgrade gates read its lab clock (ADR 2026-11.d97g, the pqxdh contract §8): the clock
     * `InboundPipeline` takes as `downgradeClock`, on which a refused v1 DM's claim and the group-only budget run (the owed
     * downgrade reset and F4 that once ran on it went with the session-set contract's §9, revision 57). `MeshManager`
     * leaves it at the wall clock, its production value,
     * while every reset the manager seals itself (`resetSession`, a restore's) stamps the floor on the lab clock, so a lab
     * jump moves none of those timers, and a floor a manager-side reset stamped ahead of the wall never opens. On, the boot
     * sets the pipeline's clock to [LabNode.now] by reflection before the start (there is no constructor seam on the
     * manager), so a jump and a poke ([LabNode.reoffer], the 60 s tick) move them. The open path's own floors (qerd's answer
     * stamps, the one-minute replacement floor, [resetFloorMs]) read the pipeline's injected clock (`InboundPipeline`'s
     * `openClock`), so they move with the lab clock whatever this says. Off by default: the post-quantum scenarios written
     * before it keep the wall clock they were written against.
     */
    val downgradeOnLabClock: Boolean = false,
    /**
     * Whether a scenario may fail this node's set-store check ([LabNode.failSetReads]): the facade is then a spy whose
     * `sealsInSet` throws while the fault is set. Off by default, so every other scenario runs the facade unwrapped.
     */
    val setReadFaults: Boolean = false,
) {
    /** These limits with the Internet plane's timed waits cut to [MeshLab.CALENDAR_ROUND_MS] (see [spoolTickMs]). */
    fun calendarRounds(): LabLimits = copy(spoolTickMs = MeshLab.CALENDAR_ROUND_MS, spoolAttachmentRetryMs = MeshLab.CALENDAR_ROUND_MS)
}

/**
 * A node's end of a direct link's handshake, holdable: from [hold] on, the first flush on a link's socket returns only at
 * [release], so the HELLO has gone and this end's `DirectLinkTransport.run` has not — the window between a peer's publish
 * and this end's (#295), for either role: an answerer stops with its reply out, an offerer before it reads the reply. Held
 * after the flush and not at it: the stream cuts a segment only on a flush, so a hold ahead of one would leave the HELLO
 * unsent and the peer never up. [fail] ends the hold as a handshake that died. `MeshLab.close` releases it as a net, since a
 * thread parked here cannot be cancelled; a link held past `DirectLinkTransport.HANDSHAKE_MS` is closed by that watchdog.
 */
class LabHelloGate {
    @Volatile
    private var opened: CompletableFuture<Boolean> = CompletableFuture.completedFuture(true)

    private val waiting = AtomicInteger()

    /** How many handshakes are stopped at the gate right now. */
    val parked: Int get() = waiting.get()

    /** From now on, the first flush on every link's socket waits for [release] or [fail]. */
    fun hold() {
        check(opened.isDone) { "the gate is already holding: release it first" }
        opened = CompletableFuture()
    }

    /** Lets every parked handshake go on, and every later one. */
    fun release() {
        opened.complete(true)
    }

    /** Ends every parked handshake with a failed write, as a stream that broke under it; every later one goes on. */
    fun fail() {
        val held = opened
        opened = CompletableFuture.completedFuture(true)
        held.complete(false)
    }

    /** [socket], its first flush held here. */
    internal fun over(socket: LinkSocket): LinkSocket =
        object : LinkSocket by socket {
            private val hello = AtomicBoolean(true)

            override val output: OutputStream =
                object : OutputStream() {
                    override fun write(b: Int) = socket.output.write(b)

                    override fun write(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ) = socket.output.write(b, off, len)

                    override fun flush() {
                        socket.output.flush()
                        if (hello.compareAndSet(true, false)) pass()
                    }

                    override fun close() = socket.output.close()
                }
        }

    private fun pass() {
        val gate = opened
        if (gate.isDone && gate.get()) return
        waiting.incrementAndGet()
        try {
            if (!gate.get()) throw IOException("the handshake died at the gate")
        } finally {
            waiting.decrementAndGet()
        }
    }
}

/**
 * One phone. The persistent half (identity secret, database, settings file) outlives [boot]/[shutdown], so
 * [restart] is a real process death: every in-memory structure — `PendingInbound`, `PendingGroupKeys`, the
 * ratchet caches, the seen set — is rebuilt from what was committed.
 */
@Suppress("LargeClass") // one phone's whole DI wiring plus every verb a scenario drives it with; splitting would scatter the mirror
class LabNode internal constructor(
    val name: String,
    private val context: Context,
    private val dir: File,
    private val limits: LabLimits,
    private val air: FakeMeshtasticAir?,
    private val spool: FakeSpool?,
    private val spoolOptIn: Boolean,
    private val withCommons: Boolean,
    clock: LabClock,
    private val pages: LabPages? = null,
    // Another node's identity file, for a twin (`MeshLab.node(sameIdentityAs)`); null mints a fresh one.
    seedIdentity: ByteArray? = null,
    // The lab's scheduling noise ([LabChaos]): this node's dispatchers and pipes run under it. Null = none.
    private val chaos: LabChaos? = null,
    // A free issuer for this node's relay ([MeshLab.node]); null wires no tickets.
    private val freeIssuer: LabFreeIssuer? = null,
    // The house relays and this node's home among them ([MeshLab.node]); null leaves the node on [spool] alone.
    private val publicRelays: LabPublicRelays? = null,
    private val home: String? = null,
    private val directLinks: Boolean = false,
    // This node's place on the lab's Internet ([MeshLab.node]'s `internet`); kept across restarts, as a phone's NAT is.
    private val internet: LabInternet.Phone? = null,
    // The MeshCore air this node's board is on ([MeshLab.node]'s `meshcore`), and its plane's fragment-id source; null: none.
    private val meshcoreAir: FakeMeshcoreAir? = null,
    private val meshcoreFragIds: (() -> Int)? = null,
    private val groupCasts: Boolean = false,
) {
    /** [delegate], or its chaos-lagged form when the lab runs under [chaos]. */
    private fun dispatcher(delegate: CoroutineDispatcher): CoroutineDispatcher = chaos?.dispatcher(delegate) ?: delegate

    /** This node's clock: the lab's shared calendar, plus its own skew if a scenario gave it one. */
    val now: () -> Long = clock.forNode(name)

    /**
     * Whether the node's build reads blinded adverts (`CAP_BLIND_ADVERT`, [LabLimits.blindAdvert]): read at each boot, so
     * a [restart] that flips it is the same phone's next build — its profile republished with the bit, its HELLO with it.
     */
    @Volatile
    var blindAdvert: Boolean = limits.blindAdvert

    /**
     * Whether the node's build has post-quantum on ([LabLimits.postQuantum]): read at each boot, so a [restart] that flips
     * it is the same phone's next build. A switch that has published or pinned stays on regardless (contract §2).
     */
    @Volatile
    var postQuantum: Boolean = limits.postQuantum

    /**
     * This boot's post-quantum switch (`PostQuantumSwitch`, the one `di/AppModule` builds): read by the key store at each
     * call, so null — before the first boot — answers off, and a restart's new switch takes over at its boot.
     */
    @Volatile
    private var pqSwitch: PostQuantumSwitch? = null

    /**
     * How far the presence-key engine's clock runs ahead of [now] (ADR 2026-11.xp6d's B3): a clock-ahead mint without
     * stamping every frame the node sends into the future, which custody would refuse and the oracle would see.
     */
    @Volatile
    var presenceSkewMs: Long = 0L

    /**
     * Test seam: told of each ratchet critical section's result (the DM facade's and the group facade's, which share the
     * transactor) once its transaction has returned, with the caller's coroutine context. For a scenario that must know a
     * coroutine of its own did not run a section: a run refused on the seal effects' collector, which leaves nothing in
     * the store or the log. Read at each call, so a [restart] keeps it. Null unless a scenario sets it.
     */
    @Volatile
    internal var onRatchetSection: ((result: Any?, context: CoroutineContext) -> Unit)? = null

    /** This node's DM ratchet facade, rebuilt at each boot: what a scenario reads a session's root tag through. */
    private lateinit var ratchetSessions: RatchetSessions

    /** The DM ratchet facade as `di/MeshModule` builds it, over this node's store and the shared lock, kept for [rootTagFor]. */
    private fun newRatchet(
        ratchetMutex: Mutex,
        transactor: SessionTransactor,
    ): RatchetSessions =
        RatchetSessions(
            store = RatchetRepository(db.ratchetDao()),
            dhIdentityPriv = keyStore::dhIdentityPrivate,
            spkPrivFor = keyStore::prekeyPrivFor,
            mutex = ratchetMutex,
            transact = transactor,
            onReclaimed = { metrics.onRatchetReclaimed() },
            resetFloorMs = { limits.resetFloorMs },
            // As `di/MeshModule` wires it (ADR 2026-11.sc3w): a responder we never sealed on exports only for an accepted DM.
            exportsQuiet = { ids ->
                val acceptance = AcceptanceSnapshot.of(settings, peers, messages, nodeId)
                ids.filterTo(HashSet()) { acceptance.isAccepted(it) }
            },
            // As `di/MeshModule` wires it (the session-set contract §11, revision 113): a set peer exports once accepted.
            exportsSet = { ids ->
                val acceptance = AcceptanceSnapshot.of(settings, peers, messages, nodeId)
                val active = db.groupDao().allActive()
                acceptance.admitsSetExport(ids, settings.blockedNodeIds.first()) { active }
            },
            // Post-quantum (ADR 2026-11.d97g), as `di/MeshModule` wires it: our KEM prekeys' seeds, the peer's lock and
            // readiness from the pin table, the `pqRoots` counter, and the keep set the lock binds. On this node's clock.
            kemSeedFor = keyStore::pqPrekeySeedFor,
            pqPeer = { peerId ->
                val pins = PeerPqRepository(db)
                val locked = pins.locked(peerId)
                PqReadiness.ratchetPeer(
                    on = pqSwitch?.isOn() == true,
                    locked = locked,
                    held = if (locked) pins.keys(peerId) else null,
                    now = now(),
                )
            },
            onPqRoot = { metrics.onPqRoot() },
            pqKept = { peerId -> manager.pqKeepSet().keeps(peerId) },
            // As `di/MeshModule` wires them: the group-only budget drawn at a lock declaration's mint toward a peer whose DM
            // isn't accepted (the session-set contract's revisions 189 and 190), one per boot.
            groupOnlyBudget = PqResetBudget(RatchetSessions.GROUP_ONLY_RESETS_PER_HOUR),
            drawsOnGroupBudget = { peerId -> !AcceptanceSnapshot.of(settings, peers, messages, nodeId).isAccepted(peerId) },
            // Option (d)'s record (the session-set contract §3), as `di/MeshModule` wires it but written at once: the lab's
            // scenarios restore right after an answer, and a coalescing window on the lab clock would hold it back.
            onAnswered = { peerId, alias ->
                keyStore.recordAnsweredInits(listOf(AnsweredInit(peerId, alias.toByteArray(), now())), now())
            },
            // The session set's seal path (contract §1, §5, §12), as `di/MeshModule` wires it: the pinned prekey id for §5's
            // candidacy and the pinned signed prekey a seal decides on (both read under the lock, revision 175), our own
            // post-quantum switch for §1's seal-side entry, and §12's counters.
            peerSpkId = { peerId -> peers.find(peerId)?.prekeyId },
            pinnedPrekey = { peerId -> peers.find(peerId)?.let(::pinnedPrekeyOf) },
            pqOn = { pqSwitch?.isOn() == true },
            onSetCounted = { metrics.onSessionSet(it) },
            // One stamp per seal (the session-set contract §8, revision 147): on this node's clock, as the DI's on the phone's.
            stampClock = { now() },
        ).let { real ->
            if (!limits.setReadFaults) return@let real
            spyk(real).also { spy ->
                coEvery { spy.sealsInSet(any()) } coAnswers {
                    check(!failSetReads) { "a set store fault" }
                    callOriginal()
                }
            }
        }.also { ratchetSessions = it }

    /** The [app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto.rootTag] of the session this node holds with [peer] now. */
    suspend fun rootTagFor(peer: LabNode): Long? = ratchetSessions.rootTagFor(peer.nodeId)

    /**
     * One emission on the session facade's root changes for [peerId] ([RatchetSessions.exportPolicyChanged]), as an
     * acceptance pass makes: a marker whose held flush ([MeshMetrics.onHeldRootPass]) ends after every earlier one's.
     */
    fun markRootChange(peerId: String) = ratchetSessions.exportPolicyChanged(peerId)

    /** The held store's bound state, read from its private fields under its lock: whether [author] counts as kept now. */
    fun heldBoundState(author: String): String {
        val held = checkNotNull(HELD_FIELD.get(manager))
        return synchronized(held) {
            "keepSetUnread=${HELD_UNREAD_FIELD.get(
                held,
            )} keptAtTrim(${author.take(6)})=${(HELD_KEPT_FIELD.get(held) as Set<*>).contains(author)}"
        }
    }

    /**
     * The DM session row this node holds with [peerId] as the ratchet reads it under its lock, or null: what
     * [RatchetPeerState] leaves out, whether the root and the draining one are post-quantum (ADR 2026-11.d97g) among it.
     * Read-only; for a peer no [LabNode] stands behind (a [LabSybil]) too.
     */
    suspend fun ratchetRowWith(peerId: String): RatchetEngine.SessionState? = ratchetSessions.sessionFor(peerId)

    /** [ratchetRowWith] for [peer]. */
    suspend fun ratchetRow(peer: LabNode): RatchetEngine.SessionState? = ratchetRowWith(peer.nodeId)

    /**
     * The session-set record this node holds with [peer] as stored (the session-set contract §1: its existence is
     * membership), or null outside the set. Read-only, outside the ratchet lock: a scenario reads it once the inbound has
     * drained.
     */
    suspend fun sessionSetWith(peer: LabNode): SessionSetRecord? = RatchetRepository(db.ratchetDao()).loadSet(peer.nodeId)

    /** Whether this node's set re-seal run toward [peer] is in flight (`RatchetSessions.resealInFlight`). */
    fun resealInFlight(peer: LabNode): Boolean = ratchetSessions.resealInFlight(peer.nodeId)

    /**
     * The envelope id of each blob [spool] took into the live DM scopes this node shares with [peer] (every held session's,
     * for a set peer), by blob id, each opened with the pair's own keys (`ScopeRegistry`'s derivation from the exported root).
     * The spool cannot say whose a blob is, so a scenario that must name one frame's blob opens them; a blob the keys do not
     * open is left out. [dmScopeFrameIdsBySession] keeps them apart by scope.
     */
    suspend fun dmScopeFrameIds(
        peer: LabNode,
        spool: FakeSpool,
    ): Map<String, String> = dmScopeFrameIdsBySession(peer, spool).values.fold(emptyMap()) { all, one -> all + one }

    /**
     * [dmScopeFrameIds] per session (the session-set contract §11: one scope a session): each live DM scope this node shares
     * with [peer], by scope id hex, to the envelope id of each blob [spool] took into it, by blob id. A classical peer has its
     * one root's scope.
     */
    suspend fun dmScopeFrameIdsBySession(
        peer: LabNode,
        spool: FakeSpool,
    ): Map<String, Map<String, String>> =
        dmExportRoots(peer).associate { root ->
            val scopeId = ScopeCrypto.dmScopeId(root, nodeId, peer.nodeId)
            val keys = ScopeCrypto.dmSealKeys(root, nodeId, peer.nodeId)
            hex(scopeId) to
                spool
                    .pushedTo(hex(scopeId))
                    .toSet()
                    .mapNotNull { blobId ->
                        val blob = spool.pushedData[blobId] ?: return@mapNotNull null
                        val unsealed = runCatching { ScopeCrypto.open(keys, scopeId, blob) }.getOrNull() ?: return@mapNotNull null
                        WireCodec.decodeEnvelope(unsealed.signed)?.let { blobId to it.id }
                    }.toMap()
        }

    /**
     * The pair scope this node shares with [peer] (spec §3.5): its id hex, and an opener for a blob of it that answers the
     * envelope inside, or null when the keys do not open it. Keyed by the identity pair secret, as `ScopeRegistry` derives it,
     * so it exists whatever the session is: what a scenario names one frame's blob in that scope by.
     */
    fun pairScopeOpener(peer: LabNode): Pair<String, (ByteArray) -> RelayEnvelope?> {
        val peerIk = checkNotNull(PublicKeyBundle.decode(peer.identity.publicKeyBundle())).dhPublicKey()
        val secret = ScopeCrypto.pairSecret(keyStore.dhIdentityPrivate(), peerIk)
        val scopeId = ScopeCrypto.pairScopeId(secret, nodeId, peer.nodeId)
        val keys = ScopeCrypto.pairSealKeys(secret, nodeId, peer.nodeId)
        return hex(scopeId) to { blob ->
            runCatching { ScopeCrypto.open(keys, scopeId, blob) }.getOrNull()?.let { WireCodec.decodeEnvelope(it.signed) }
        }
    }

    /** Whether our session with [peer] is our own unanswered flagged reset (`RatchetSessions.ownPendingResets`). */
    suspend fun holdsOwnPendingResetTo(peer: LabNode): Boolean = ratchetSessions.ownPendingResets().any { it.peerId == peer.nodeId }

    /** Whether the anchor keeper counts [peer] among the contacts it keeps an anchor for (`MeshManager.anchorTargets`). */
    suspend fun keepsAnchorFor(peer: LabNode): Boolean = peer.nodeId in manager.anchorTargets(nodeId)

    /**
     * Waits until every link-up presence-key pass this node scheduled has run (`MeshManager`'s delayed reconcile,
     * `presenceLinkPassesCompleted`), so an acquaintance covers the keys a link-up hands over. A node whose link-up wait
     * is held off past [MeshLab.AWAIT_MS] on purpose ([LabLimits.presenceLinkUpDelayMs]) is not waited for.
     */
    internal suspend fun awaitPresencePasses() {
        if (limits.presenceLinkUpDelayMs >= MeshLab.AWAIT_MS) return
        val done =
            withTimeoutOrNull(MeshLab.AWAIT_MS) {
                while (metrics.keys().let { it.presenceLinkPassesCompleted < it.presenceLinkPassesScheduled }) delay(1)
            } != null
        check(done) { "$name: a link-up presence-key pass never completed (${metrics.keys().presenceLinkPassesScheduled} scheduled)" }
    }

    // The key engine's debug lines, logged and read for [presenceKeyFrames].
    private fun onPresenceDebug(line: String) {
        Log.w("PresenceKeyEngine", "$name: $line")
        PRESENCE_KEY_FRAME.find(line)?.let { presenceKeyFrames += it.groupValues[1] }
    }

    /** This node's direct contacts as its key engine reads them (`contacts/DirectContacts`), rebuilt at each boot. */
    lateinit var directContacts: DirectContacts
        private set

    /** This node's presence-key rows: its own keys and the ones its peers handed it (the step-5 read side). */
    val presenceKeys: PresenceKeyRepository by lazy { PresenceKeyRepository(db) }

    /**
     * This boot's post-quantum switch, as `di/AppModule` builds it: the build default ([postQuantum]) and withheld bits, and
     * on for good once the identity published or pinned. One instance, read by the key store, the ratchet and the manager.
     */
    private fun newPostQuantumSwitch(): PostQuantumSwitch =
        PostQuantumSwitch(
            buildDefault = postQuantum,
            withheldCapabilities = withheldCapabilities(),
            published = { keyStore.lastPublishedPqKeys() != null },
            log = { line -> Log.i("PostQuantum", "$name: $line") },
        ).also { pqSwitch = it }

    /** What the node's link HELLO advertises at this boot: the holder query, and tag reading when [blindAdvert]. */
    private fun helloCapabilities(): Long =
        (if (limits.answersHolderQueries) Protocol.CAP_BLOB_HAVE else 0L) or (if (blindAdvert) Protocol.CAP_BLIND_ADVERT else 0L)

    /**
     * The bits of `LOCAL_CAPABILITIES` the node's profile leaves out at this boot, as `MeshManager.withheldCapabilities`: a
     * node that does not read tags models a build from before the Bluetooth reader shipped the bit (ADR 2026-11.xp6d).
     */
    private fun withheldCapabilities(): Long =
        (if (blindAdvert) 0L else Protocol.CAP_BLIND_ADVERT) or (limits.linkDoor.withheld and Protocol.CAP_BLIND_ADVERT.inv())

    /** The link door this node's build opens ([LabLimits.linkDoor]). */
    val linkDoor: LinkDoor get() = limits.linkDoor

    /** This node's end of a link door ([MeshLab.doorLink]): its identity's proof half, its build, its counters. */
    internal fun doorEnd(): LabDoor.End =
        LabDoor.End(nodeId, limits.linkDoor, LinkProver(keyStore.keys().publicBundle, messageCrypto::signRaw), metrics)

    /**
     * The bits beyond `LOCAL_CAPABILITIES` the node's profile carries at this boot, as `MeshManager.extraCapabilities`.
     * Every lab node wires the group walkie (`groupWalkieWired`), so it says so, as `di/CallWiring` does.
     */
    private fun profileCapabilities(): Long =
        linkCapabilities() or (if (blindAdvert) Protocol.CAP_BLIND_ADVERT else 0L) or Protocol.CAP_GROUP_WALKIE

    // A node with links carries the link bit, and the radio lane's beside it unless it models a build from before (L-2-8).
    private fun linkCapabilities(): Long =
        when {
            internet == null -> 0L
            limits.linkSignalOverRadio -> Protocol.CAP_INET_LINK or Protocol.CAP_LINK_SIG_RADIO
            else -> Protocol.CAP_INET_LINK
        }

    // --- persistent across restarts ---

    // The keystore-wrapped identity file, held as bytes: IdentityKeyStore only ever calls read()/store().
    private var secretBytes: ByteArray? = seedIdentity?.copyOf()
    private val secret =
        mockk<KeystoreSecret> {
            every { read() } answers { secretBytes?.let { bytes -> Unwrapped.Present(bytes.copyOf()) } ?: Unwrapped.Absent }
            every { store(any(), any()) } answers { secretBytes = firstArg<ByteArray>().copyOf() }
        }

    // A lost database key's mark (`DatabaseKey`'s wipe writes it, the next start reads it), outside the database it outlives.
    private val databaseLoss = DatabaseLossMark(File(dir, DatabaseLossMark.FILE))

    // Nothing post-quantum is minted while the switch is off (`di/AppModule`); read at each call, across restarts.
    private val keyStore = IdentityKeyStore(secret, pqOn = { pqSwitch?.isOn() == true })
    val identity = Identity(keyStore) { "device-$name" }

    val db: KnitDatabase =
        Room
            .inMemoryDatabaseBuilder(context, KnitDatabase::class.java)
            .allowMainThreadQueries()
            .apply { if (chaos != null) setQueryCoroutineContext(dispatcher(Dispatchers.IO)) }
            .build()

    private val settingsScope = CoroutineScope(SupervisorJob() + dispatcher(Dispatchers.IO))
    private val dataStore = PreferenceDataStoreFactory.create(scope = settingsScope) { File(dir, "settings.preferences_pb") }

    // As `di/AppModule` wires it: `BlockedFrames.recordBeforeUnblock` (revision 180), over this boot's stores.
    val settings: SettingsStore =
        SettingsStore(dataStore, beforeUnblock = { peer ->
            BlockedFrames(messages, groups, peers, this.settings, selfId = { nodeId }, custody = forwardStore, clock = now)
                .recordBeforeUnblock(peer)
        }, clock = now)

    /** The ticket keys and the free half (docs/VOICE_CALLS.md §2.6), seeded with [freeIssuer] for its audience. */
    val ticketKeys = TicketKeyStore(dataStore, freeIssuer?.let { mapOf(it.aud to it.origin) }.orEmpty())

    // What the manager is handed: the store only where a free issuer is wired, so every other node runs without tickets.
    private val freeKeys: TicketKeyStore? = ticketKeys.takeIf { freeIssuer != null }

    /** The holder's side of the supporter badge (ADR 2026-10.r99s), in the same settings file, kept across restarts. */
    val badges = BadgeStore(dataStore)

    /** The sealed profile's MeshCore claim (ADR 2026-11.gsqu, Stage 4), in the same settings file, kept across restarts. */
    val meshcoreClaims = MeshcoreClaimStore(dataStore)

    /**
     * Whether this node's build reads a MeshCore DM: each boot binds `MeshManager.bindMeshcoreDirect`, as Stage 5's
     * `di/MeshModule` will. Off by default, as a Stage 4 build is. Set by [driveMeshcoreBoard].
     */
    @Volatile
    var readsMeshcoreDms = false
        private set

    /**
     * Whether this node's image classifier calls every picture it decodes explicit — what the bundled model
     * says of a picture it minds. Read at each classification, so a scenario can flip it mid-run; kept across
     * restarts. Content filtering is on by default, so a flagged picture is also a refused one.
     */
    @Volatile
    var picturesExplicit = false

    /**
     * The texts this node's text moderator flags, whole — what the bundled models would say of words they mind. Read
     * at each classification, so a scenario can set it mid-run; empty, every text is allowed.
     */
    @Volatile
    var flaggedText: Set<String> = emptySet()

    /** This node's custody writes, holdable by a scenario ([LabCustodyGate]): a database slow to commit. */
    val custodyGate = LabCustodyGate()

    // --- the live stack, rebuilt by boot() ---

    /**
     * The short-range radio — links, holds, releases and, on a node with pages, the side channel. The LoRa
     * child, when there is one, sits beside it.
     */
    lateinit var transport: LabTransport
        private set

    /** The real LoRa plane over the shared air, or null for a node without a board. */
    internal var lora: LoraMeshTransport? = null
        private set

    /** This boot's board on the shared air, or null without one — what a scenario drops, replays into or brings back. */
    internal var boardLink: FakeMeshtasticLink? = null
        private set

    /** The direct-link plane ([MeshLab.directLink]), for a node built with `directLinks` or `internet`; else null. */
    internal var link: DirectLinkTransport? = null
        private set

    /**
     * This node's MeshCore board on [meshcoreAir] — hardware: made at the first boot, kept across restarts with its contacts,
     * slots and name — or null for a node without one.
     */
    internal var meshcoreBoard: FakeMeshcoreBoard? = null
        private set

    /**
     * MeshCore Public posts this node's plane handed the room and the pipeline returned from (Stage 6), across restarts: the
     * event a scenario awaits, since a duplicate (an echo, a replay) writes no row and notifies nobody.
     */
    internal val meshcorePostsHandled = AtomicInteger()

    /** This boot's MeshCore session, plane and dialer, beside [meshcoreBoard]; null without one. */
    internal var meshcoreSession: MeshcoreSession? = null
        private set
    internal var meshcore: LoraMeshTransport? = null
        private set
    private var meshcoreDialer: FakeMeshcoreDialer? = null

    /** Every boot's dialer, kept across restarts: [meshcoreWritesEver] reads them all. */
    private val meshcoreDialers = CopyOnWriteArrayList<FakeMeshcoreDialer>()

    /**
     * Claim store edits this node's MeshCore consents made (`writeMeshcoreClaim` returned in the plane's `onBoardKey`), over
     * all its boots: what a scenario waits past before it reads what a Ready did to the claim.
     */
    internal val meshcoreClaimWritesEver =
        java.util.concurrent.atomic
            .AtomicInteger()

    /** The MeshCore plane's hooks, as `meshcorePlane` built them: their counters are the dump's `meshcore*` block. */
    internal val meshcoreHooks: MeshcoreHooks get() = checkNotNull(meshcore) { "$name has no MeshCore board" }.kindHooks as MeshcoreHooks

    /** The address this node's MeshCore board is bound under, as the picker would write it. */
    internal val meshcoreAddress: String get() = "MC:$name"

    /** Every fragment id this node's MeshCore plane drew, across restarts, in order: [MeshLab.report] names them. */
    val fragIdsDrawn = CopyOnWriteArrayList<Int>()

    /** The real direct links over the lab's Internet, for a node built with `internet`; else null. Rebuilt by a boot. */
    internal var links: DirectLinks? = null
        private set

    /** The demand that offers this node's links (L-7-7), never started: a scenario runs its [LinkDemand.round]. */
    internal var demand: LinkDemand? = null
        private set

    /** This phone's direct-links switch, as `DirectLinks.enabled` reads it: on unless a scenario turns it off. */
    @Volatile
    var linksOn = true

    /**
     * Whether this phone's links are held off the way low-power mode or a pause holds them (`DirectLinks.enabled` false,
     * its switch still on): an offer to it is answered with nothing, not declined (L-2-6).
     */
    @Volatile
    var linksQuiet = false

    /**
     * Whether this node's mesh is paused ([pauseMesh] until [resumeMesh]): the manager is down in a process that lives on,
     * and the direct links are held off as a pause holds them (`DirectLinks.enabled` false, `DirectLinkWiring`).
     */
    @Volatile
    var meshPaused = false
        private set

    /**
     * Whether this phone's network is metered, as `InternetGate.isMetered` answers its blob exchange and its direct links: a
     * fast-only want then never asks over a direct link, and waits for the tap (ADR 2026-10.js2p, 2026-10.a5yj); and its
     * links' signals carry `m`, so none is made beside a radio (L-7-11). Unmetered unless a scenario says.
     */
    @Volatile
    var metered = false

    /** What this node's direct links logged (`DirectLinks`' log): each attempt's end and each link's. */
    val linkLog = CopyOnWriteArrayList<String>()

    /**
     * Datagrams this node has sent on the lab's Internet to anything but its STUN server ([LabInternet.Phone.sentOut]): a
     * punch's probes, then its link's traffic. 0 for a node off it.
     */
    fun linkDatagramsSent(): Int = internet?.sentOut() ?: 0

    /**
     * The network this node's phone is on now goes dark once it has carried [bytes] more either way, as Wi-Fi does walking
     * out of range ([FakeLinkNet.Phone.darkAfter]); [networkDark] says when it has.
     */
    fun darkenNetworkAfter(bytes: Long) = checkNotNull(internet) { "$name is not on the lab's Internet" }.network.darkAfter(bytes)

    /** Whether the network this node's phone is on now has gone dark ([darkenNetworkAfter]). */
    val networkDark: Boolean get() = internet?.network?.dark == true

    /**
     * This node's phone moves to another network, behind a NAT of [nat] at an address of its own ([LabInternet.Phone.move]):
     * its links' ports stay on the one it left, and its links hear of the new default network as `di/DirectLinkWiring`
     * tells them (`DirectLinks.onRouteChanged`).
     */
    fun switchNetwork(nat: FakeLinkNet.Nat) {
        checkNotNull(internet) { "$name is not on the lab's Internet" }.move(nat)
        links?.onRouteChanged()
    }

    /**
     * How many uses this node's direct-link plane has noted (`DirectLinkTransport.onUse`: a frame or file sent or taken),
     * each counted after the link took it, so a scenario that sees the count move knows the link's idle close moved too.
     */
    val linkUses = AtomicInteger()

    /**
     * Every file this node's direct-link plane accepted to send, as `to kind key` in send order ([LabLinkPlane]) — the
     * link's half of [LabTransport.files], kept across restarts.
     */
    val linkFiles = CopyOnWriteArrayList<String>()

    /**
     * Every frame this node's direct-link plane was handed for a peer it held a link to, as `linkUp to id` in send order
     * ([LabLinkPlane]): counted where it leaves, since the receiver's seen window hides a repeat. `linkUp` is [linkUps] at
     * the send, so a scenario counts a frame's crossings per link-up. The plane's own rule may still drop one.
     */
    val linkFrames = CopyOnWriteArrayList<String>()

    /**
     * The frame id of every presence-key ctl 11 this node's key engine sealed (its `presence keys sealed to … frame <id>,`
     * debug line), in seal order: what tells a key frame among [linkFrames] (`awaitLinkIdledOut`), since the ctl rides a
     * sealed chat frame the plane cannot read.
     */
    val presenceKeyFrames = CopyOnWriteArrayList<String>()

    /** The node id of every custody digest that arrived over this node's direct-link plane, in arrival order. */
    val linkDigestsFrom = CopyOnWriteArrayList<String>()

    /**
     * Every blob ask this node's direct-link plane was handed for a peer it held a link to, as `linkUp to id` ([LabLinkPlane],
     * [linkFrames]' stamp).
     */
    val linkAsksOut = CopyOnWriteArrayList<String>()

    /** Every blob ask this node's direct-link plane handed up toward the router, as `from id`, in hand-up order. */
    val linkAsksIn = CopyOnWriteArrayList<String>()

    /** How many direct links [MeshLab.directLink] has made to this node: the link-up a [linkFrames] line was sent in. */
    val linkUps = AtomicInteger()

    /**
     * How many links this node's direct-link plane has adopted, made by [MeshLab.directLink] or its real links, each
     * counted in the plane's link-up hook, once the plane holds it in place of any old link to that peer: what a wait for a
     * link made again reads, since the plane's neighbour set does not change when one link replaces another.
     */
    val linksAdopted = AtomicInteger()

    /** This node's hand-off of a file its direct-link plane landed to the manager, holdable ([LabFileGate]). */
    val linkFileGate = LabFileGate()

    /** This node's end of a link handshake, holdable with its HELLO out ([LabHelloGate]). */
    val linkHelloGate = LabHelloGate()

    /** What this node's composite logged, kept across restarts: every `file route:` line, the holder's own word on a copy. */
    val routeLog = CopyOnWriteArrayList<String>()

    /** The composite the manager runs on when the node has a board ([lora]) or a link plane ([link]) beside the radio. */
    private var composite: CompositeMeshTransport? = null

    /** Whether the manager runs on [transport] itself, with no composite between: what [LabTransport.ownKeysHanded] needs. */
    internal val radioAlone: Boolean get() = composite == null

    /** This session's composite children over [lora] and [link], their collectors counted; null with no such plane. */
    private var boardPlane: LabBoardPlane? = null
    private var mcPlane: LabBoardPlane? = null // the MeshCore child's, beside [boardPlane]
    private var linkPlane: LabLinkPlane? = null

    // Whether the manager collects every plane's flows yet: the radio's, and each plane beside it, which the composite
    // subscribes on a coroutine of its own ([LabCollectors]).
    private val collecting: Boolean
        get() = transport.collecting && boardPlane?.collecting != false && mcPlane?.collecting != false && linkPlane?.collecting != false

    // The direct-link plane, wired as `di/DirectLinkWiring` wires it: the real lookups over this node's stores, its use and
    // link-ups back to the manager, built late.
    private fun directLinkPlane(scope: CoroutineScope): DirectLinkTransport? =
        if (!directLinks && internet == null) {
            null
        } else {
            DirectLinkTransport(
                selfId = { nodeId },
                linkScope =
                    MeshLinkScope(
                        groups = groups,
                        addressees = { manager.blobAddressees(it) },
                        namedAt = { hash, peer -> manager.blobNamedAt(hash, peer) },
                        ownAvatar = { settings.ownAvatarHash.first() },
                        custody = forwardStore,
                        clock = now,
                    ),
                scope = scope,
                cacheDir = File(dir, "linkrx").apply { mkdirs() },
                partials = partials,
                metrics = metrics,
                now = now,
                onUse = {
                    links?.noteUse(it)
                    linkUses.incrementAndGet()
                },
                onLinkUp = {
                    linksAdopted.incrementAndGet()
                    manager.onDirectLinkUp(it)
                },
                // A walkie's hold, as `di/DirectLinkWiring` decides it: a link only where the radios have no path.
                onHold = { peer -> !manager.talkRadioPath(peer) && links?.raise(peer) == true },
                // Free links beside a radio (L-7-11), as `di/DirectLinkWiring` wires them.
                freeLink = { peer -> links?.freeLinkTo(peer) == true },
                onBulk = { peer, namedAt -> links?.raiseBulk(peer, namedAt) == true },
                bulkMay = { peer -> links?.mayRaiseBulk(peer) == true },
                bulkRaising = { peer -> links?.bulkUnderWay(peer) == true },
            )
        }

    // The real direct links and their demand, for a node on the lab's Internet, wired as `di/DirectLinkWiring` wires them:
    // the peers are the manager's own (who qualifies, the sig lane, the spools' STUN), each up link's stream goes to the link
    // plane, and the demand reads this node's stores and the composite's radios.
    private fun buildLinks(
        scope: CoroutineScope,
        mesh: MeshTransport,
    ) {
        val phone = internet ?: return
        val plane = checkNotNull(link) { "$name: a node on the Internet has a link plane" }
        val built =
            DirectLinks(
                selfId = { nodeId },
                datagrams = phone.datagrams,
                peers = ManagerLinkPeers(),
                enabled = { linksOn && !linksQuiet && !meshPaused },
                scope = scope,
                declining = { !linksOn },
                // This node's network as the scenario sets it ([metered]) — or, beside a radio, the Wi-Fi it is on beside
                // mobile data (L-4-4) — and its radios, as `di/DirectLinkWiring` reads them.
                metered = { beside -> metered || phone.datagrams.metered(beside) },
                radioLinked = mesh::radioLinked,
                clock = now,
                streams = phone.streams,
                onStream = { peer, socket, offerer -> plane.adopt(peer, linkHelloGate.over(socket), offerer) },
                linkBusy = { plane.busy(it) },
                log = { linkLog += it },
            )
        links = built
        // The bulk trigger asks the node's own manager, resolved at each call as [ManagerLinkPeers] is.
        val pending =
            MeshLinkPending(
                messages,
                receipts,
                groups::find,
                stuck = { peer, hash -> manager.attachmentStuck(peer, hash) },
                wantedSince = { _, hash -> manager.attachmentWantedSince(hash) },
                // As `di/DirectLinkWiring` wires it: only a want held for a fast route goes beside a radio (L-7-11).
                fastHeld = { manager.attachmentFastHeld(it) },
            )
        demand =
            LinkDemand(
                pending = { since, until -> pending.between(nodeId, since, until) },
                offer = { peer, why -> built.offer(peer, why = why) },
                up = { built.links.value.keys },
                lastUpAt = built::lastUpAt,
                radioLinked = mesh::radioLinked,
                active = { plane.running },
                scope = scope,
                clock = now,
                log = { linkLog += it },
                prove = { manager.proveStuckOverLinks(it) },
                declinedAt = built::declinedAt,
                meteredAt = built::meteredAt,
                idleSince = built::idleSince,
                yieldLink = { peer -> built.close(peer, LinkSession.EndReason.YIELDED) },
            )
    }

    // [LinkPeers] over this node's manager, resolved at each call: a restart rebuilds the manager under it.
    private inner class ManagerLinkPeers : LinkPeers {
        override suspend fun mayOffer(peerId: String) = manager.mayOfferLink(peerId)

        override suspend fun canSignal(peerId: String) = manager.canSignalLink(peerId)

        override fun queuedAhead(peerId: String) = manager.linkSignalQueued(peerId)

        override fun stunUrls() = manager.stunUrls()

        override suspend fun send(
            peerId: String,
            signal: LinkSignal,
        ) = manager.sendLinkSignal(peerId, signal)
    }

    /**
     * Behind the composite's merge the radio's `emit` returns at the channel, so this boot's radio counts a frame handled,
     * and a digest answered, only once the manager has ([LabTransport.handledDownstream]): its seams report each one of
     * the radio's, by the plane the composite stamped. A restart builds the next transport and sets it again.
     */
    private fun countDrainsDownstream() {
        val radio = transport
        radio.handledDownstream = composite != null
        if (!radio.handledDownstream) return
        manager.onInboundHandled = { frame -> if (frame.kind == radio.kind) radio.frameHandled(frame) }
        manager.onDigestAnswered = { digest -> if (digest.via == radio.kind) radio.digestAnswered() }
    }

    // The composite the manager runs on when a board or a link plane sits beside the radio; null for the radio alone. Each
    // plane goes in with its collectors counted, which the boot waits on ([LabCollectors]); the link plane recorded too
    // ([LabLinkPlane]): its files and frames sent, the digests it took, and its hand-off to the manager through [linkFileGate].
    private fun compositeOver(scope: CoroutineScope): CompositeMeshTransport? =
        if (lora == null && meshcore == null && link == null) {
            null
        } else {
            boardPlane = lora?.let(::LabBoardPlane)
            mcPlane = meshcore?.let(::LabBoardPlane)
            val record = LabLinkRecord(linkFrames, linkDigestsFrom, linkUps::get, linkAsksOut, linkAsksIn)
            linkPlane = link?.let { LabLinkPlane(it, linkFiles, linkFileGate, record) }
            CompositeMeshTransport(listOfNotNull(transport, boardPlane, mcPlane, linkPlane), scope, log = { routeLog += it })
        }

    /**
     * A walkie call's ask for its link to [peer] (`TalkLinks.raise`, docs/VOICE_CALLS.md C-3.11-8): the hold the manager's
     * transport forwards to every plane; true while one holds a link.
     */
    fun holdLink(peer: LabNode): Boolean = (composite ?: transport).holdLink(peer.nodeId)

    /** Whether this node's direct-link plane has framed a link to [peer]. */
    internal fun linkPlaneHolds(peer: LabNode): Boolean = link?.neighbors?.value?.any { it.nodeId == peer.nodeId } == true

    // Every plane's links, read off the planes themselves: the radio's and a direct link plane's (a board holds none).
    private fun planesLinks(): Set<String> =
        transport.neighbors.value
            .mapTo(HashSet()) { it.nodeId }
            .apply { link?.neighbors?.value?.forEach { add(it.nodeId) } }

    /** Set by [MeshLab.leaveRelay] until [MeshLab.rejoinRelay]: a [restart] meanwhile boots with the relay still off. */
    @Volatile
    internal var relayLeft = false

    /** Whether a boot opts this node into its relay, as the relay editor would. */
    private fun optsIntoRelay(): Boolean = (spool != null || publicRelays != null) && spoolOptIn && !relayLeft

    // The home store over this node's settings, with the house relays (ADR 2026-10.8kfx); null without them.
    private val homes: HomeStore? = publicRelays?.let { HomeStore(dataStore) }

    /** This node's home relay host, or null without the house relays. */
    suspend fun home(): String? = homes?.home?.first()

    /** Replaces the directory this node holds, as a read would; the next start settles the home against it. */
    suspend fun putDirectory(entries: List<PublicSpool>) {
        checkNotNull(homes) { "$name has no house relays" }.putDirectory(entries, now())
    }

    /** Everything the LoRa plane logged this boot — `lora tx <label> parts=N` lines are the air oracle. */
    val loraLog = CopyOnWriteArrayList<String>()

    /** Every walkie chunk's plaintext this node's pipeline opened and handed the call layer (§3.11). */
    val talks = CopyOnWriteArrayList<ByteArray>()

    // The talk plaintexts of [talks] a spool cast here, rather than a radio.
    val talksViaRelay = CopyOnWriteArrayList<ByteArray>()

    private fun heardTalk(
        chunk: ByteArray,
        viaRelay: Boolean,
    ) {
        talks += chunk
        if (viaRelay) talksViaRelay += chunk
    }

    /**
     * Every group walkie chunk (`gtalk`) this node's pipeline opened under a member's talk key and handed the call layer,
     * as (speaker, plaintext): whether the call layer then played it is [calls]' `talk`.
     */
    val groupTalksOpened = CopyOnWriteArrayList<Pair<String, ByteArray>>()

    /**
     * The call layer (docs/VOICE_CALLS.md §3), rebuilt by boot() as the debug build's DI builds it, minus the media
     * ([LabCallMedia]), TURN and the Wi-Fi Direct leg. The walkie runs only where [walkieCalls] says so. Its tombstones
     * go to the settings file, so a restart() carries them as a process death does (C-3.4-3).
     */
    lateinit var calls: CallManager
        private set

    /**
     * The group walkie's session (the group mesh call's Phase 1), rebuilt by boot() beside [calls] as the debug build's
     * DI builds it: one call at a time between the two, and a member's chunk tagged for the session reaching [calls]'
     * `talk` under the session's id, naming its speaker.
     */
    lateinit var groupCalls: GroupCallManager
        private set

    /**
     * Every session this node's [groupCalls] left, as its `left` flow said it, across boots: each is added once its LEAVE
     * was sent or refused, so a scenario that waits for it knows the LEAVE is stamped before anything it sends next.
     */
    val groupCallsLeft = CopyOnWriteArrayList<GroupCallLeft>()

    /** The leaves of [groupCallsLeft] whose LEAVE beacon this node sent (`MeshManager.sendGroupCallLeave` said so). */
    val groupLeavesSent = CopyOnWriteArrayList<GroupCallLeft>()

    /** Every beacon the mesh handed this node's call layer, after the call layer took it, across boots. */
    val groupBeaconsHeard = CopyOnWriteArrayList<HeardBeacon>()

    /**
     * Whether this node's call layer runs the walkie (§3.11), every peer taken to run one too and a live call to look
     * possible (C-3.11-3), and whether it holds any network a live call could gather on (C-3.3-8). Off and on by
     * default, so a scenario that sets neither calls as before. Read at each call, so a scenario sets them after boot.
     */
    @Volatile var walkieCalls = false

    @Volatile var networked = true

    /**
     * Every line this boot's call layer logged: `call <id> from <peer>: …` is its decision oracle. Each boot starts a
     * list only its own [calls] writes, so a line here is never the dead process's.
     */
    var callLog: List<String> = emptyList()
        private set
    lateinit var manager: MeshManager
        private set

    /**
     * This node's peer-update coordinator (ADR 2026-11.29m7), rebuilt by boot() as `di/MeshModule` builds it over this
     * boot's manager, with lab-short timings. It announces and takes nothing until a scenario sets [appBuild].
     */
    lateinit var peerUpdates: PeerUpdates
        private set

    /** The build this node runs as a peer update reads it; null (the default) serves and takes nothing. */
    @Volatile var appBuild: LocalBuild? = null

    /**
     * A store fault for the message repository's write units (`blocked_frames`' among them, revision 180): while set,
     * each throws before it writes anything. A scenario sets it around the one write it means to fail.
     */
    @Volatile var failMessageWrites = false

    /**
     * A store fault for the set store's check of whether the set governs a peer (`RatchetSessions.sealsInSet`, the
     * clear-or-sealed check the session-set contract §8 holds on error): while set, it throws. Needs
     * [LabLimits.setReadFaults]; read at each call, so a [restart] keeps it.
     */
    @Volatile var failSetReads = false

    /** This boot's notifier — a relaxed mock, so a scenario can count what the person was shown (`coVerify`). */
    lateinit var notifier: Notifier
        private set
    lateinit var messages: MessageRepository
        private set
    lateinit var groups: GroupRepository
        private set
    lateinit var peers: PeerRepository
    private var commons: CommonsRepository? = null
        private set
    lateinit var metrics: MeshMetrics
        private set
    lateinit var blobs: BlobRepository
        private set

    /** The prefixes of transfers a cut link left this node, rebuilt each boot over one directory as a process is. */
    lateinit var partials: PartialBlobs
        private set
    lateinit var reactionStore: ReactionRepository
        private set
    private lateinit var messageCrypto: MessageCrypto

    /** The composer's picker door, for a picture this node already holds ([forwardImage], ADR 2026-10.mptm). */
    private lateinit var attachments: AttachmentStore

    /** What this node has done for other people's messages — the Your mesh screen's lifetime numbers. */
    lateinit var ledger: ContributionLedger
        private set
    private lateinit var receipts: MessageReceiptRepository
    private lateinit var forwardStore: ForwardRepository

    // Who this node believes holds each frame (the custody-carry-policy contract's §3), rebuilt empty each boot as a
    // process's is: [carrySpread] reads it.
    private lateinit var custodyCarry: CarryLedger
    private var scope: CoroutineScope? = null

    /** The self-certifying id, computed once from the bundle exactly as [Identity.nodeId] does. */
    val nodeId: String = NodeId.fromPublicKeyBundle(identity.publicKeyBundle())

    /** This node's identity file, for a twin built over it. Minted by the [nodeId] read above, so never null. */
    internal fun identityBytes(): ByteArray = checkNotNull(secretBytes) { "$name has no identity" }.copyOf()

    @Suppress("LongMethod") // the DI module's wiring, mirrored in one place on purpose
    internal suspend fun boot() {
        val session = dispatcher(Dispatchers.Default)
        val scope = CoroutineScope(SupervisorJob() + session).also { this.scope = it }
        partials = PartialBlobs(File(dir, "blob-partials"), now = now)
        transport =
            LabTransport(nodeId, File(dir, "rx"), partials, pages, chaos).apply {
                order = custodyGate.order
                advertises = helloCapabilities()
                clock = now
                feedStallMs = limits.feedStallMs
                inboundSlots = limits.inboundSlots
                nodeAir = limits.nodeAirBytesPerSecond?.let(::NodeAir)
                // What "a digest is answered" waits for once rounds go on drain: every answer this node opened, to any
                // lab node, has ended (the custody-carry-policy contract's §2), not only the first round its collector cut.
                answersLive = { answerPeers().any { answering(it) } }
                answersOpen = { answersOpenNow() }
                creditsWaiting = { custodyCreditsWaiting() }
            }
        metrics = MeshMetrics()
        val postQuantumSwitch = newPostQuantumSwitch()
        // The Internet plane is opted into through the same two settings the relay editor writes; the
        // settings file persists, so a restart() dials the same spool again.
        optIntoRelays()
        // The real DataStore-backed settings are the journal, so a restart() proves the totals persist.
        ledger = ContributionLedger(journal = settings, selfId = { nodeId }, clock = now)
        val keys = keyStore.keys()
        messageCrypto = MessageCrypto(keys.hybridPrivate, keys.sigPrivate)
        messages =
            MessageRepository(
                db.messageDao(),
                nearbyMaxMessages = limits.roomMaxMessages,
                roomMaxPerStranger = limits.roomMaxPerStranger,
                maxPerPendingThread = limits.maxPerPendingThread,
                // As the app wires it: a delete and the owed re-answers it drops share one write (revision 69 §4).
                writeTransaction = { block ->
                    check(!failMessageWrites) { "a store fault" }
                    db.withWriteTransaction { block() }
                },
                blockedPerEntry = limits.blockedPerEntry,
            )
        commons = if (withCommons) CommonsRepository(db.commonsDao(), messages, db) else null
        val reactions = ReactionRepository(db.reactionDao(), db).also { reactionStore = it }
        receipts = MessageReceiptRepository(db.messageReceiptDao(), messages, db)
        blobs =
            BlobRepository(
                db.blobDao(),
                db.messageDao(),
                db.peerDao(),
                settings,
                db.blobVerdictDao(),
                db.groupDao(),
                db.forwardDao(),
                db,
                db.savedFileDao(),
                db.attachmentHolderDao(),
            )
        val groupRatchetStore = GroupRatchetRepository(db.groupRatchetDao())
        val groupRoots = GroupRootRepository(db.groupRootDao())
        groups = GroupRepository(db.groupDao(), messages, db, groupRatchetStore, groupRoots)
        // The name-clash fade, as the DI module wires it (ADR 2026-10.k8ge), on this node's clock. One tick, not the
        // hourly one: a scenario reads a directory afresh after moving the clock, and each read judges the window then.
        val fade =
            LabelFade(
                anchors = LabelAnchors.from(messages, groups, settings, identity, scope),
                clock = now,
                ticks = flowOf(Unit),
                transact = { block -> db.withWriteTransaction { block() } },
            )
        peers = PeerRepository(db.peerDao(), settings, identity, fade = fade)
        // One carry ledger per node, as `di/MeshModule` wires one per process: the store's row cap reads it, the manager's
        // custody sync writes it. In memory, so a restart starts it empty.
        val carryLedger = CarryLedger(metrics = metrics)
        custodyCarry = carryLedger
        forwardStore =
            ForwardRepository(
                db.forwardDao(),
                StoreDigest(clock = now),
                db,
                ttlMs = limits.custodyTtlMs,
                broadcastTtlMs = limits.custodyBroadcastTtlMs,
                maxRows = limits.custodyMaxRows,
                maxPerSender = limits.custodyMaxPerSender,
                maxPerGroup = limits.custodyMaxPerGroup,
                maxBroadcast = limits.custodyMaxBroadcast,
                maxSignedBytes = limits.custodyMaxSignedBytes,
                maxProfileSignedBytes = limits.custodyMaxProfileSignedBytes,
                metrics = metrics,
                carry = custodyReader(carryLedger, zeroSpread = limits.custodyZeroSpread),
            )
        // The leaves with a hardware or UI side. Text allowed unless [flaggedText], every picture unless [picturesExplicit],
        // notifications swallowed. (A relaxed ImageModerator mock hands back a mocked verdict whose `flagged`
        // reads false by accident; the explicit answer is what the tflite model would say about a picture it does
        // not mind.)
        val textModerator = mockk<ScopedTextModerator> { coEvery { classify(any(), any()) } answers { textVerdict(firstArg()) } }
        val pictures =
            mockk<ImageModerator> {
                coEvery { classify(any()) } answers
                    { if (picturesExplicit) EXPLICIT else ImageVerdict.ALLOWED }
            }
        val imageScreening = ImageScreeningService(pictures, db.blobVerdictDao(), textModerator)
        val blobStore = MeshBlobStore(blobs, messages, imageScreening, File(dir, "blobtx"))
        attachments = AttachmentStore(context, blobs, imageScreening, AttachmentIdentities(messages, blobs))
        val notifier = mockk<Notifier>(relaxed = true)
        this.notifier = notifier
        bootMocks.addAll(listOf(textModerator, pictures, notifier))
        // THE ratchet lock + the transaction that encloses it, shared by both session services (di/MeshModule).
        val ratchetMutex = Mutex()
        val transactor =
            object : SessionTransactor {
                override suspend fun <T> transact(block: suspend () -> T): T =
                    db.withWriteTransaction { block() }.also { result -> onRatchetSection?.invoke(result, currentCoroutineContext()) }
            }
        // The LoRa child is built the way `di/MeshModule` builds it — the real transport over the fake air, its compact-DM
        // seams bound to the real pair seal and, late, to this node's manager (ADR 2026-10.x9fa) — and composed with the
        // radio through the real composite, so the fast-plane dispatch is the production one. The board comes up
        // provisioned, Knit on slot 1 as ADR 045 leaves it (a compact DM never goes from slot 0), with the plane switched on
        // so the profile names it, and reports itself bound so the profile carries its node number.
        lora = air?.let { boardOn(it, scope) }
        meshcore = meshcoreOn(scope)
        meshcoreForgetter = null
        link = directLinkPlane(scope)
        composite = compositeOver(scope)
        val meshTransport: MeshTransport = composite ?: transport
        manager =
            MeshManager(
                transport = meshTransport,
                messages = messages,
                receipts = receipts,
                groups = groups,
                reactions = reactions,
                pins = PinRepository(db.pinDao(), db),
                peers = peers,
                metPeers = MetPeerRepository(db.metPeerDao(), db),
                identity = identity,
                settings = settings,
                blobs = blobs,
                imageScreening = imageScreening,
                blobStore = blobStore,
                partials = partials,
                forwardStore = custodyGate.over(forwardStore),
                notifier = notifier,
                textModeration = textModerator,
                messageCrypto = messageCrypto,
                ratchet = newRatchet(ratchetMutex, transactor),
                groupRatchet = GroupRatchetSessions(store = groupRatchetStore, mutex = ratchetMutex, transact = transactor),
                groupRoots = groupRoots,
                scope = scope,
                metrics = metrics,
                ledger = ledger,
                db = db,
                carryLedger = carryLedger,
                clock = now,
                tickDebounceMs = MeshLab.TICK_DEBOUNCE_MS,
                rideHoldMs = limits.rideHoldMs,
                dmAckHoldMs = limits.dmAckHoldMs,
                readLinkedDeadlineMs = limits.readLinkedDeadlineMs,
                readAbsentBaseMs = limits.readAbsentBaseMs,
                readBudget = limits.readBudget,
                readQuickDelayMs = limits.readQuickDelayMs,
                spoolTickMs = limits.spoolTickMs,
                spoolAttachmentRetryMs = limits.spoolAttachmentRetryMs,
                firstAskGraceMs = limits.firstAskGraceMs,
                carrierBlobBudgetBytes = limits.carrierBlobBudgetBytes,
                proofWaitMs = limits.proofWaitMs,
                reofferIntervalMs = limits.reofferIntervalMs,
                custodyPace = limits.custodyPace,
                custodyReofferBackoff = limits.custodyReofferBackoff,
                reopenedMax = limits.reopenedMax,
                seenMax = limits.seenMax,
                blobHolderQuery =
                    BlobExchange.HolderQuery(
                        enabled = limits.blobQuery,
                        waitMs = limits.queryWaitMs,
                        fetchingRecheckMs = limits.fetchingRecheckMs,
                    ),
                blobPullBudgets = limits.pullBudgets,
                sessionDispatcher = session,
                ingressBudget = IngressBudget(burst = limits.ingressBurst, perMinute = limits.ingressPerMinute, clock = now),
                // Tagged with the node, so a scenario can hold this node's pushes at the relay ([holdRelayPushes]).
                spoolDialer = spool?.dialerFor(name) ?: publicRelays?.dialer,
                commons = commons,
                homes = homes,
                ticketKeys = freeKeys,
                ticketIssuer = freeIssuer,
                freeKeys = freeKeys,
                accountIssuer = freeIssuer,
                badgeJournal = badges,
                meshcoreClaims = meshcoreClaims,
                badgePins = listOf(BadgeKeys.RFC8032_TEST1),
                onCallSignal = { sender, payload, sentAt -> calls.onSignal(sender, payload, sentAt) },
                onAppUpdateSignal = { sender, payload, fromOwnLink -> peerUpdates.onSignal(sender, payload, fromOwnLink) },
                // As di/MeshModule wires it: the call layer takes every opened chunk, and the lab keeps its plaintext.
                onCallTalk = { sender, chunk, sentAt, frameBytes, viaRelay ->
                    heardTalk(chunk, viaRelay)
                    calls.onTalk(sender, chunk, sentAt, frameBytes, viaRelay)
                },
                // The group walkie's three seams, as di/MeshModule wires them where `GROUP_WALKIE_WIRED`: every beacon to the
                // group call layer (an offer, a here's key, a leave), the key a chunk opens with, and each opened chunk to the
                // call layer.
                groupWalkieWired = true,
                groupCastsWired = groupCasts,
                groupTalkWanted = { groupId, sender -> groupCalls.hearsFrom(groupId, sender) },
                onGroupBeacon = { sender, groupId, beacon, stamp, cast ->
                    val took = groupCalls.onBeacon(sender, groupId, beacon, stamp, cast)
                    groupBeaconsHeard += HeardBeacon(sender, groupId, beacon.sid, beacon.phase, beacon.kid)
                    took
                },
                // A member's own committed rejoin, as di/MeshModule hands it: the call layer opens its pairwise window.
                onGroupRejoin = { groupId, member, floored -> groupCalls.onRejoin(groupId, member, floored) },
                groupTalkKey = { sender, kid -> groupCalls.talkKey(sender, kid) },
                onGroupCallTalk = { sender, kid, chunk, sentAt, frameBytes, viaRelay ->
                    groupTalksOpened += sender to chunk
                    calls.onGroupTalk(sender, kid, chunk, sentAt, frameBytes, viaRelay)
                },
                // A node on the lab's Internet takes links as `di/DirectLinkWiring` wires them: the bit in its profile, and
                // each opened signal handed to its links, resolved late.
                onLinkSignal = { sender, signal, sentAt, viaRadio -> links?.onSignal(sender, signal, sentAt, viaRadio) },
                extraCapabilities = profileCapabilities(),
                withheldCapabilities = withheldCapabilities(),
                postQuantum = postQuantumSwitch,
                // The presence key's engine, as the DI module wires it (ADR 2026-11.xp6d): the direct contacts over this node's
                // stores, the commons store always bound as Koin binds it, a short link-up wait, and the B3 clock seam.
                directContacts =
                    DirectContacts(
                        settings,
                        peers,
                        messages,
                        commons ?: CommonsRepository(db.commonsDao(), messages, db),
                        identity,
                    ).also { directContacts = it },
                presenceKeyClock = { now() + presenceSkewMs },
                sendsPresenceKeys = limits.sendsPresenceKeys,
                presenceLinkUpDelayMs = { limits.presenceLinkUpDelayMs },
                // The engine's decision lines in every failure report (`MeshLab.report` reads warnings): ids and steps only.
                presenceDebugLog = ::onPresenceDebug,
                blobMetered = { metered },
                // The MeshCore room's outbound half and its ended posts (Stage 6), as `di/MeshModule` wires them.
                meshcorePublicChannel = ::postToOwnMeshcore,
                meshcorePostsEnded = meshcorePostsEnded(),
                // A lost database key's mark (the session-set contract §3, revision 176), kept across boots: [loseDatabaseKey].
                databaseLoss = databaseLoss,
            )
        countDrainsDownstream()
        downgradeOnLabClock()
        buildLinks(scope, meshTransport)
        bindBoard()
        val callLines = CopyOnWriteArrayList<String>().also { callLog = it }
        groupCalls = groupCallsOver(callLines)
        sendLeavesOf(groupCalls, scope)
        calls =
            CallManager(
                signals = CallSignals { peerId, payload -> manager.sendCallSignal(peerId, payload) },
                turn =
                    object : TurnSource {
                        override suspend fun turnServers(peerId: String): List<TurnServer> = emptyList()

                        override fun stunUrls(): List<String> = emptyList()
                    },
                media = LabCallMedia(),
                scope = scope,
                selfId = { nodeId },
                clock = now,
                log = { callLines += it },
                walkie =
                    object : CallWalkie {
                        override val enabled: Boolean get() = walkieCalls

                        override suspend fun capable(peerId: String) = true

                        override suspend fun liveLikely(peerId: String) = true
                    },
                tombs = CallTombStore(dataStore),
                networked = { networked },
                busyElsewhere = { groupCalls.state.value != null },
                groupAdmit = { sender, kid, tag, b, q, sentAt -> groupCalls.admit(sender, kid, tag, b, q, sentAt) },
            )
        peerUpdates = peerUpdatesOver(scope)
        peerUpdates.start()
        manager.start()
        // The session's collectors subscribe asynchronously; a frame sent before that is emitted into nobody.
        // The startup seed of our own profile into custody is asynchronous too, and the lab has no cue plane:
        // a custody row that lands after a link's first digest exchange is not offered again until the 60 s
        // re-offer, so a scenario that links straight after boot would sometimes leave one node's seed
        // unconverged inside the oracle's window. Wait for the seed, so every link starts from a settled store.
        withContext(Dispatchers.Default) {
            withTimeout(MeshLab.AWAIT_MS) {
                while (!collecting) delay(1)
                transport.joinPages()
                while (custodyIds().none { it.startsWith("profile-$nodeId-") }) delay(1)
            }
        }
        awaitMeshcoreReady()
    }

    /** With [LabLimits.downgradeOnLabClock], points this boot's pipeline's downgrade clock at [now], before the start. */
    private fun downgradeOnLabClock() {
        if (limits.downgradeOnLabClock) DOWNGRADE_CLOCK_FIELD.set(PIPELINE_FIELD.get(manager), now)
    }

    /**
     * Each session [calls] leaves sends its LEAVE as the app's scope does (`GroupCallUpkeep`, from `GroupCallManager.left`):
     * subscribed before anything can leave, so no event is emitted into nobody. A send that throws costs that LEAVE alone,
     * as the upkeep's does, and the leave is still counted, so a scenario waiting on it wakes.
     */
    private fun sendLeavesOf(
        calls: GroupCallManager,
        scope: CoroutineScope,
    ) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            calls.left.collect { left ->
                try {
                    val sent =
                        left.sendLeave &&
                            runCatching { manager.sendGroupCallLeave(left.groupId, left.sid, left.kid, calls.castAsk()) }
                                .onFailure { if (it is CancellationException) throw it }
                                .getOrDefault(false)
                    if (sent) groupLeavesSent += left
                } finally {
                    groupCallsLeft += left
                }
            }
        }
    }

    /** This boot's group walkie, as `di/CallWiring` builds it: busy while [calls] holds a call that has not ended. */
    private fun groupCallsOver(log: MutableList<String>): GroupCallManager =
        GroupCallManager(
            enabled = true,
            busyElsewhere = {
                calls.state.value
                    ?.phase
                    .let { it != null && it != CallPhase.Ended }
            },
            clock = now,
            log = { log += it },
        )

    /** This boot's peer-update coordinator over its manager, as `di/MeshModule` builds it, with lab-short timings. */
    private fun peerUpdatesOver(scope: CoroutineScope): PeerUpdates =
        PeerUpdates(
            local = { appBuild },
            signals = manager,
            neighbors =
                manager.neighbors
                    .map { near -> near.mapTo(HashSet()) { peer -> peer.nodeId } }
                    .stateIn(scope, SharingStarted.Eagerly, emptySet()),
            candidate = { manager.mayAnnounceUpdateTo(it) },
            scope = scope,
            sdkInt = LAB_SDK,
            clock = now,
            timings = LAB_UPDATE_TIMINGS,
            blocked = settings.blockedNodeIds,
        )

    /**
     * This node's LoRa plane over [air], built as `di/MeshModule` builds it: the board provisioned with Knit on
     * [MeshLab.KNIT_SLOT], the compact-DM seams bound to a fresh pair seal ([boardSeal]) and, late, to this boot's manager
     * (ADR 2026-10.x9fa).
     */
    private suspend fun boardOn(
        air: FakeMeshtasticAir,
        scope: CoroutineScope,
    ): LoraMeshTransport {
        // The plane switched on, so the profile names the board this boot binds and claims the compact door.
        settings.setLoraEnabled(true)
        val seal = LoraDirectSeal(ownDhPrivate = keyStore::dhIdentityPrivate, clock = now).also { boardSeal = it }
        return LoraMeshTransport(
            selfId = { nodeId },
            link = FakeMeshtasticLink(loraNodeNum(), air, scope = scope, provisionedSlot = MeshLab.KNIT_SLOT).also { boardLink = it },
            config = MutableStateFlow(LoraConfig("AA:$name", MeshLab.KNIT_SLOT)),
            crypto = seal,
            inbox = { manager.deliverLoraDirect(it) },
            source =
                object : LoraDirectSource {
                    // The plane's own budget, passed through: required since Stage 5c-1 (ADR 2026-11.gsqu).
                    override suspend fun unackedTo(
                        peerId: String,
                        limit: Int,
                        untakenOnly: Boolean,
                        maxBytes: Int,
                    ): List<DirectDm> = manager.loraDirectSource().unackedTo(peerId, limit, untakenOnly, maxBytes)

                    override suspend fun isUnacked(frameId: String): Boolean = manager.loraDirectSource().isUnacked(frameId)
                },
            boardMap = flow { emitAll(manager.loraBoardMap()) },
            onBoardBound = { settings.setLoraBoard(it.nodeNum.toLong(), it.key) },
            onPublicPost = { manager.onPublicPostHeard(it) },
            // As the MeshCore plane and `di/LoraWiring` wire them, so the ride-only ✓✓ runs end to end on this air too.
            onRadioReached = { frameId, peerId, late -> manager.onLoraRadioReached(frameId, peerId, late) },
            onBoardAcked = { frameId, peerId -> manager.onLoraBoardAcked(frameId, peerId) },
            onDirectUndelivered = { frameId, peerId -> manager.onLoraDirectUndelivered(frameId, peerId) },
            scope = scope,
            metrics = metrics,
            clock = now,
            wallClock = now,
            log = { loraLog += it },
            // No inter-packet gap: the scenario's clock is the wall clock.
            pace = LoraPacePolicy(minGapMs = 0),
            lingerSweepMs = limits.loraLingerSweepMs,
        )
    }

    /**
     * This node's MeshCore plane over [air], built as `di/MeshModule` and `di/LoraWiring` build the MeshCore child (ADR
     * 2026-11.gsqu's Stage 5c-2b amendment): the session dialling this node's board, `meshcorePlane`'s hooks, and the
     * transport at **its own pace** (MeshCore's `LoraAirtime`, gap 0 — never the Meshtastic lab's injected one); the
     * board's key reaching the claim store through `bindingAddress` and `MeshcoreClaimStore.setBoardKey` under the hooks'
     * claim lock (`MeshcoreClaimEdits`), the setup records under SQLCipher, the pinned author check, the author ids and the
     * plane state as production wires them. The board is bound as the picker binds one ([meshcoreAddress]).
     *
     * **Three clocks.** The session's `now` is monotonic (`System.nanoTime`, as production's `elapsedRealtime`), so a
     * `lab.clock.advance` never ends its `ElapsedWait`s — a jump would otherwise time out every wait in flight, barrier and
     * reconnect. The plane, the hooks and the session's `wallClock` are this node's [LabClock], so a scenario can jump past
     * the re-probe gap, the fragment window or a hold. The board's uptime is the lab's calendar ([MeshLab.meshcoreAir]), so
     * `wallClock − uptime`, the duty law's boot date, stays put across a jump.
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod") // one plane's DI wiring, mirrored in one place on purpose
    private suspend fun meshcoreOn(scope: CoroutineScope): LoraMeshTransport? {
        val air = meshcoreAir ?: return null
        settings.setLoraEnabled(true)
        if (settings.meshcoreDeviceAddress.first() != meshcoreAddress) settings.bindBoard(BoardKind.MESHCORE, meshcoreAddress, name)
        readsMeshcoreDms = true
        val board =
            meshcoreBoard ?: air
                .snapshot {
                    air.confined {
                        air.board(name).also {
                            // A channel air sets its own preset; the quick air has no airtime, so its boards report the lab's.
                            if (air.channel == null) {
                                it.sf = MeshLab.LAB_SF
                                it.bwHz = MeshLab.LAB_BW_HZ.toLong()
                                it.cr = LAB_CR
                            }
                        }
                    }
                }.also { meshcoreBoard = it }
        val dialer =
            FakeMeshcoreDialer(board).also {
                meshcoreDialer = it
                meshcoreDialers += it
            }
        val session =
            MeshcoreSession(
                dialer = SerialDialer(dialer, air),
                scope = scope,
                backoff =
                    limits.meshcoreBackoffMs?.let { BackoffConfig(baseMs = it, maxMs = MESHCORE_BACKOFF_MAX_MS) } ?: BackoffConfig(
                        baseMs = MESHCORE_FIELD_BACKOFF_MS,
                        maxMs = MESHCORE_BACKOFF_MAX_MS,
                    ),
                now = { System.nanoTime() / NANOS_PER_MS },
                wallClock = now,
                log = { loraLog += "session: $it" },
                records = MeshcoreSetupStore(db.meshcoreSetupDao()),
                // What the board binds its key to (Stage 5d), as `di/MeshModule` wires `Identity.nodeId`.
                ownNode = { nodeId },
            ).also { meshcoreSession = it }
        val seal = LoraDirectSeal(ownDhPrivate = keyStore::dhIdentityPrivate, clock = now).also { meshcoreSeal = it }
        lateinit var plane: LoraMeshTransport
        plane =
            LoraMeshTransport(
                selfId = { nodeId },
                plane =
                    meshcorePlane(
                        session = session,
                        scope = scope,
                        clock = now,
                        log = { loraLog += it },
                        wallClock = now,
                        onBoardKey = { key, sig, dialled ->
                            bindingAddress(dialled, plane.configuredAddress)?.let {
                                writeMeshcoreClaim(meshcoreClaims, { nodeId }, key, sig, dialled = it)
                                meshcoreClaimWritesEver.incrementAndGet()
                            }
                        },
                        // The MeshCore room's inbound half (Stage 6), as `di/MeshModule` wires it; counted once the pipeline
                        // returns, so a scenario awaits the delivery itself — a duplicate writes nothing to wait on.
                        onPublicPost = { post ->
                            // Read for the board's name as its face carries it now, as `di/MeshModule` reads it: a mention of
                            // it, and a reaction under it (ours, ADR 2026-11.gsqu's 2026-11-21 amendment).
                            manager.onMeshcorePostHeard(meshcoreHeard(post, meshcoreHandle()))
                            meshcorePostsHandled.incrementAndGet()
                        },
                    ),
                config =
                    combine(
                        settings.loraEnabled,
                        settings.meshcoreDeviceAddress,
                        settings.loraDmEnabled,
                        settings.meshcoreRoomEnabled,
                    ) { on, addr, dms, room ->
                        if (on && addr != null) LoraConfig(addr, MeshcoreHooks.NO_CONFIGURED_SLOT, dms, room) else null
                    },
                crypto = seal,
                inbox = { manager.deliverLoraDirect(it) },
                source =
                    object : LoraDirectSource {
                        override suspend fun unackedTo(
                            peerId: String,
                            limit: Int,
                            untakenOnly: Boolean,
                            maxBytes: Int,
                        ): List<DirectDm> = manager.loraDirectSource().unackedTo(peerId, limit, untakenOnly, maxBytes)

                        override suspend fun isUnacked(frameId: String): Boolean = manager.loraDirectSource().isUnacked(frameId)
                    },
                boardMap = meshcoreBoardHolders(flow { emitAll(manager.meshcoreBoardMap()) }),
                onRadioReached = { frameId, peerId, late -> manager.onLoraRadioReached(frameId, peerId, late) },
                onBoardAcked = { frameId, peerId -> manager.onLoraBoardAcked(frameId, peerId) },
                onDirectUndelivered = { frameId, peerId -> manager.onLoraDirectUndelivered(frameId, peerId) },
                scope = scope,
                metrics = metrics,
                state = LoraPlaneStateStore(settings, BoardKind.MESHCORE),
                clock = now,
                wallClock = now,
                log = { loraLog += it },
                lingerSweepMs = limits.loraLingerSweepMs,
                authorCheck = pinnedAuthorCheck { peers },
                authorIds = flow { emitAll(loraAuthorIds(peers.observePeers(), directContacts.observe())) },
                fragIds = { (meshcoreFragIds ?: ::secureFragId)().also { fragIdsDrawn += it } },
            )
        return plane
    }

    /**
     * The MeshCore room's outbound half (Stage 6), as `di/MeshModule` wires it: this node's own MeshCore plane, and only
     * while a MeshCore board is the bound one ([postToMeshcorePublic]).
     */
    private suspend fun postToOwnMeshcore(
        body: String,
        consented: MeshcoreHandle?,
    ): PublicChannelAnswer =
        postToMeshcorePublic(settings.boundBoardKind.first(), meshcore?.let { plane -> plane::postPublic }, body, consented)

    /** What became of the MeshCore room's queued posts (Stage 6): this boot's plane's ends by row id, or none without one. */
    private fun meshcorePostsEnded(): Flow<PublicPostEnd> = meshcore?.let { meshcorePostEnds(it.publicPostsEnded) } ?: emptyFlow()

    /** This boot's pair seal beside [meshcore]; null without a MeshCore board. */
    private var meshcoreSeal: LoraDirectSeal? = null

    /**
     * A MeshCore boot is done when the board is the user's (ADR 2026-11.gsqu's Stage 5c-2b amendment): its session Ready,
     * its setup record consenting — on the first boot through the real setup, as the user's tap runs it
     * (`provisionKnitChannel(Setup)` → the session's own transaction, its record and its signed consent) — the claim store
     * holding the board's key under its address with the board's bind of this node's id (Stage 5d: a key without one claims
     * nothing), and the sealed claim minted for it. The claim is sealed-only, so the cleartext profile [boot] waited for does
     * not move for it; a restart mints nothing.
     */
    private suspend fun awaitMeshcoreReady() {
        val session = meshcoreSession ?: return
        val plane = checkNotNull(meshcore)
        val key = b64(checkNotNull(meshcoreBoard).key)
        var stage = "Ready"
        val done =
            withContext(Dispatchers.Default) {
                withTimeoutOrNull(MeshLab.AWAIT_MS) {
                    while (session.state.value !is BoardState.Ready) delay(MeshLab.POLL_MS)
                    // The consent is resolved inside the handshake, before the Ready is published.
                    if (session.consent.value?.granted != true) {
                        stage = "setup"
                        val result = plane.provisionKnitChannel(ProvisionMode.Setup, null)
                        check(result is ProvisionResult.Provisioned) { "$name's MeshCore setup failed: $result" }
                    }
                    stage = "consent"
                    while (session.consent.value?.granted != true) delay(MeshLab.POLL_MS)
                    stage = "claim"
                    while (!claimsBoard(key)) delay(MeshLab.POLL_MS)
                    stage = "mint"
                    while (meshcoreClaims.sealedVersion.first() == 0L) delay(MeshLab.POLL_MS)
                }
            } != null
        check(done) { "$name's MeshCore board never got to $stage: ${session.state.value}\n  ${loraLog.takeLast(MeshLab.WINDOW_LORA)}" }
    }

    /**
     * The radio screen's Forget (ADR 2026-11.gsqu's Stage 7 amendment), wired as `di/LoraWiring.meshcoreForget` wires the app's:
     * this boot's scope as the application's, this node's settings, and this boot's MeshCore hooks.
     */
    internal suspend fun forgetMeshcore(anyway: Boolean = false): MeshcoreForgetResult {
        val forget =
            meshcoreForgetter ?: meshcoreForget(
                scope = checkNotNull(scope) { "$name is not booted" },
                settings = settings,
                hooks = { meshcoreHooks },
                log = { loraLog += it },
            ).also { meshcoreForgetter = it }
        return forget.forget(anyway)
    }

    /** This boot's Forget, one per boot as production keeps one `single`: built on first use, dropped by [boot]. */
    private var meshcoreForgetter: MeshcoreForget? = null

    /** Whether the claim store holds [key] with a bind that verifies over this node's id: what our sealed profile claims. */
    private suspend fun claimsBoard(key: String): Boolean {
        val board = meshcoreClaims.board.first()
        return board.key == key && board.sig?.let { MeshcoreBind.verifies(nodeId, key, it) } == true
    }

    /**
     * Back from a board that went away (powered off, its link lost): its session Ready again on the record's consent, and
     * every contact taught with its route read once more — the Ready's listing. What a scenario waits on before this node's
     * board can carry anything.
     */
    internal suspend fun awaitMeshcoreBack() {
        awaitMeshcoreReady()
        awaitMeshcoreTaught()
    }

    /** Every command this node's session wrote its board this boot, on the air's serial context: the session's oracle. */
    internal suspend fun meshcoreWrites(): List<ByteArray> {
        val dialer = meshcoreDialer ?: return emptyList()
        return checkNotNull(meshcoreAir).snapshot { dialer.channels.flatMap { ch -> ch.writes.map { it.copyOf() } } }
    }

    /** Every command this node's sessions wrote its board over all its boots: a "never written" oracle across a restart. */
    internal suspend fun meshcoreWritesEver(): List<ByteArray> {
        val dialers = meshcoreDialers.toList()
        return checkNotNull(meshcoreAir).snapshot { dialers.flatMap { d -> d.channels.flatMap { ch -> ch.writes.map { it.copyOf() } } } }
    }

    /** Every frame code this boot's board handed its session, in order (a diagnostic). */
    internal suspend fun meshcoreDelivered(): List<Int> {
        val dialer = meshcoreDialer ?: return emptyList()
        return checkNotNull(meshcoreAir).snapshot { dialer.channels.flatMap { it.delivered } }
    }

    /** The command codes this node's board answered over its life, whoever wrote them: the board's oracle. */
    internal suspend fun meshcoreCommands(): List<Int> {
        val board = meshcoreBoard ?: return emptyList()
        return checkNotNull(meshcoreAir).snapshot { board.commands.toList() }
    }

    /** Where [peer]'s key stands on its way to this node's board, for a failed [MeshLab.awaitTaught]: counts, never a key. */
    internal suspend fun meshcoreTeachState(peer: LabNode): String {
        val key = peer.meshcoreBoard?.key ?: return "no board"
        val c = meshcoreHooks.counters
        return "row keyed=${peers.find(peer.nodeId)?.meshcoreKey != null}, in board map=${manager.meshcoreBoardMap().first().containsKey(
            peer.nodeId,
        )}, contact=${checkNotNull(meshcoreAir).snapshot { meshcoreBoard?.contact(key) != null }}, " +
            "routed=${meshcoreSession?.taughtAndRouted(key)}, consent=${meshcoreSession?.consent?.value}, " +
            "wanted=${c.keysWanted} skipped=${c.keysSkipped} written=${c.teachWritten} refused=${c.teachRefused}, " +
            "lora: ${loraLog.takeLast(MeshLab.WINDOW_LORA)}"
    }

    /**
     * Whether this boot's MeshCore plane would take a compact DM to [peerId] now and read their room posts: its board map
     * holds them direct, its author ids resolve them, and the pair seal's index holds them — each kept by a collector of its
     * own, which a restart rebuilds after the session is Ready (the 5c-2b sweep's finds: a DM sent in that window went
     * unsealed, `lora direct unsealed`; a post, `lora elided unverified: candidates=0`).
     */
    internal fun meshcoreReadyFor(peerId: String): Boolean =
        meshcore?.let { it.boardHolderOf(peerId)?.direct == true && it.resolvesAuthor(peerId) } == true &&
            meshcoreSeal?.knows(peerId) == true

    /** Whether [peer] is in this node's direct contacts as the stores hold them now (`DirectContacts`). */
    internal suspend fun isDirectContact(peer: LabNode): Boolean = peer.nodeId in directContacts.read()

    /**
     * Whether [key] is a contact on this node's MeshCore board, read on the air's serial context, and its session holds it
     * taught with its route read on this connection ([MeshcoreSession.taughtAndRouted]).
     */
    internal suspend fun meshcoreTaught(key: ByteArray): Boolean {
        val board = meshcoreBoard ?: return false
        val session = meshcoreSession ?: return false
        return checkNotNull(meshcoreAir).snapshot { board.contact(key) != null } && session.taughtAndRouted(key)
    }

    /**
     * Every MeshCore key this node's board map holds, taught and its route read: a restart's [awaitTaught][MeshLab.awaitTaught]
     * for each.
     */
    private suspend fun awaitMeshcoreTaught() {
        if (meshcoreSession == null) return
        val holders = manager.meshcoreBoardMap().first().mapValues { b64d(it.value.key) }
        val ok =
            withContext(Dispatchers.Default) {
                withTimeoutOrNull(MeshLab.AWAIT_MS) {
                    while (!holders.all { (peer, key) -> meshcoreTaught(key) && meshcoreReadyFor(peer) }) delay(MeshLab.POLL_MS)
                }
            } != null
        check(ok) { "$name's board never held its ${holders.size} contacts taught, pinned and sealable after the restart" }
    }

    /**
     * Takes this node's MeshCore board out of the phone's Bluetooth range ([out]) or back into it: while out every dial
     * fails at once, and the board stays powered — its uptime, counters and offline queue running on, so nothing about it
     * reads as a reboot to the duty law. Call it on the air's serial context ([meshcoreEdit]); dropping the open link is
     * the caller's (a write that fails, as a link lost under it does).
     */
    internal fun meshcoreOutOfRange(out: Boolean) {
        checkNotNull(meshcoreDialer) { "$name has no MeshCore board" }.dialResult =
            if (out) ({ NusDialResult.Failed(GATT_ERROR, "out of range") }) else null
    }

    /**
     * Closes this boot's NUS channels on the air's serial context, after refusing any redial: a dying session can then pop
     * nothing off the board (the firmware answers every interface, and a `SYNC_NEXT_MESSAGE` pops what it answers).
     */
    private fun closeMeshcoreLink() {
        val dialer = meshcoreDialer ?: return
        dialer.dialResult = { NusDialResult.Failed(GATT_ERROR, "connect") }
        runBlocking { checkNotNull(meshcoreAir).snapshot { dialer.channels.forEach { it.close() } } }
    }

    /**
     * This node drives the MeshCore board whose private seed is [seed] (ADR 2026-11.gsqu, Stage 4 and 5d), or none when null:
     * the board's key, and its bind of this node's id signed as the board signs it ([MeshcoreBindFixture]), written as the
     * session's consent writes them, the plane and its DM switch on, and — from this boot on — a build that reads a MeshCore
     * DM. No board is modelled on the air: what this changes is what the node's sealed profile claims. Never on a node with
     * a MeshCore board ([meshcoreOn]): its key comes through the plane's own claim path.
     */
    suspend fun driveMeshcoreBoard(seed: ByteArray?) {
        check(meshcoreAir == null) { "$name has a MeshCore board: its claim is the plane's" }
        settings.setLoraEnabled(true)
        meshcoreClaims.setBoardKey(seed?.let { b64(MeshcoreBindFixture.keyOf(it)) }, seed?.let { MeshcoreBindFixture.sig(nodeId, it) })
        if (!readsMeshcoreDms) {
            readsMeshcoreDms = true
            manager.bindMeshcoreDirect()
        }
    }

    /** This boot's pair seal, beside [lora]; null without a board. */
    private var boardSeal: LoraDirectSeal? = null

    /**
     * Binds the manager to this boot's board and seal, as `di/MeshModule` does on a build with the plane; nothing without one.
     * And the MeshCore seam on a node that reads MeshCore DMs ([readsMeshcoreDms]), board or none.
     */
    private fun bindBoard() {
        if (readsMeshcoreDms) manager.bindMeshcoreDirect()
        meshcore?.let { plane ->
            // `LoraDirectRouter` as `di/MeshModule` binds it: the bound kind's sink, here MeshCore's.
            val router = LoraDirectRouter(mapOf(BoardKind.MESHCORE to { plane }), boundKind = { settings.boundBoardKind.first() })
            manager.bindLoraDirect(sinkFor = router::sinkFor, seal = checkNotNull(meshcoreSeal))
            return
        }
        val board = lora ?: return
        manager.bindLoraDirect(sink = { board }, seal = checkNotNull(boardSeal))
    }

    /**
     * The relay opt-in [boot] makes, as the relay editor would, and on a first boot with the house relays the lab's
     * directory and the scenario's home, before the refresher settles one.
     */
    private suspend fun optIntoRelays() {
        if (optsIntoRelay()) {
            settings.setSpoolEnabled(true)
            settings.addSpoolUrl(if (publicRelays != null) PublicSpools.LEGACY_URL else MeshLab.SPOOL_URL)
        }
        val relays = publicRelays ?: return
        val store = homes ?: return
        if (store.directoryReadAt() != 0L) return
        store.putDirectory(relays.directory, now())
        home?.let { host -> dataStore.edit { it[stringPreferencesKey(SettingsKeys.SPOOL_HOME)] = host } }
    }

    /** [boot], counted toward the sweep's per-run boot time ([LabChaos.noteBoot]). */
    private suspend fun timedBoot() {
        val started = System.nanoTime()
        boot()
        chaos?.noteBoot(System.nanoTime() - started, fresh = false)
    }

    /**
     * Process death and relaunch: the live stack goes, the identity, database and settings stay. The links
     * go too, and every peer's neighbor collector is handed the departure before the node is back (see
     * [MeshLab.unlink]). [whileDown] runs between the two: a settings edit made while the mesh was stopped.
     */
    suspend fun restart(whileDown: suspend LabNode.() -> Unit = {}) {
        check(!meshPaused) { "$name's mesh is paused: resumeMesh() before a restart" }
        checkNoAirLinks("a restart")
        val peers = shutdownLive()
        awaitPeersSettled(peers)
        whileDown()
        timedBoot()
        awaitMeshcoreTaught()
    }

    /**
     * The notification's Pause (ADR 2026-09.wz99): `MeshService.applyPause` stops the manager in place, and the process
     * lives on with everything it holds in memory. A [restart] cannot model that, since it builds a new stack: here the
     * same `MeshManager`, `BlobRepository`, database and settings come back on [resumeMesh]. The radios go down with the
     * manager, so the links go as [restart]'s do, with every peer handed the departure first. The direct links close and
     * stay held off ([meshPaused]), as `DirectLinkWiring`'s pause collector holds them. Link the node again only after
     * [resumeMesh].
     *
     * The stopped session is joined before this returns. The phone does not wait for it, but there a pause and its resume
     * are two taps apart, so the old session's last deliveries (ADR 2026-10.f82h) are done before the next start runs.
     * The lab can resume at once, and the join keeps the two from overlapping.
     */
    suspend fun pauseMesh() {
        check(!meshPaused) { "$name's mesh is already paused" }
        checkNoAirLinks("a pause")
        // A bounded node's slots go back only as its router finishes a frame: frames left in the queue for the collector
        // this stop cancels never do, and the resumed session's pipes would wait on slots nobody frees.
        check(transport.inboundSlots == null) { "$name has inboundSlots: a pause would strand its taken slots (ADR 2026-11.43f7)" }
        meshPaused = true
        val peers = transport.disconnectAll()
        transport.detach()
        links?.stop()
        manager.stop()
        val job = checkNotNull(scope) { "$name is not booted" }.coroutineContext.job
        val joined =
            withTimeoutOrNull(SCOPE_JOIN_MS) {
                job.children
                    .filter { it.isCancelled }
                    .toList()
                    .joinAll()
            }
        checkNotNull(joined) { "$name: stopped session still running $SCOPE_JOIN_MS ms after the pause: ${job.children.toList()}" }
        awaitPeersSettled(peers)
    }

    /**
     * The notification's Resume (ADR 2026-09.wz99): the paused manager starts again on everything the process kept.
     * Returns once every plane's flows are collected, as [boot] does. The start's sweeps (`MeshManager.startSweepsDone`)
     * are still running then, so a scenario can act inside them or wait them out. Bringing the links back
     * ([MeshLab.link]) is the scenario's job.
     */
    suspend fun resumeMesh() {
        check(meshPaused) { "$name's mesh is not paused" }
        meshPaused = false
        manager.start()
        withContext(Dispatchers.Default) {
            withTimeout(MeshLab.AWAIT_MS) {
                while (!collecting) delay(1)
                transport.joinPages()
            }
        }
    }

    /**
     * Every peer of a node going down has been handed the departure, and has finished handling each frame it
     * was handed before it ([LabTransport.awaitInboundDrained]) — its custody row, a DM receipt it seals inline.
     * A frame sent into the dying link reaches the relaunched node only through its digest exchange, which must not
     * run before the frame and its custody row exist, or the 60 s re-offer is left to carry it. The settle stays as margin
     * for what a handled frame launches; behind a composite's `merge` the drain is counted at the router
     * ([LabTransport.handledDownstream]).
     */
    private suspend fun awaitPeersSettled(peers: List<LabTransport>) {
        peers.forEach { it.awaitNeighborsObserved() }
        withContext(Dispatchers.Default) { peers.forEach { it.awaitInboundDrained() } }
        withContext(Dispatchers.Default) { delay(MeshLab.SETTLE_MS) }
    }

    /**
     * Process death and relaunch **from a backup of this node**: the live stack goes, and what comes back is
     * what `data/backup` restores — the identity and settings as they were, the database with its
     * [BackupTables.TRANSIENT] tables (custody, both ratchets) emptied exactly as the export leaves them, and
     * the settings carrying the restore mark that makes the next `MeshManager.start` run `finishRestore`. Of the
     * [BackupTables.DEVICE_LOCAL] tables, which a real restore also leaves empty, only `held_reseals` is emptied (#434):
     * re-seals held under sessions the restore re-roots, which a restored phone would otherwise send. The rest are kept as
     * every scenario written before ran on them (the quota hold's waits and passes, the saved-file grants, the MeshCore
     * setup); emptying them too would move what those scenarios pin, and is left to a change of its own.
     * The snapshot is taken at the moment of the call; nothing this node held in memory survives. [lastGeneration] is
     * the `presence_key_last_generation` an older backup carried, for a second restore from one backup: null, the snapshot's.
     * [inFile] edits the restored database before the node boots on it: what the backup file itself carried (a crafted
     * row, a stale one), with no live keeper running to tidy it first.
     */
    suspend fun restoreFromBackup(
        lastGeneration: Long? = null,
        inFile: suspend LabNode.() -> Unit = {},
    ) {
        check(!meshPaused) { "$name's mesh is paused: resumeMesh() before a restore" }
        checkNoAirLinks("a restore")
        val peers = shutdownLive()
        awaitPeersSettled(peers)
        // A restored phone's database is the backup's, which leaves out the device-local tables too: its held re-seals
        // (#434) were sealed under sessions the restore re-roots, and a phone restored never holds them.
        db.withWriteTransaction { (BackupTables.TRANSIENT + HELD_RESEALS).forEach { executeSQL("DELETE FROM $it") } }
        inFile()
        lastGeneration?.let { settings.setPresenceKeyLastGeneration(it) }
        dataStore.edit { it[booleanPreferencesKey(SettingsKeys.RESTORE_PENDING)] = true }
        timedBoot()
    }

    /**
     * This node's backup as the export would write it **now**, kept for a restore later ([restoreFromSnapshot]): the
     * [BackupTables.CARRIED] tables' rows, read in one transaction as `DatabaseExport.export` reads them under one
     * savepoint, and the settings less what a backup leaves out ([SettingsSnapshot.strip]). The live node runs on
     * untouched. For a restore from a backup older than the node's state, as `restoreFromBackup` can't model: it
     * snapshots at its own call. What the archive adds around these (blobs, keys) is not modelled.
     */
    suspend fun snapshotBackup(): BackupSnapshot {
        val tables =
            db.useReaderConnection { connection ->
                connection.withTransaction(Transactor.SQLiteTransactionType.DEFERRED) {
                    BackupTables.CARRIED.associateWith { table ->
                        usePrepared("SELECT * FROM `$table`") { st ->
                            val columns = st.getColumnNames()
                            val rows = mutableListOf<List<Any?>>()
                            while (st.step()) rows += columns.indices.map { cellOf(st, it) }
                            columns to rows
                        }
                    }
                }
            }
        return BackupSnapshot(tables, SettingsSnapshot.strip(dataStore.data.first()))
    }

    /**
     * [restoreFromBackup] from [snapshot] instead of from the database as it stands, as `RestoreApplier` replaces the
     * database and settings files: process death, then every [BackupTables.CARRIED], [BackupTables.TRANSIENT] and
     * [BackupTables.DEVICE_LOCAL] table emptied and the snapshot's carried rows put back, the full-text index rebuilt over
     * them, the settings file replaced by the snapshot's with the two keys `SettingsSnapshot.forRestore` sets, and a boot.
     */
    suspend fun restoreFromSnapshot(snapshot: BackupSnapshot) {
        check(!meshPaused) { "$name's mesh is paused: resumeMesh() before a restore" }
        checkNoAirLinks("a restore")
        val peers = shutdownLive()
        awaitPeersSettled(peers)
        emptyDatabase {
            snapshot.tables.forEach { (table, content) ->
                val (columns, rows) = content
                val sql = "INSERT INTO `$table` (${columns.joinToString { "`$it`" }}) VALUES (${columns.joinToString { "?" }})"
                rows.forEach { row ->
                    usePrepared(sql) { st ->
                        row.forEachIndexed { i, v -> bindCell(st, i + 1, v) }
                        st.step()
                    }
                }
            }
        }
        val restored = snapshot.settings.toMutablePreferences()
        restored[booleanPreferencesKey(SettingsKeys.ONBOARDING_SEEN)] = true
        restored[booleanPreferencesKey(SettingsKeys.RESTORE_PENDING)] = true
        dataStore.updateData { restored }
        timedBoot()
    }

    /**
     * Every table of this node's database emptied in one transaction ([BackupTables.CARRIED], [BackupTables.TRANSIENT] and
     * [BackupTables.DEVICE_LOCAL]: every table there is), [fill] run on the same connection, and the full-text indexes
     * rebuilt, since one follows its content table's triggers: each then reads what [fill] put back alone.
     */
    private suspend fun emptyDatabase(fill: suspend PooledConnection.() -> Unit = {}) {
        db.useWriterConnection { connection ->
            connection.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                usePrepared("PRAGMA defer_foreign_keys = ON") { it.step() }
                val tables = BackupTables.CARRIED + BackupTables.TRANSIENT + BackupTables.DEVICE_LOCAL
                tables.distinct().forEach { table -> usePrepared("DELETE FROM `$table`") { it.step() } }
                fill()
                ftsTables(this).forEach { fts -> usePrepared("INSERT INTO `$fts`(`$fts`) VALUES('rebuild')") { it.step() } }
            }
        }
    }

    /**
     * Process death, a lost database key (`DatabaseKey`'s proven loss), and relaunch: `knit.db` is deleted whole, contacts,
     * pins, messages, custody and both ratchets with it, and the loss is recorded first ([DatabaseLossMark]) as the phone's
     * wipe records it. `identity.key` (identity, prekeys, option (d)'s answered record) and the settings file stay, so an
     * explicit accept outlives the loss while one that stood on the database (DMs the user wrote) goes. [whileDown] runs
     * after the delete, before the boot. The next start marks the record's ids (the session-set contract §3, revision 176).
     */
    suspend fun loseDatabaseKey(whileDown: suspend LabNode.() -> Unit = {}) {
        check(!meshPaused) { "$name's mesh is paused: resumeMesh() before a lost key" }
        checkNoAirLinks("a lost database key")
        val peers = shutdownLive()
        awaitPeersSettled(peers)
        databaseLoss.record(now())
        emptyDatabase()
        whileDown()
        timedBoot()
    }

    private suspend fun ftsTables(connection: PooledConnection): List<String> =
        connection.usePrepared("SELECT name FROM sqlite_master WHERE type = 'table' AND sql LIKE 'CREATE VIRTUAL TABLE%'") { st ->
            buildList { while (st.step()) add(st.getText(0)) }
        }

    private fun cellOf(
        st: androidx.sqlite.SQLiteStatement,
        i: Int,
    ): Any? =
        when (st.getColumnType(i)) {
            androidx.sqlite.SQLITE_DATA_INTEGER -> st.getLong(i)
            androidx.sqlite.SQLITE_DATA_FLOAT -> st.getDouble(i)
            androidx.sqlite.SQLITE_DATA_TEXT -> st.getText(i)
            androidx.sqlite.SQLITE_DATA_BLOB -> st.getBlob(i)
            else -> null
        }

    private fun bindCell(
        st: androidx.sqlite.SQLiteStatement,
        index: Int,
        value: Any?,
    ) = when (value) {
        null -> st.bindNull(index)
        is Long -> st.bindLong(index, value)
        is Double -> st.bindDouble(index, value)
        is String -> st.bindText(index, value)
        is ByteArray -> st.bindBlob(index, value)
        else -> error("no cell type for ${value.javaClass}")
    }

    // [what] takes every link down and waits for its peers ([awaitPeersSettled]): on an air link whether a queued record
    // drains or is cut would be two threads' race, which no scenario pinned ([LinkAir]).
    private fun checkNoAirLinks(what: String) {
        check(!transport.hasAirLinks) {
            "$name has air links: $what cannot say whether their queues drain or are cut; disconnect them first ([LinkAir])"
        }
    }

    internal fun shutdown() {
        shutdownLive()
        settingsScope.cancel()
        db.close()
        clearMocks(secret)
    }

    // This boot's mocks, cleared when its stack goes down ([forgetMocks]).
    private val bootMocks = mutableListOf<Any>()

    /**
     * Clears this boot's mocks' answers and recorded calls. MockK keeps every mock's stub in a JVM-wide map weakly keyed
     * by the mock, and a stub's answers here capture this node (`textVerdict`, `picturesExplicit`, the secret's bytes), so
     * the value kept the key, and with it every node a JVM ever booted, reachable: a whole-package chaos sweep's shard grew
     * past its heap and its waits stopped firing in the GC (2026-11-20, three shards parked for hours).
     */
    private fun forgetMocks() {
        if (bootMocks.isEmpty()) return
        clearMocks(bootMocks.first(), *bootMocks.drop(1).toTypedArray())
        bootMocks.clear()
    }

    /** A stable board number per name, so two nodes on one air are never the same board. */
    private fun loraNodeNum(): UInt = (name.hashCode().toUInt() and 0x7FFF_FFFFu) + 1u

    /** Tears the live stack down and returns the transports it was linked to. */
    private fun shutdownLive(): List<LabTransport> = shutdownStack().also { forgetMocks() }

    private fun shutdownStack(): List<LabTransport> {
        val linked = transport.disconnectAll()
        transport.detach()
        closeMeshcoreLink()
        loraLog.clear()
        // stop() banks the ledger and the name-clash fade's lastSeenAt stamps on the app scope, which the next line
        // cancels; in the lab the "app" scope is this session's, so bank them here first — the process-death the
        // restart models is the orderly kind.
        runBlocking {
            ledger.flush()
            peers.flushSeen()
        }
        // Every link and attempt ends while the session still runs: a closed session ends its stream ([LabInternet]).
        links?.stop()
        links = null
        demand = null
        manager.stop()
        // Joined, not only cancelled: a collector still mid-query (the name-clash fade's anchors) when [shutdown] closes
        // the database next throws on the closed pool, and that lands as an uncaught exception on whichever `runTest`
        // class this JVM runs after the scenario. Bounded and checked: a child that ignores cancellation fails the
        // scenario that owns it, by name, instead of racing the database close as before.
        // The session goes first, the app scope after it, as on a phone: a delivery the router admitted runs on under
        // `NonCancellable` past stop() (ADR 2026-10.f82h) and may still read what the app scope serves (the
        // name-clash fade's shared anchors, `LabelAnchors.current`). Cancelling both at once left it waiting on a
        // shared flow whose producer was gone, and the join below waited out its bound on it.
        scope?.coroutineContext?.job?.let { job ->
            val joined =
                runBlocking {
                    withTimeoutOrNull(SCOPE_JOIN_MS) {
                        job.children
                            .filter { it.isCancelled }
                            .toList()
                            .joinAll()
                        job.cancelAndJoin()
                    }
                }
            checkNotNull(joined) { "$name: session scope still running $SCOPE_JOIN_MS ms after cancel: ${job.children.toList()}" }
        }
        scope = null
        return linked
    }

    // --- what a user does ---

    suspend fun setDisplayName(value: String) {
        if (settings.displayName.first() == value) return
        published { settings.setDisplayName(value) }
    }

    /**
     * Runs one profile edit and returns once the manager has published it: custody holds
     * the frame under the current publish stamp, presenting the edit. `broadcastProfile` writes the version, the
     * stamp and the signed row under `profileLock` before it originates the frame, so a link brought up next finds
     * the frame in the digest, and a parity wait next waits for the flood. The settings write returns before the profile
     * watcher runs; a scenario that linked or unlinked in that gap found the edit's frame originated to nobody
     * and stranded in this node's custody (`RoomTickPlanesLabTest` under the throttled loop, 2026-09-16). The
     * version alone is not the event — it moves before the frame is signed — and neither is `framesOriginated`,
     * which a first-contact push or a reachable reflood moves too: a wait on the two returned before the edit's
     * frame existed, and a link taken down next lost it (`CloneLabTest` under chaos, 2026-09-24). A flood
     * record on [LabTransport] would miss a board node, whose composite never hands its child a null-target
     * send. The caller has already checked the edit is a real change — a no-op write publishes nothing and this
     * would wait on it forever.
     *
     * Nor is anything read before the edit: the event is custody holding, under the current stamp, a frame that
     * presents the settings as they stand after the edit. Since the edit is a real change, such a frame was signed
     * after it landed. A publish already under way when the edit lands (a raw write just before, as
     * `CustodyHeadroomLabTest` writes the board) bumps the version, then the stamp, then signs the settings of
     * that moment, so a baseline read before the edit can take its new version or its new stamp; if it then signs
     * the edit too, the watcher finds custody presenting the settings and publishes nothing more (one publish per
     * burst), and a wait for either to pass the baseline never returns (CI, 2026-11-01). If it signed before the
     * edit, its frame lacks the edit and the wait runs on to the watcher's next one. The stamp is written before
     * the row and the row before the frame is originated, so a poll between them finds no row and waits.
     */
    private suspend fun published(edit: suspend () -> Unit) {
        edit()
        val done =
            withContext(Dispatchers.Default) {
                withTimeoutOrNull(MeshLab.AWAIT_MS) {
                    while (true) {
                        if (custodyPresentsSettings(settings.profilePublishedAt.first())) break
                        delay(MeshLab.POLL_MS)
                    }
                }
            } != null
        val held = custodyIds().filter { it.startsWith("profile-$nodeId-") }
        check(done) {
            "$name's profile edit was never published: version ${settings.profileVersion.first()}, " +
                "stamp ${settings.profilePublishedAt.first()}, custody $held\n  warnings:\n" +
                ShadowLog.getLogs().filter { it.type >= Log.WARN }.takeLast(MeshLab.WARNINGS_KEPT).joinToString("\n") {
                    "    ${it.tag}: ${it.msg}${it.throwable?.let { t -> " ($t)" }.orEmpty()}"
                }
        }
    }

    /**
     * Whether custody holds this node's profile frame under [stamp] and it presents the profile settings as they
     * stand: the fields an edit here writes, compared as the frame carries them (`MeshManager.publishedPresentsOtherThan`).
     */
    private suspend fun custodyPresentsSettings(stamp: Long): Boolean {
        val row = forwardStore.frame(FrameId.profileId(nodeId, stamp), now()) ?: return false
        val held = WireCodec.decodePayload<ProfileContent>(row.envelope.payload) ?: return false
        return held.name == normalizeSingleLine(settings.displayName.first()).clampToUtf16(TextLimits.DISPLAY_NAME) &&
            held.status == normalizeSingleLine(settings.status.first()).clampToUtf16(TextLimits.STATUS) &&
            held.avatarHash == settings.ownAvatarHash.first() &&
            held.openToChat == settings.openToChat.first()
    }

    /**
     * Posts in the Nearby room, quoting [replyTo] when given, formatted by [styles], declaring [declared] (ADR
     * 2026-10.t2h6); the frame the app's composer would send.
     */
    suspend fun sendRoom(
        text: String,
        replyTo: ReplyRef? = null,
        styles: List<StyleSpan> = emptyList(),
        declared: DeclaredLangs = DeclaredLangs.NONE,
        draftTranslatedFrom: String? = null,
    ): Boolean =
        spaced {
            manager.sendChat(
                text = text,
                replyTo = replyTo,
                styles = styles,
                declared = declared,
                draftTranslatedFrom = draftTranslatedFrom,
            )
        }

    /**
     * Posts [text] in a bridged board room ([room], the MeshCore one by default) as its composer does once the consent
     * sheet is past (`MeshManager.sendPublicPost`): the board's Public channel, and our own row under the post's id. The
     * consent is made under [consented]: the MeshCore board's name as this node's face shows it now, as the composer reads
     * it (ADR 2026-11.f4d3), unless a scenario says otherwise.
     */
    suspend fun postPublic(
        text: String,
        room: String = Conversations.MESHCORE_PUBLIC,
        consented: MeshcoreHandle? = meshcoreHandle(),
        reply: PublicPostReply? = null,
    ): PublicPostOutcome = spaced { manager.sendPublicPost(room, text, consented, reply) }

    /**
     * Reacts to [messageId] in the MeshCore room as its picker does past the consent sheet (`ChatViewModel.reactMeshcore`,
     * ADR 2026-11.gsqu's 2026-11-21 amendment): MeshCore One's text on the board's Public channel, under [consented].
     */
    suspend fun reactMeshcore(
        messageId: String,
        emoji: String,
        consented: MeshcoreHandle? = meshcoreHandle(),
    ): MeshcoreReactionOutcome = spaced { manager.sendMeshcoreReaction(messageId, emoji, consented) }

    /** The bound MeshCore board's name as this node's plane face shows it ([MeshcoreBoardFace.handle]), or null. */
    fun meshcoreHandle(): MeshcoreHandle? {
        val face = meshcore?.status?.value ?: return null
        return face.meshcore?.handle
    }

    /** The call ids whose end this node's call layer has written to its settings file (C-3.4-3). */
    suspend fun savedCallTombs(): Set<String> = CallTombStore(dataStore).load().mapTo(HashSet()) { it.id }

    /** Runs the local-storage sweep the 10-minute prune loop runs, now. */
    suspend fun sweepLocalStorage() = manager.sweepLocalStorage()

    /** The group seeds this node parked and has not replayed: waiting still, or aged out with their hour. */
    fun parkedSeeds(): Long = metrics.groups().let { it.groupSeedsHeld - it.groupSeedsReplayed }

    /** Runs the TTL sweep the 10-minute prune loop and the heartbeat run (custody, parked frames, wants), now. */
    suspend fun sweepExpired() = manager.sweepExpired()

    /**
     * Runs one round of the 60 s re-offer to every linked neighbour (custody digest, blob and key re-asks), now: the
     * custody digest goes whatever its back-off says (§7 of the custody-carry-policy contract), as "offer now" means.
     */
    suspend fun reoffer() = manager.reofferToNeighbors(force = true)

    /**
     * Runs one round of the 60 s re-offer as the tick does, the custody digest held back while this node's offers to a
     * neighbour draw nothing (§7): a scenario about the back-off itself.
     */
    suspend fun tick() = manager.reofferToNeighbors()

    /**
     * Looks at every custody answer now on this node's clock (§2): a [LabClock] jump never wakes the serve loop's sleep, so
     * a scenario that moves the clock with an answer open runs this after its deliveries, for the endings and credits the
     * jump made due.
     */
    suspend fun serveCustodyRounds() = manager.serveCustodyRounds()

    /**
     * The 60 s tick's re-open of the peer resets our floor refused and held (ADR 2026-11.sfms), alone: a scenario that
     * polls for the floor to end runs this, not the whole tick, whose digest exchange per poll would flood the pipes.
     */
    suspend fun reopenFlooredResets() = manager.reopenFlooredResets()

    /**
     * Sends one chunk of a walkie burst to [to], as `WalkieTalk` streams one (docs/VOICE_CALLS.md §3.11); [castToo] is
     * the walkie's verdict that its radio path loses chunks (`TalkRoute`).
     */
    suspend fun sendTalk(
        to: LabNode,
        chunk: ByteArray,
        castToo: Boolean = false,
    ): Boolean = spaced { manager.sendCallTalk(to.nodeId, chunk, castToo = castToo) != null }

    /**
     * One round of this node's beacon loop for the group walkie session it joined ([groupCalls]) on [groupId], as
     * `di/CallWiring` runs it on join and every 20 s (`beaconRound`): its `gcall` here beacon, then a pairwise here to
     * each member the call layer owes one (ADR 2026-11.ry36's amendment). Whether the group beacon went (no session, no
     * seal, no link: false).
     */
    suspend fun sendGroupTalkKey(groupId: String): Boolean {
        val session = groupCalls.state.value ?: return false
        return groupCalls.beaconRound(
            groupId,
            session.id,
            sendHere = { key -> manager.sendGroupTalkKey(groupId, session.id, key, groupCalls.castAsk()) },
            sendPairwise = { member, key, owed -> manager.sendGroupTalkKeyTo(groupId, session.id, member, key, owed) },
        )
    }

    /**
     * Leaves [groupId] with a group call on it as `GroupWalkieEntry.leaveGroup` does: the session ends first and its LEAVE
     * goes out while the group is still held, then the group is left ([leaveGroup]). Whether a LEAVE was sent.
     */
    suspend fun leaveGroupWithCall(groupId: String): Boolean {
        val left = groupCalls.leaveGroup(groupId)
        val sent = left != null && manager.sendGroupCallLeave(groupId, left.sid, left.kid, groupCalls.castAsk())
        if (sent) groupLeavesSent += checkNotNull(left)
        leaveGroup(groupId)
        return sent
    }

    /**
     * Hands the joined session [groupId]'s roster as it stands, as `GroupWalkieEntry.watchMembers` does on each change of
     * the group's row: the other current members, the roster (members less departed) and the group's roster clock. A
     * changed roster or clock makes a new own key due, which the next HERE carries.
     */
    suspend fun refreshGroupCallMembers(groupId: String) {
        val row = checkNotNull(groups.find(groupId)) { "$name holds no group $groupId" }
        val departed = GroupMembersStore.decode(row.departed).toSet()
        val roster = GroupMembersStore.decode(row.members).filterTo(LinkedHashSet()) { it !in departed }
        groupCalls.setMembers(roster.filter { it != nodeId }, roster, groups.observeRosterClock(groupId).first())
    }

    /** Sends one chunk of a group walkie burst as a `gtalk` frame under this node's talk key; false when nothing took it. */
    suspend fun sendGroupTalk(chunk: ByteArray): Boolean {
        val session = groupCalls.state.value ?: return false
        val key = groupCalls.ownKey() ?: return false
        return manager.sendGroupTalk(session.id, key, chunk, groupCalls.castAsk()) != null
    }

    /**
     * Sends a DM, formatted by [styles], declaring [declared], with [draftTranslatedFrom] as the composer passes it for a
     * translated draft; the frame the app's composer would send.
     */
    suspend fun sendDm(
        to: LabNode,
        text: String,
        styles: List<StyleSpan> = emptyList(),
        declared: DeclaredLangs = DeclaredLangs.NONE,
        draftTranslatedFrom: String? = null,
    ): Boolean =
        spaced {
            manager.sendChat(
                text = text,
                recipientId = to.nodeId,
                styles = styles,
                declared = declared,
                draftTranslatedFrom = draftTranslatedFrom,
            )
        }

    /**
     * Makes this node seal its DMs to [peer] in the named v2 layout, as it does toward a build without crypto scheme
     * v3 (ADR 059): clears `CAP_CRYPTO_V3` on the pinned row, the bit `CryptoScheme` reads. [v3] true puts it back. A
     * later profile frame from [peer] carries the bit back too, so call it once the pair is acquainted.
     */
    suspend fun sealToAsOlderBuild(
        peer: LabNode,
        v3: Boolean = false,
    ) {
        val row = checkNotNull(peers.find(peer.nodeId)) { "$name has no pin for ${peer.name}" }
        val caps = row.capabilities ?: 0L
        peers.upsert(row.copy(capabilities = if (v3) caps or Protocol.CAP_CRYPTO_V3 else caps and Protocol.CAP_CRYPTO_V3.inv()))
    }

    /**
     * Makes this node answer [author]'s DMs with the legacy cleartext receipt, as it answers an author that cannot
     * read a sealed one (knit-ios without its ratchet, an older build): clears `CAP_RATCHET` on the pinned row, the
     * bit `InboundPipeline.sealDmReceipt` reads. Only the receipt's form moves; the DMs still arrive sealed. A later
     * profile frame from [author] carries the bit back, so call it once the pair is acquainted. [cleartext] false
     * puts the bit back — a cleartext receipt never confirms the author's ratchet, so the session oracle wants a
     * sealed frame from this node before the scenario ends.
     */
    suspend fun answerWithCleartextReceipts(
        author: LabNode,
        cleartext: Boolean = true,
    ) {
        val row = checkNotNull(peers.find(author.nodeId)) { "$name has no pin for ${author.name}" }
        val caps = row.capabilities ?: 0L
        peers.upsert(row.copy(capabilities = if (cleartext) caps and Protocol.CAP_RATCHET.inv() else caps or Protocol.CAP_RATCHET))
    }

    /**
     * Creates a group with [others], the way `ContactsViewModel.createGroup` does (mirrored here because the
     * ViewModel needs a Main dispatcher; the body is the same three writes). Returns the group id — which is
     * the hash of the member set, so the same people are always the same group.
     */
    suspend fun createGroup(vararg others: LabNode): String = createGroupWith(others.map { it.nodeId })

    /** [createGroup] over raw member ids — for a member no [LabNode] stands behind (a forged profile's phantom id). */
    suspend fun createGroupWith(otherIds: List<String>): String {
        val me = nodeId
        val members = (otherIds + me).distinct()
        val groupId = Conversations.groupIdFor(members)
        // As `ContactsViewModel.createGroup`: the user's own act undoes their decline of the same people's group (#386).
        settings.declined.lift(groupId)
        val existing = groups.find(groupId)
        if (existing != null && !existing.left) return groupId
        val createdAt = now()
        groups.upsert(
            GroupEntity(
                groupId = groupId,
                name = "",
                members = GroupMembersStore.encode(members),
                createdBy = me,
                createdAt = createdAt,
                nameUpdatedAt = 0L,
                left = false,
            ),
        )
        messages.save(StatusNotices.groupCreated(groupId, me, createdAt))
        manager.mintGroupRoots()
        return groupId
    }

    /**
     * Floods over this node's links the profile a modified client can publish (#172): this node's own Ed25519 key
     * beside a low-order X25519 key (32 zero bytes) that every DH and HPKE wrap refuses, with a prekey signed by that
     * same Ed25519 key. The bundle self-certifies a phantom node id, which every receiver pins like any profile; the
     * phantom is returned. Nothing stands behind it — no stack answers for it.
     */
    suspend fun floodLowOrderIdentityProfile(name: String): String {
        val sigPub = checkNotNull(PublicKeyBundle.decode(identity.publicKeyBundle())).sigPublicKey()
        val forged = checkNotNull(PublicKeyBundle.fromRaw(sigPub, ByteArray(RatchetCrypto.KEY_BYTES)))
        val phantom = NodeId.fromPublicKeyBundle(forged.encoded)
        val spk = RatchetCrypto.generateKeyPair().pub
        val at = now()
        val content =
            ProfileContent(
                name = name,
                status = "",
                pubKey = forged.encoded,
                protoVersion = Protocol.VERSION,
                capabilities = Protocol.LOCAL_CAPABILITIES,
                prekey = PrekeyInfo(id = 1, pub = spk, sig = messageCrypto.signRaw(RatchetCrypto.spkSigningBytes(1, spk))),
                version = at,
            )
        val env =
            RelayEnvelope(
                type = FrameType.PROFILE,
                id = "profile-$phantom-$at",
                senderId = phantom,
                sentAt = at,
                payload = WireCodec.encodePayload(content),
            )
        val signed = WireCodec.encodeEnvelope(env)
        transport.send(WireEnvelope(sig = messageCrypto.signRaw(signed), signed = signed), null)
        return phantom
    }

    /**
     * Floods over this node's links a Nearby-room post signed by this node under an id it chose, [id], rather than one
     * it minted — what a modified client can send (#178). Nothing is stored here: the post goes straight to the air.
     */
    suspend fun floodRoomPostUnder(
        id: String,
        text: String,
    ) {
        val env =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = nodeId,
                sentAt = now(),
                payload = WireCodec.encodePayload(ChatContent(body = text)),
            )
        val signed = WireCodec.encodeEnvelope(env)
        transport.send(WireEnvelope(sig = messageCrypto.signRaw(signed), signed = signed), null)
    }

    /** Floods over this node's links a DM to [to] under [id], sealed in the v1 wrap to [to]'s pinned key; nothing is stored. */
    suspend fun floodDmUnder(
        to: LabNode,
        id: String,
        text: String,
    ) {
        val bundle =
            checkNotNull(
                peers.find(to.nodeId)?.pubKey?.let { key ->
                    PublicKeyBundle.decode(key)
                },
            ) { "$name has no pin for ${to.name}" }
        val sentAt = now()
        val header = MessageCrypto.header(id, nodeId, sentAt, to.nodeId)
        val enc = checkNotNull(messageCrypto.seal(MessageContent(body = text).encode(), header, mapOf(to.nodeId to bundle)))
        floodSigned(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = nodeId,
                sentAt = sentAt,
                recipientId = to.nodeId,
                payload = WireCodec.encodePayload(ChatContent(enc = enc)),
            ),
        )
    }

    /** Whether this boot notified a reaction by [reactor] to [messageId] (its line's key, `reactionNotificationKey`). */
    fun reactionNotified(
        messageId: String,
        reactor: LabNode,
    ): Boolean = reactionNotified(messageId, reactor.nodeId)

    /** [reactionNotified] for a reactor with no stack of its own, a [LabSybil]. */
    fun reactionNotified(
        messageId: String,
        reactorId: String,
    ): Boolean {
        val posted = mutableListOf<NotifMessage>()
        coVerify(atLeast = 0) { notifier.notify(capture(posted), any(), any(), any(), any()) }
        return posted.any { line -> line.key == reactionNotificationKey(messageId, reactorId) }
    }

    /** Floods [frame] over this node's links as it stands, signed by whoever signed it (a [LabSybil]): a fork's radio. */
    suspend fun flood(frame: WireEnvelope) = transport.send(frame, null)

    /** Floods [env] signed by this node, whatever it says: a frame a modified client sends and no build would. */
    suspend fun floodSigned(env: RelayEnvelope) {
        val signed = WireCodec.encodeEnvelope(env)
        transport.send(WireEnvelope(sig = messageCrypto.signRaw(signed), signed = signed), null)
    }

    /**
     * Seals [content] to [to] on this node's own DM ratchet, as a v2 ctl DM, and floods it signed: a ctl a modified client
     * sends where no build would (a stale `CTL_GROUP_KEY_ACK`, a `CTL_GROUP_KEY_REQ` past its requester's floor). The seal
     * steps this node's chain like any other. Returns the frame's id, so a scenario can let it alone through a held pipe;
     * null when it cannot seal.
     */
    suspend fun floodSealedCtl(
        to: LabNode,
        content: MessageContent,
    ): String? {
        val pin = peer(to) ?: return null
        val bundle = pin.pubKey?.let { PublicKeyBundle.decode(it) } ?: return null
        val prekey =
            pin.prekeyId?.let { id -> pin.prekeyPub?.let { RatchetEngine.PeerPrekey(id = id, pub = b64d(it)) } }
        val id = FrameId.new()
        val at = now()
        val aad = MessageCrypto.header(id, nodeId, at, to.nodeId)
        val sealed = ratchetSessions.sealDm(to.nodeId, bundle.dhPublicKey(), prekey, content.encode(), aad, at) ?: return null
        floodSigned(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = nodeId,
                sentAt = at,
                recipientId = to.nodeId,
                payload = WireCodec.encodePayload(ChatContent(enc = sealed)),
            ),
        )
        return id
    }

    /**
     * Sends [envs] to [to] back to back, each signed by this node and none flooded (`relay = false`):
     * `LabTransport.sendBurst`, for a scenario that needs many frames waiting at one node.
     */
    suspend fun burstSigned(
        to: LabNode,
        envs: List<RelayEnvelope>,
    ) {
        val frames =
            envs.map { env ->
                val signed = WireCodec.encodeEnvelope(env)
                WireEnvelope(relay = false, sig = messageCrypto.signRaw(signed), signed = signed)
            }
        transport.sendBurst(to.transport, frames)
    }

    /** Sends into a group this node holds, quoting [replyTo] when given; the frame the chat screen's composer would send. */
    suspend fun sendGroup(
        groupId: String,
        text: String,
        replyTo: ReplyRef? = null,
        styles: List<StyleSpan> = emptyList(),
        declared: DeclaredLangs = DeclaredLangs.NONE,
    ): Boolean {
        val group = checkNotNull(groups.find(groupId)) { "$name holds no group $groupId" }
        return spaced {
            manager.sendChat(text = text, group = group.toGroupInfo(), replyTo = replyTo, styles = styles, declared = declared)
        }
    }

    /**
     * Reacts to [messageId] in [conversationId] with [emoji] — or retracts, when that is the emoji already
     * held — as tapping the chip does (`ChatViewModel.react`): the thread decides the form, sealed for a DM
     * or a group, cleartext for the room.
     */
    suspend fun react(
        conversationId: String,
        messageId: String,
        emoji: String,
    ) {
        val isRoom = Conversations.isPublicRoom(conversationId)
        val group = if (isRoom) null else groups.find(conversationId)?.toGroupInfo()
        val recipientId = if (isRoom || group != null) null else conversationId
        spaced { manager.sendReaction(messageId, emoji, recipientId, group) }
    }

    /**
     * Edits this node's own message [messageId] to [text] as the composer's edit mode does (`ChatViewModel.saveEdit`, ADR
     * 2026-12.awwd): the row first, then the edit frame.
     */
    suspend fun edit(
        messageId: String,
        text: String,
    ): EditOutcome = spaced { manager.editMessage(messageId, text) }

    /** Leaves [groupId] as the group screen does (`MeshController.leaveGroup`): the signed leave first, then the tombstone. */
    suspend fun leaveGroup(groupId: String) {
        spaced { manager.leaveGroup(groupId) }
    }

    /** Renames [groupId] as the group screen does; last writer wins on the frame's clock. */
    suspend fun renameGroup(
        groupId: String,
        newName: String,
    ) {
        val trimmed = normalizeSingleLine(newName).take(TextLimits.GROUP_NAME)
        val group = checkNotNull(groups.find(groupId)) { "$name holds no group $groupId" }
        val updated = group.copy(name = trimmed, nameUpdatedAt = now())
        groups.upsert(updated)
        spaced { manager.sendGroupUpdate(updated.toGroupInfo()) }
    }

    suspend fun setStatus(value: String) {
        if (settings.status.first() == value) return
        published { settings.setStatus(value) }
    }

    suspend fun setOpenToChat(value: Boolean) {
        if (settings.openToChat.first() == value) return
        published { settings.setOpenToChat(value) }
    }

    /**
     * `SettingsStore.block` for [peer] as the app's button does (with its device tag), and returns once
     * [BlockListWatch] has recorded it and its hook has finished
     * (`BlockListWatch.actingOnBlock`). On a node that is down or paused the watch acts at the next start, so it returns
     * after the write.
     */
    suspend fun block(peer: LabNode) {
        settings.block(peer.nodeId, peers.find(peer.nodeId)?.deviceTag)
        if (scope == null || meshPaused) return
        withContext(Dispatchers.Default) {
            withTimeout(MeshLab.AWAIT_MS) {
                val record = settings.blockList.actedOn
                val watch = manager.blockListWatch
                while (peer.nodeId !in record.first().orEmpty() || watch.actingOnBlock(peer.nodeId)) delay(1)
            }
        }
    }

    /**
     * Plays a build from before ADR 2026-11.xp6d's commons mark: [peer] accepted the way `onCommonsMember` used to — no
     * mark — and listed in a commons room's members, with the once-per-install backfill not yet run. For a [restart]'s
     * `whileDown`: the next boot's first direct-contact read runs the backfill, which marks the accept.
     */
    internal suspend fun acceptAsAnOlderBuildsCommons(peer: LabNode) {
        settings.accept(peer.nodeId)
        db.commonsDao().upsertMember(CommonsMemberEntity(conversationId = "c-legacy", nodeId = peer.nodeId, seenAt = now()))
        dataStore.edit { it.remove(booleanPreferencesKey("commons_accepts_backfilled")) }
    }

    /** `SettingsStore.unblock` for [peer] as the app's button does; a scenario that means it to fail calls [tryUnblock]. */
    suspend fun unblock(peer: LabNode) {
        check(tryUnblock(peer)) { "$name: SettingsStore.unblock of ${peer.name} answered false" }
    }

    /** `SettingsStore.unblock` for [peer], answering what it answers (revision 180). */
    suspend fun tryUnblock(peer: LabNode): Boolean = settings.unblock(peer.nodeId, peers.find(peer.nodeId)?.deviceTag)

    /** Accepts a message request — one settings write, the whole of what the Requests inbox does. */
    suspend fun accept(conversationId: String) = settings.accept(conversationId)

    /**
     * Removes [peer] from contacts as the profile's Remove does: the real `ContactRemover` over this node's
     * stores (ADR 2026-09.adgd). The notifier is a relaxed double, as the booted stack's is. The draft
     * store launches its delete on the scope it is given, so it gets this call's own: the helper returns only
     * once that delete has run, rather than leaving it on the session scope past the call.
     */
    suspend fun removeContact(peer: LabNode) =
        coroutineScope {
            val drafts = DraftRepository(db.draftDao(), this, Dispatchers.Unconfined)
            ContactRemover(settings, peers, messages, groups, drafts, manager, mockk(relaxed = true), identity).remove(peer.nodeId)
        }

    /** Whether [peer] is in this node's contacts, by the rule the picker draws (`contactIds`). */
    suspend fun isContact(peer: LabNode): Boolean {
        val signals = observeContactSignals(messages, groups, settings, flowOf(nodeId)).first()
        return contactStanding(peer.nodeId, signals, peers.verifiedNodeIds().toSet(), settings.blockedNodeIds.first()).isContact
    }

    /** Whether this node's DM thread with [peer] sits in Message Requests, by ADR 009's one shared rule. */
    suspend fun isRequest(peer: LabNode): Boolean {
        val signals = observeContactSignals(messages, groups, settings, flowOf(nodeId)).first()
        return !Conversations.isAccepted(dmWith(peer), signals.accepted, peers.verifiedNodeIds().toSet(), signals.authored)
    }

    /**
     * Sends [bytes] as an image — to [to], into [groupId], or into the room when both are null — the frame
     * the composer sends after the picker. The bytes go straight into the blob store under their own hash,
     * skipping `AttachmentStore.ingest`: under Robolectric's legacy graphics `Bitmap.compress` writes a
     * placeholder, so two different pictures would collapse into one hash. From there the path is the app's:
     * a DM or group seals the bytes to a fresh key and the frame carries the ciphertext hash (ADR 035).
     */
    suspend fun sendImage(
        bytes: ByteArray,
        text: String = "",
        to: LabNode? = null,
        groupId: String? = null,
    ): Boolean = sendPicked(pickImage(bytes), text, to, groupId)

    /**
     * The picker's half of [sendImage]: [bytes] go into the blob store as the composer stages them, and no message names
     * them until [sendPicked] sends what this returns. Until then the bytes are an orphan that a start's collection
     * (`BlobRepository.deleteOrphans`) must leave alone, since this process stored them (#288).
     */
    suspend fun pickImage(bytes: ByteArray): AttachmentStore.Ingested {
        val hash = sha256Hex(bytes)
        blobs.insert(hash, IMAGE_MIME, bytes)
        return AttachmentStore.Ingested(hash = hash, mime = IMAGE_MIME, sizeBytes = bytes.size)
    }

    /** The composer's send of a picture [pickImage] staged, as [sendImage] sends it. */
    suspend fun sendPicked(
        attachment: AttachmentStore.Ingested,
        text: String = "",
        to: LabNode? = null,
        groupId: String? = null,
        // The picture's place in an album (ADR 2026-12.tpnz), as the composer's album send tags each picture.
        album: Album? = null,
    ): Boolean {
        val group = groupId?.let { checkNotNull(groups.find(it)) { "$name holds no group $it" }.toGroupInfo() }
        return spaced {
            manager.sendChat(
                text = text,
                attachment = attachment,
                mentions = emptyList(),
                recipientId = to?.nodeId,
                group = group,
                replyTo = null,
                album = album,
            )
        }
    }

    /**
     * Sends [bytes] as an arbitrary file named [fileName] — to [to], into [groupId], or into the room when both are
     * null — the frame the composer sends for a picked document. Like [sendImage] the bytes go straight into the blob
     * store under their own hash; what differs is the ingest's name, which makes this a file: a DM or group seals the
     * name and the byte count inside the content (ADR 2026-09.qq2r), and a receiver's row carries both only when the
     * copy it opened did.
     */
    suspend fun sendFile(
        bytes: ByteArray,
        fileName: String,
        mime: String,
        text: String = "",
        to: LabNode? = null,
        groupId: String? = null,
    ): Boolean {
        val hash = sha256Hex(bytes)
        blobs.insert(hash, mime, bytes)
        val attachment = AttachmentStore.Ingested(hash = hash, mime = mime, name = fileName, sizeBytes = bytes.size)
        val group = groupId?.let { checkNotNull(groups.find(it)) { "$name holds no group $it" }.toGroupInfo() }
        return spaced {
            manager.sendChat(
                text = text,
                attachment = attachment,
                mentions = emptyList(),
                recipientId = to?.nodeId,
                group = group,
                replyTo = null,
            )
        }
    }

    /**
     * Sends [bytes] as a short video described by [video] — to [to], into [groupId], or into the room when both are
     * null — the frame the composer sends once the re-encode is done (ADR 2026-10.hmfe). Like [sendImage] the bytes go
     * straight into the blob store under their own hash: the re-encode needs the platform codecs Robolectric does not
     * have, and the mesh's half is the same for any bytes. The description is the sender's label, carried as is.
     */
    suspend fun sendVideo(
        bytes: ByteArray,
        video: VideoInfo,
        text: String = "",
        to: LabNode? = null,
        groupId: String? = null,
    ): Boolean {
        val hash = sha256Hex(bytes)
        blobs.insert(hash, VIDEO_MIME, bytes)
        val attachment = AttachmentStore.Ingested(hash = hash, mime = VIDEO_MIME, sizeBytes = bytes.size, video = video)
        val group = groupId?.let { checkNotNull(groups.find(it)) { "$name holds no group $it" }.toGroupInfo() }
        return spaced {
            manager.sendChat(
                text = text,
                attachment = attachment,
                mentions = emptyList(),
                recipientId = to?.nodeId,
                group = group,
                replyTo = null,
            )
        }
    }

    /**
     * Sends [bytes] as a voice note — to [to], into [groupId], or into the room when both are null — the frame the
     * composer sends when a recording stops. The sender describes its own copy at ingest, as `AttachmentStore` does;
     * the duration is header arithmetic, so an `adts` fixture times on the host, while the waveform needs the
     * platform decoder Robolectric does not have and stays null. Nothing about either rides the wire.
     */
    suspend fun sendVoice(
        bytes: ByteArray,
        to: LabNode? = null,
        groupId: String? = null,
    ): Boolean {
        val hash = sha256Hex(bytes)
        blobs.insert(hash, VoiceAudio.MIME, bytes)
        val attachment =
            AttachmentStore.Ingested(hash = hash, mime = VoiceAudio.MIME, voice = VoiceAudio.describe(bytes), sizeBytes = bytes.size)
        val group = groupId?.let { checkNotNull(groups.find(it)) { "$name holds no group $it" }.toGroupInfo() }
        return spaced {
            manager.sendChat(
                text = "",
                attachment = attachment,
                mentions = emptyList(),
                recipientId = to?.nodeId,
                group = group,
                replyTo = null,
            )
        }
    }

    /**
     * Sends [bytes] the way the composer sends a picture saved out of a chat and picked again (ADR 2026-10.mptm) —
     * to [to], into [groupId], or into the room when both are null — through the real picker door, so it goes out
     * as the identity this node already holds it under. The scenario owns that it does: a pick nothing here
     * matches would take the bitmap path, which Robolectric's legacy graphics turn into a placeholder (see
     * [sendImage]), so a miss fails here rather than as a puzzle in the oracle.
     */
    suspend fun forwardImage(
        bytes: ByteArray,
        text: String = "",
        to: LabNode? = null,
        groupId: String? = null,
    ): Boolean {
        val picked = attachments.ingestPicked(bytes, IMAGE_MIME)
        val attachment = (picked as? AttachmentStore.IngestResult.Success)?.ingested
        checkNotNull(attachment?.reuse) { "$name holds no identity for those bytes: $picked" }
        val group = groupId?.let { checkNotNull(groups.find(it)) { "$name holds no group $it" }.toGroupInfo() }
        return spaced {
            manager.sendChat(
                text = text,
                attachment = attachment,
                mentions = emptyList(),
                recipientId = to?.nodeId,
                group = group,
                replyTo = null,
            )
        }
    }

    /** Whether a pick of [bytes] here would go out as an identity this node already holds (ADR 2026-10.mptm). */
    suspend fun holdsIdentityFor(bytes: ByteArray): Boolean = AttachmentIdentities(messages, blobs).find(sha256Hex(bytes)) != null

    /** Sets our avatar to [bytes], as the Profile screen's crop confirm does once the store holds the JPEG. */
    suspend fun setAvatar(bytes: ByteArray) {
        val hash = sha256Hex(bytes)
        val old = settings.ownAvatarHash.first()
        blobs.insert(hash, IMAGE_MIME, bytes)
        settings.setOwnAvatarHash(hash)
        published { settings.setAvatarUpdatedAt(now()) }
        if (old != null && old != hash) blobs.deleteIfUnreferenced(old)
    }

    /** Sets [groupId]'s photo to [bytes], as the group screen's crop confirm does; the bytes cross as a blob. */
    suspend fun setGroupPhoto(
        groupId: String,
        bytes: ByteArray,
    ) {
        val hash = sha256Hex(bytes)
        blobs.insert(hash, IMAGE_MIME, bytes)
        val group = checkNotNull(groups.find(groupId)) { "$name holds no group $groupId" }
        val updated = group.copy(photoHash = hash, photoUpdatedAt = now(), photoShownHash = hash)
        groups.upsert(updated)
        spaced { manager.sendGroupUpdate(updated.toGroupInfo()) }
    }

    /** Our contact card in its compact link form, as the Verify screen shares it. */
    suspend fun mintCard(): String = ContactCards(identity, settings, signRaw = messageCrypto::signRaw).mint().compact

    /** Imports a card as the Add-by-link screen does; the intro driver and a key request start from here. */
    suspend fun importCard(card: String) {
        val importer = ContactImporter(peers, settings, identity, manager, internetPlane = spool != null)
        val ready =
            checkNotNull(importer.preview(ContactCard.parse(card)) as? ContactImporter.Preview.Ready) { "$name could not import the card" }
        importer.import(ready)
    }

    /**
     * The relay invite for this node's spool as the relay row shares it (docs/RELAY_INVITE.md §4): the URL
     * as stored, plus the room this node has joined there, if any.
     */
    suspend fun mintInvite(): String {
        val room = commons?.roots()?.firstOrNull { it.spoolUrl == MeshLab.SPOOL_URL }
        val name = room?.let { commons?.find(it.conversationId)?.name }
        return RelayInvite.url(RelayInvite.mint(MeshLab.SPOOL_URL, room?.secret, name))
    }

    /** Applies a relay invite as the sheet's confirmation does: consent, the relay, the room, dial now. */
    suspend fun applyInvite(link: String) {
        val invite =
            checkNotNull(RelayInvite.parse(link, allowCleartext = false) as? RelayInvite.Parsed.Invite) { "$name got no invite: $link" }
        val applier = RelayInviteApplier(settings, commons, manager, clock = now)
        applier.apply(applier.preview(invite))
    }

    /** Joins the spool's commons as the relay row's Join does, and nudges the plane so it subscribes now. */
    suspend fun joinCommons(
        secret: ByteArray,
        roomName: String?,
    ): String {
        val id = checkNotNull(commons) { "$name has no commons store" }.join(MeshLab.SPOOL_URL, secret, roomName, now())
        manager.refreshRelays()
        return id
    }

    /** The rooms this node has joined, by conversation id. */
    suspend fun joinedRooms(): Set<String> =
        commons
            ?.roots()
            ?.map { it.conversationId }
            ?.toSet()
            .orEmpty()

    /** Posts to a joined commons; false when the room is unknown or the text was refused. */
    suspend fun postCommons(
        conversationId: String,
        text: String,
    ): Boolean = spaced { manager.sendCommons(conversationId, text, emptyList(), null) }

    /**
     * The user's on-demand DM session reset toward [peer], as the debug bridge's forced reset makes it (no UI control makes
     * one): null once it went out, else the refusal, or why it is held (`InboundPipeline.sendOnDemandReset`).
     */
    suspend fun resetSession(peer: LabNode): String? = manager.forceRatchetReset(peer.nodeId)

    /**
     * Runs the 15-minute heartbeat basket now and returns once it has run to its end (`healsCompleted`).
     * `MeshManager.heal` only launches the basket; a scenario that re-linked the node the moment it returned
     * raced the basket's tail — the republished profile is *seeded into custody, never flooded*, and a link-up
     * whose digest exchange ran before that row existed left it for the 60 s re-offer, past every await
     * (`TimeLabTest`, three scenarios, on one slow core). The sealed `CTL_PROFILE` the basket sends after it
     * is custodied at origination, so once the basket is done a re-link's exchange carries both.
     *
     * A basket still active is waited out first, and this one's job after its count moves: `healsCompleted` moves one
     * statement before the job ends, and `MeshManager.heal` launches nothing while a job is active, so a second heal
     * right after the first returned could land on the old job, run nothing and never move the count
     * (`MeshManagerTest.healAndAwait` joins for the same reason). Waited on `isActive`, the test `heal` itself makes
     * before it launches one.
     */
    suspend fun heal() {
        val idle =
            withContext(Dispatchers.Default) {
                withTimeoutOrNull(MeshLab.AWAIT_MS) { while (manager.healBasketJob?.isActive == true) delay(MeshLab.POLL_MS) }
            } != null
        check(idle) { "$name's earlier heal basket never ended" }
        val before = metrics.frames().healsCompleted
        manager.heal()
        val done =
            withContext(Dispatchers.Default) {
                withTimeoutOrNull(MeshLab.AWAIT_MS) {
                    while (metrics.frames().healsCompleted <= before) delay(MeshLab.POLL_MS)
                    while (manager.healBasketJob?.isActive == true) delay(MeshLab.POLL_MS)
                }
            } != null
        check(done) { "$name's heal basket never finished (healsCompleted stayed at $before)" }
    }

    /**
     * Returns once this node's LoRa child (if it has a board) holds the radio's link set — the composite's
     * `suppressDataPath` hand-off, which runs on a coroutine of its own after the radio's `neighbors` publish.
     * The child's routing (the election, `fastSend`'s linked-peer skip, the send-time `LINKED` drop) reads that
     * set, not the radio's. Compared as sets, on the routing field itself: `status.pocketLinks` is a count, and
     * `publishStatus` has several unlocked writers, so it can keep a stale value long after the hand-off.
     *
     * The composite's own `neighbors` — what the manager reads for "is the author linked" (`AckSync`, the
     * newcomer hooks) — is a third copy, a `combine … stateIn` with a collector of its own, so it is waited for
     * too. The 100 ms settle used to cover it; a chaos stall outlasts that, and a room tick owed just after an
     * unlink then took the live-link branch toward a peer whose link was gone and was lost with the send
     * (`RoomTickPlanesLabTest`'s LoRa-only tick under chaos seed 7424, 2026-09-28 — the loss itself is #96).
     */
    internal suspend fun awaitBoardSawLinks() {
        lora?.let { awaitBoardSawLinks(it) }
        meshcore?.let { awaitBoardSawLinks(it) }
    }

    private suspend fun awaitBoardSawLinks(board: LoraMeshTransport) {
        val stack = checkNotNull(composite) { "$name has a board and no composite" }
        val radio = { transport.neighbors.value.mapTo(HashSet()) { it.nodeId } }
        val merged = { stack.neighbors.value.mapTo(HashSet()) { it.nodeId } }
        val seen =
            withContext(Dispatchers.Default) {
                withTimeoutOrNull(MeshLab.AWAIT_MS) {
                    while (board.linkIds != radio() || merged() != radio()) delay(MeshLab.POLL_MS)
                }
            } != null
        check(seen) { "$name's board never took the radio's links ${radio()} (holds ${board.linkIds}, the stack reads ${merged()})" }
    }

    /**
     * Returns once this node's manager has acted on the radio's current link set ([MeshManager.linksActedOn]).
     * [LabTransport.awaitNeighborsObserved] proves the radio's own collectors were handed a change; a node with
     * a board runs its manager on the composite's merged `StateFlow`, which conflates on its own, and a re-link
     * inside that window was no newcomer to the manager — no blob re-ask, no digest, until the 60 s re-offer
     * (`AttachmentLabTest`'s long-isolation picture under chaos seed 913483320, 2026-09-28).
     */
    internal suspend fun awaitLinksActedOn() {
        // A composite merges its planes on a collector of its own: wait for it to hold what the planes hold, so the manager's
        // copy is compared with a set that is current, never with one as stale as itself.
        composite?.let { merged ->
            val caughtUp =
                withContext(Dispatchers.Default) {
                    withTimeoutOrNull(MeshLab.AWAIT_MS) {
                        while (merged.neighbors.value.mapTo(HashSet()) { it.nodeId } !=
                            planesLinks()
                        ) {
                            delay(1)
                        }
                    }
                } != null
            check(caughtUp) { "$name's composite never caught up with its planes' links ${planesLinks()}" }
            // And its radio sets, merges on collectors of their own: what `radioLinked` reads, which decides whether a
            // neighbour is a radio or a direct link's (a blob ask's rank, the deferral's link sighting), and what the
            // deferral stamps as a radio sighting (`shortRangeReachable`, the manager's nearby set). Read stale, a radio
            // neighbour that just linked ranked as a link's, and a peer the radio just lost was sighted for 15 min more.
            val radioIds = { transport.neighbors.value.mapTo(HashSet()) { it.nodeId } }
            val radioCaughtUp =
                withContext(Dispatchers.Default) {
                    withTimeoutOrNull(MeshLab.AWAIT_MS) {
                        while (merged.shortRangeNeighbors.value.mapTo(HashSet()) { it.nodeId } != radioIds() ||
                            merged.shortRangeReachable.value.mapTo(HashSet()) { it.nodeId } !=
                            transport.reachable.value.mapTo(HashSet()) { it.nodeId }
                        ) {
                            delay(1)
                        }
                    }
                } != null
            check(radioCaughtUp) {
                "$name's composite never caught up with its radio's links ${radioIds()}: radio set " +
                    "${merged.shortRangeNeighbors.value.map { it.nodeId }}, nearby ${merged.shortRangeReachable.value.map { it.nodeId }}"
            }
        }
        val radio = ::planesLinks
        val seen =
            withContext(Dispatchers.Default) {
                withTimeoutOrNull(MeshLab.AWAIT_MS) { while (manager.linksActedOn != radio()) delay(1) }
            } != null
        check(seen) { "$name's manager never acted on the links ${radio()} (last acted on ${manager.linksActedOn})" }
    }

    /** Drops every custody row, as a wiped database would; the digest is rebuilt over nothing. */
    suspend fun wipeCustody() {
        forwardStore.sweepExpired(Long.MAX_VALUE)
    }

    /**
     * Drops the custody rows whose id [matches] — a frame the per-sender quota evicted here, say, which the
     * store would otherwise hold for as long as its TTL. The digest follows, as for any removal. Off the
     * scenario thread: run on Robolectric's main thread, the removal left this node's inbound path parked for
     * good (it never delivered another frame).
     */
    suspend fun forgetCustody(matches: (String) -> Boolean) {
        withContext(Dispatchers.Default) { custodyIds().filter(matches).forEach { forwardStore.remove(it) } }
    }

    /**
     * Runs one send, then lets the wall clock tick over before returning, so no two of this node's frames
     * share a `sentAt`. A warm JIT sends in under a millisecond, and two posts stamped alike have no
     * "newer": the DAO's tiebreak is the random frame id, so which one a room sweep keeps — or which of two
     * reactions wins the LWW race — is a coin flip (`RoomFloodLabTest` flaked on CI exactly there). A phone
     * never produces that tie; the lab must not either. A spin, not a skewed clock: the manager's clock
     * stays the wall clock every peer shares, so nothing here can push a frame into a peer's future.
     */
    private inline fun <T> spaced(send: () -> T): T {
        val result = send()
        val stamped = now()
        while (now() <= stamped) Thread.onSpinWait()
        return result
    }

    // --- what a test reads back ---

    /** The ordinary (decrypted, non-notice) messages this node holds in [conversationId], as (id, body). */
    suspend fun decrypted(conversationId: String): Set<Pair<String, String>> =
        messages
            .observeNewestMessages(conversationId, MeshLab.WINDOW)
            .first()
            .filter { it.kind == MessageEntity.KIND_NORMAL && !it.pendingKey }
            // A picture's album place rides beside its words (ADR 2026-12.tpnz), so a node that lost it fails the oracle.
            .map { it.id to it.body + it.album()?.let { a -> " [album ${a.id} ${a.index}/${a.count}]" }.orEmpty() }
            .toSet()

    /**
     * For every ordinary message this node authored in [conversationId]: the members of [among] (other than
     * itself) whose delivery receipt has not reached it, keyed by body. Empty when every tick has landed.
     */
    suspend fun missingAcks(
        conversationId: String,
        among: List<LabNode>,
    ): Map<String, List<String>> {
        val others = among.filter { it !== this }
        return messages
            .observeNewestMessages(conversationId, MeshLab.WINDOW)
            .first()
            .filter { it.kind == MessageEntity.KIND_NORMAL && it.senderId == nodeId }
            .associate { m ->
                val ackers =
                    receipts
                        .observeForMessage(m.id)
                        .first()
                        .map { it.ackerNodeId }
                        .toSet()
                m.body to others.filter { it.nodeId !in ackers }.map { it.name }
            }.filterValues { it.isNotEmpty() }
    }

    /** Every row in [conversationId] as `body@sentAt via plane` — the listing a diagnosis wants. */
    suspend fun rowsIn(conversationId: String): List<String> =
        messages
            .observeNewestMessages(conversationId, MeshLab.WINDOW)
            .first()
            .sortedBy { it.sentAt }
            .map { "${it.body}@${it.sentAt} via ${DeliveryPlane.fromCode(it.receivedVia)} kind=${it.kind}" }

    /** The ordinary Nearby-room posts this node holds, keyed by author node id → bodies. */
    suspend fun roomPosts(): Map<String, Set<String>> =
        messages
            .observeNewestMessages(Conversations.NEARBY, MeshLab.WINDOW)
            .first()
            .filter { it.kind == MessageEntity.KIND_NORMAL }
            .groupBy({ it.senderId }, { it.body })
            .mapValues { it.value.toSet() }

    /** How many inbound frames this node refused for [reason] this session. */
    fun drops(reason: DropReason): Long = metrics.frames().dropsByReason[reason] ?: 0L

    /** The sealed envelope of [messageId]'s copy in this node's custody — which form it went out in — or null. */
    suspend fun custodiedSeal(messageId: String): EncEnvelope? =
        forwardStore
            .liveFrames(now())
            .firstOrNull { it.envelope.id == messageId }
            ?.let { WireCodec.decodePayload<ChatContent>(it.envelope.payload)?.enc }

    /** The signature of the live copy custody holds under [id] (the first bytes it stored for that id), or null. */
    suspend fun custodySig(id: String): ByteArray? = forwardStore.frame(id, now())?.sig

    /** The custody store's live id set, as the digest exchange advertises it. */
    suspend fun custodyIds(): Set<String> = forwardStore.liveIds(now()).toSet()

    /** The ids of the live frames this node's custody holds addressed to [recipient]: what it carries for that node. */
    suspend fun custodyIdsTo(recipient: LabNode): Set<String> =
        forwardStore
            .liveFrames(now())
            .filter { it.envelope.recipientId == recipient.nodeId }
            .map { it.envelope.id }
            .toSet()

    /**
     * From now on until [releaseRelayPushes], the relay takes what this node pushes and answers it, but keeps it back from
     * every other client ([FakeSpool.holdPushes]): the node's rounds and pulls run as ever, and nobody hears from it over the
     * relay. A node without its own relay holds nothing.
     */
    fun holdRelayPushes() {
        spool?.holdPushes(name)
    }

    /** Ends [holdRelayPushes]: what the node pushed meanwhile reaches the scope now, in push order. */
    fun releaseRelayPushes() {
        spool?.releasePushes(name)
    }

    /** The live frames this node's custody holds addressed to [recipient], as wires: what a scenario reads a header off. */
    suspend fun custodiedTo(recipient: LabNode): List<WireEnvelope> =
        forwardStore
            .liveFrames(now())
            .filter { it.envelope.recipientId == recipient.nodeId }
            .map { WireEnvelope(relay = true, sig = it.sig, signed = it.signed) }

    /** Whether a frame this node carries names the attachment [hash] and the store lacks its bytes (ADR 2026-11.4ckq). */
    suspend fun carriesUnheld(hash: String): Boolean = forwardStore.attachmentsNeedingFetch(now()).containsKey(hash)

    /** Each live custody frame's `signed` length, by frame id, of [type] or every type: what the byte cap reads (#227). */
    suspend fun custodySignedBytes(type: String? = null): Map<String, Int> =
        forwardStore
            .liveFrames(now())
            .filter { type == null || it.envelope.type == type }
            .associate { it.envelope.id to it.signed.size }

    /**
     * Takes [frame] into custody as a carrier that met its author before the scenario would hold it: through custody's own
     * admission, caps and digest, but past the router and the transport, so nothing relays it and no peer hears of it
     * before a digest exchange. Returns whether custody holds it ([ForwardStore.store]).
     *
     * The router's seen set is not marked, so this is a frame received longer ago than its window
     * ([app.getknit.knit.mesh.SeenSet.DEFAULT_TTL_MS]): a later copy that reaches the node is handled as new, as a real
     * carrier's would be by then. A profile carried this way is held but not pinned; hear it for that.
     */
    suspend fun carry(frame: WireEnvelope): Boolean {
        val env = checkNotNull(WireCodec.decodeEnvelope(frame.signed)) { "$name was handed a frame it cannot decode" }
        return forwardStore.store(CarriedFrame(env, frame.sig, frame.signed), ForwardStore.ORIGIN_RELAY, now())
    }

    /**
     * Writes [frame] straight into custody's table, past `store`'s refusals and the digest: a row a build before the
     * byte cap kept (#227), which only the sweep takes out.
     */
    suspend fun plantCustodyRow(frame: WireEnvelope) {
        val env = checkNotNull(WireCodec.decodeEnvelope(frame.signed))
        db.forwardDao().insert(
            ForwardEntity(
                id = env.id,
                recipientId = env.recipientId,
                groupId = env.group?.id,
                senderId = env.senderId,
                type = env.type,
                origin = ForwardStore.ORIGIN_RELAY,
                signed = frame.signed,
                sig = frame.sig,
                sentAt = env.sentAt,
                receivedAt = now(),
                expiresAt = env.sentAt + limits.custodyTtlMs,
            ),
        )
    }

    /** The carried hashes the database re-arm would want now: custody's carrier column, less what is held. */
    suspend fun carrierWants(): Set<String> = forwardStore.attachmentsNeedingFetch(now()).keys

    /** The payload bytes of every profile frame from [sender] this node holds in custody: what it would re-serve. */
    suspend fun custodiedProfilePayloadsFrom(sender: LabNode): List<ByteArray> =
        forwardStore
            .liveFrames(now())
            .filter { it.envelope.type == FrameType.PROFILE && it.envelope.senderId == sender.nodeId }
            .map { it.envelope.payload }

    /** Every live custody row as `id:type:sender→recipient@sentAt#sigHash` — a diff of two of these names the odd frame out. */
    suspend fun custodyFrames(): List<String> =
        forwardStore
            .liveFrames(now())
            .map {
                "${it.envelope.id}:${it.envelope.type}:${it.envelope.senderId.take(
                    6,
                )}→${it.envelope.recipientId?.take(6)}@${it.envelope.sentAt}#${it.sig.contentHashCode()}/${it.signed.contentHashCode()}"
            }.sorted()

    /**
     * The key [messageId]'s custodied frame crosses a pipe under (`FrameKey`, what [LabTransport.skipsToward] counts),
     * or null while this node does not carry it.
     */
    suspend fun crossingKey(messageId: String): String? =
        forwardStore
            .liveFrames(now())
            .firstOrNull { it.envelope.id == messageId }
            ?.let { FrameKey.ofSigned(WireEnvelope(sig = it.sig, signed = it.signed)) }

    /** `liveFingerprint`: the digest recomputed over the live rows — what two converged stores share. */
    suspend fun custodyFingerprint(): Long = StoreDigest.fingerprint(custodyIds())

    /**
     * Whether this node's custody has an answer open to [peer] ([CarryLedger.answerCarrier]): rounds still to cut, or a look
     * still to end it. Empty again once the answer ends (nothing left, its link lost, or aged out).
     */
    fun answering(peer: String): Boolean = custodyCarry.answerCarrier(peer) != null

    /** How many of custody's rounds wait for their credit, read off the manager's [ForwardSync] (the lab's only view of it). */
    fun custodyCreditsWaiting(): Int = (FORWARD_SYNC_FIELD.get(manager) as ForwardSync).creditsWaiting()

    // Each open answer as `peer6: plane` and the carrying link's read now (unwritten, rate, file moving), for a failure.
    private fun answersOpenNow(): String =
        answerPeers()
            .mapNotNull { peer ->
                val plane = custodyCarry.answerCarrier(peer) ?: return@mapNotNull null
                val out = transport.carrier(peer)?.outbound
                "${peer.take(
                    6,
                )}: $plane, link reads ${out?.let { "${it.unwritten} B, rate ${it.drainBytesPerSec}, file ${it.fileMoving}" } ?: "nothing"}"
            }.joinToString("; ")

    /** The lab's other nodes' ids, set by [MeshLab.node]: whom [LabTransport.awaitDigestsAnswered] asks [answering] of. */
    internal var answerPeers: () -> List<String> = { emptyList() }

    /** The row cap this node's custody keeps to ([LabLimits.custodyMaxRows]): what a store at the cap is read against. */
    val custodyCap: Int get() = limits.custodyMaxRows

    /**
     * How many peers this node's carry ledger believes hold [id] (the custody-carry-policy contract's §3), 0 for an id it
     * does not hold: seen in a proven digest, the proven link it came from, or a round's hand-off credited.
     */
    fun carrySpread(id: String): Int = custodyCarry.spread(id)

    /** Whether this node has pinned [peer]'s key (its profile arrived). */
    suspend fun knows(peer: LabNode): Boolean = peers.find(peer.nodeId)?.pubKey != null

    /** The peer row this node pinned for [nodeId] — for an id no [LabNode] stands behind (a forged profile's phantom). */
    suspend fun pinned(nodeId: String): PeerEntity? = peers.find(nodeId)

    /** Our own `pqkeys` frame as `identity.key` records it (ADR 2026-11.d97g), or null before the first publish. */
    fun publishedPqKeys(): PublishedPqKeys? = keyStore.lastPublishedPqKeys()

    /** The recorded publish's id, read off its signed bytes; null before the first publish. */
    fun publishedPqKeysId(): String? = publishedPqKeys()?.let { WireCodec.decodeEnvelope(it.signed)?.id }

    /** Whether our recorded `pqkeys` still owes its one flood (the pqxdh contract §4, revision 9). */
    fun pqFloodOwed(): Boolean = keyStore.pqFloodOwed()

    /** The one spool wrapper of our `pqkeys` (contract §5, revision 5), or null before the first spool round wraps one. */
    fun pqSpoolWrapper(): PqSpoolWrapper? = keyStore.pqSpoolWrapper()

    /** The `pqkeys` frame this node holds for [peer] (the pin table's frame row), or null. */
    suspend fun pqKeysOf(peer: String): PeerPqKeysEntity? = manager.pqKeys.keys(peer)

    /** Whether this node has pinned [peer]'s ML-DSA key (the lock's pin, which outlives an evicted frame). */
    suspend fun pqPinned(peer: String): Boolean = manager.pqKeys.locked(peer)

    /**
     * The `pqkeys` wants this node's next pass would read ([PqReadiness.wants] over the pin table and the keep set), without
     * `MeshManager.pqWants`' side effect of reopening ids at the router, so a scenario's read moves nothing it observes.
     */
    suspend fun pqWantsNow(): List<PqWant> =
        PqReadiness.wants(
            on = manager.pqOn(),
            rows = manager.pqKeys.wantRows(),
            me = nodeId,
            now = now(),
            keeps = manager.pqKeepSet()::keeps,
        )

    /**
     * Evicts the `pqkeys` frame this node holds for [peer] as `PeerPqRepository.boundPool` does: the frame goes, the pin and
     * its version floor stay, and the pipeline notes the evicted id (`InboundPipeline.notePqEvicted`) so the router reopens
     * it when the peer is wanted again. The peer stays locked if it is kept, and this node is not ready toward it until a
     * frame at the floor or newer is pinned again.
     */
    suspend fun evictPqKeysOf(peer: LabNode) = evictPqKeysOf(peer.nodeId)

    /** [evictPqKeysOf] by node id: for an identity no [LabNode] stands behind (a [LabSybil]). */
    suspend fun evictPqKeysOf(peerId: String) {
        val dao = db.peerPqDao()
        val evicted = dao.signedOf(listOf(peerId))
        dao.deleteKeys(listOf(peerId))
        (PIPELINE_FIELD.get(manager) as InboundPipeline).notePqEvicted(evicted, now())
    }

    /** The peers this node holds the user's on-demand reset toward until it is ready (`InboundPipeline.heldOnDemandResets`). */
    fun heldOnDemandResets(): Set<String> = (PIPELINE_FIELD.get(manager) as InboundPipeline).heldOnDemandResets.peers()

    /**
     * This node's loss mark toward [peer] (`RatchetSessions.lossMark`), the count a held on-demand reset is judged against:
     * a scenario that taps after a loss waits on this, not on the `dmLossesHeard` counter, which moves before the mark.
     */
    fun lossMark(peer: LabNode): Long = ratchetSessions.lossMark(peer.nodeId)

    /** The ✓✓ this node sealed for [author]'s DM [dmId], as 8hn6's ledger filed it: (receipt frame id, root tag sealed under). */
    fun dmReceiptOf(
        author: LabNode,
        dmId: String,
    ): Pair<String, Long>? {
        val field = InboundPipeline::class.java.getDeclaredField("dmReAcks").apply { isAccessible = true }
        val ledger = field.get(PIPELINE_FIELD.get(manager)) as app.getknit.knit.mesh.DmReAckLedger
        return ledger.entry(author.nodeId, dmId)?.let { it.receiptId to it.rootTag }
    }

    /** The sealed-again ✓✓ ids this node owes [peer], not yet sent (the session-set contract §4). */
    fun reAnswersOwedTo(peer: LabNode): Set<String> = (PIPELINE_FIELD.get(manager) as InboundPipeline).reAnswersOwedTo(peer.nodeId)

    /** Caps this node's answered record at [perPeer] ids a peer (revision 72), so a scenario can outnumber it. */
    fun capAnsweredCopies(perPeer: Int) = (PIPELINE_FIELD.get(manager) as InboundPipeline).capAnsweredCopies(perPeer)

    /** The sealed-again ✓✓ ids persisted as owed to [peer] (revision 68 §4). */
    suspend fun persistedReAnswersOwedTo(peer: LabNode): String? = db.messageDao().owedReAnswersOf(peer.nodeId)

    /** When each re-answer frame to [peer] went, on this node's clock (revision 66 §4). */
    fun reAnswerTimesTo(peer: LabNode): List<Long> =
        (PIPELINE_FIELD.get(manager) as InboundPipeline).reAnswerTimes.filter { it.first == peer.nodeId }.map { it.second }

    /** How many re-answer frames this node sent (revision 66 §4). */
    fun reAnswerFrames(): Int = (PIPELINE_FIELD.get(manager) as InboundPipeline).reAnswerFrames

    /** How many exact copies this node answered again (revision 69 §4). */
    fun exactAnswers(): Int = (PIPELINE_FIELD.get(manager) as InboundPipeline).exactAnswers

    /** This node's most recent ✓✓ holds, each the DM's id and why ([InboundPipeline.heldTickReasons]). */
    fun heldTickReasons(): List<Pair<String, String>> =
        (PIPELINE_FIELD.get(manager) as InboundPipeline).heldTickReasons.let { synchronized(it) { it.toList() } }

    /** This node's most recent counted exact copies, each its id, cause and era ([InboundPipeline.exactAnswerCauses]). */
    fun exactAnswerCauses(): List<Triple<String, DmReSealCause?, Long>> =
        (PIPELINE_FIELD.get(manager) as InboundPipeline).exactAnswerCauses.let { synchronized(it) { it.toList() } }

    /** This node's most recent exact-copy reads: id, era, when, and whether the claim was taken ([InboundPipeline.exactCopyReads]). */
    fun exactCopyReads(): List<String> =
        (PIPELINE_FIELD.get(manager) as InboundPipeline).exactCopyReads.let { synchronized(it) { it.toList() } }

    /** The root tag [id]'s first committed open ran under here, if it opened ([InboundPipeline.openedUnderTags]). */
    fun openedUnderTag(id: String): Long? =
        (PIPELINE_FIELD.get(manager) as InboundPipeline).openedUnderTags.let { synchronized(it) { it[id] } }

    /** How many opens [InboundPipeline.openedUnderTags] notes now: at its cap, the oldest have left. */
    fun openedUnderTagCount(): Int = (PIPELINE_FIELD.get(manager) as InboundPipeline).openedUnderTags.let { synchronized(it) { it.size } }

    /** The cap on the notes [openedUnderTag] reads ([InboundPipeline.EXACT_ANSWER_NOTES]). */
    fun openedUnderTagCap(): Int = InboundPipeline.EXACT_ANSWER_NOTES

    /** Why the last exact copy this node counted did ([InboundPipeline.lastExactAnswer]). */
    fun lastExactAnswer(): String? = (PIPELINE_FIELD.get(manager) as InboundPipeline).lastExactAnswer

    /** The id of the last copy this node answered as a fresh seal (revision 66 §4). */
    fun lastFreshAnswerId(): String? = (PIPELINE_FIELD.get(manager) as InboundPipeline).lastFreshAnswerId

    /** The bytes of `pqkeys` frames this node holds for peers outside its keep set: the pool `PeerPqRepository` bounds. */
    suspend fun pqPoolBytes(): Long {
        val keeps = manager.pqKeepSet()
        return db
            .peerPqDao()
            .keySizesOldestFirst()
            .filterNot { keeps.keeps(it.nodeId) }
            .sumOf { it.bytes }
    }

    /**
     * Rotates this node's prekeys now, both kinds in one write, as the weekly cadence does (`IdentityKeyStore.rotatePrekey`,
     * the restore's own mint), then runs [heal], whose basket publishes the owed `pqkeys` and the profile. A 7-day jump
     * would do it through `rotatePrekeyIfDue`, past the lab's 48 h bound on a jump before a heal.
     */
    suspend fun rotatePrekeysNow() {
        keyStore.rotatePrekey(now())
        heal()
    }

    /** The proof of key this node keeps for [nodeId] (`peer_profiles`, ADR 2026-09.g64k), or null. */
    suspend fun storedProof(nodeId: String): WireEnvelope? = peers.profileFrame(nodeId)

    /** How many distinct phones this node has been in range of — the met-peers table's count. */
    suspend fun peopleMet(): Int = db.metPeerDao().count()

    /** The lifetime contribution numbers as the Your mesh screen would read them (persisted + unflushed). */
    suspend fun contributions(): ContributionTotals = ledger.totals.first()

    /** The router counters that explain a frame that never arrived: delivered / relayed / deduped / suppressed. */
    fun metricsLine(): String =
        metrics.snapshot().let { snap ->
            val f = snap.frames
            val k = snap.keys
            val g = snap.groups
            "  $name: originated=${f.framesOriginated} delivered=${f.framesDelivered} relayed=${f.framesRelayed} " +
                "deduped=${f.framesDeduped} suppressed=${f.framesSuppressed} drops=${f.dropsByReason} " +
                "held=${k.framesHeld}/${k.framesReplayed} seedsSent=${g.groupSeedsSent} seedsAdopted=${g.groupSeedsAdopted} " +
                "seedsHeld=${g.groupSeedsHeld} seedsReplayed=${g.groupSeedsReplayed} keyReq=${g.groupKeyRequestsSent}"
        } + loraLine()

    /** The LoRa plane's counters and the radio's own recent log lines — empty for a node without a board. */
    fun loraLine(): String {
        if (lora == null && meshcore == null) return ""
        val s = metrics.lora()
        val lines =
            loraLog
                .filter { l -> LORA_LOG_KEYS.any { it in l } }
                .takeLast(LORA_LOG_LINES)
                .joinToString("\n         ")
        return "\n    lora: sent=${s.loraSent} received=${s.loraReceived} suppressed=${s.loraSuppressed} " +
            "roomTooLong=${s.loraRoomTooLong} retiredCtl=${s.loraRetiredCtl} nak=${s.loraNak} dropped=${s.loraDroppedQueue} " +
            "stale=${s.loraStaleAtSendByReason} direct=${s.loraDirectSent}/${s.loraDirectAcked}/${s.loraDirectUnreachable} " +
            "reprobed=${s.loraReprobed} tickDeferred=${s.loraTickDeferred} reassembled=${s.loraReassembled} " +
            "frag=${s.loraFragSent}${meshcoreLine()}\n    rx/tx: $lines"
    }

    /** The MeshCore plane's own counts, beside [loraLine]'s: the bound parts taken, the reassembler's drops, the hooks'. */
    private fun meshcoreLine(): String {
        if (meshcore == null) return ""
        val drops = metrics.fast().fastDropsByReason.filterKeys { it.name.startsWith("FRAG") || it.name.startsWith("ELIDED") }
        return " boundParts=${metrics.lora().loraBoundPartsTaken} drops=$drops\n    meshcore: ${meshcoreHooks.counters}"
    }

    /** The DM thread id between this node and [peer], as this node names it. */
    fun dmWith(peer: LabNode): String = Conversations.idFor(nodeId, peer.nodeId, nodeId)

    /** The id of the ordinary message this node authored in [conversationId] with [body], once it is in its store. */
    suspend fun ownMessageId(
        conversationId: String,
        body: String,
    ): String =
        checkNotNull(
            messages
                .observeNewestMessages(conversationId, MeshLab.WINDOW)
                .first()
                .firstOrNull { it.kind == MessageEntity.KIND_NORMAL && it.senderId == nodeId && it.body == body }
                ?.id,
        ) { "$name holds no own message \"$body\" in $conversationId" }

    /** What this node's text moderator says of [text]: flagged when it is one of [flaggedText], else allowed. */
    private fun textVerdict(text: String): TextVerdict = if (text in flaggedText) FLAGGED_TEXT else TextVerdict.ALLOWED

    /** This node's stored row for [messageId], or null — the quote columns a reply's check wrote (ADR 2026-10.gpa3). */
    suspend fun row(messageId: String): MessageEntity? = messages.find(messageId)

    /** The plane this node's row for [messageId] in [conversationId] crossed to get here, as the bubble would say it. */
    suspend fun receivedVia(
        conversationId: String,
        messageId: String,
    ): DeliveryPlane {
        val row = messages.observeNewestMessages(conversationId, MeshLab.WINDOW).first().firstOrNull { it.id == messageId }
        return DeliveryPlane.fromCode(checkNotNull(row) { "$name holds no $messageId in $conversationId" }.receivedVia)
    }

    /** Who has told this node they received [messageId], and over which plane each tick arrived. */
    suspend fun receiptPlanes(messageId: String): Map<String, DeliveryPlane> =
        receipts.observeForMessage(messageId).first().associate { it.ackerNodeId to DeliveryPlane.fromCode(it.via) }

    /** Whether a connected spool has heard from [peer] within the mesh's cover window (ADR 2026-09.y5f3). */
    fun spoolPresent(peer: LabNode): Boolean = peer.nodeId in spoolRoutePeers(manager.spoolStatus(), now(), SPOOL_COVER_MS)

    /**
     * The DM scope this node shares with [peer] on its spool, as the relay editor would list it — the live
     * one, never the pair scope, which carries the same label for its 48 h grace (spec §3.5) and converges
     * *before* the session does now that the table derives on each side's own confirmation (ADR
     * 2026-09.dcah): the responder holds a DM scope while the initiator still has only the pair scope, and a
     * lookup by label alone compared the two.
     */
    fun dmScopeStatus(peer: LabNode): ScopeStatus? =
        manager.spoolStatus().flatMap { it.scopes }.firstOrNull { it.label == peer.nodeId && !it.pair && !it.retiring }

    /** The scope labelled [label] (a peer id for a DM scope, a group id for a group scope) on this node's spool. */
    fun scopeStatus(label: String): ScopeStatus? = manager.spoolStatus().flatMap { it.scopes }.firstOrNull { it.label == label && !it.pair }

    /** How many DM-form chat frames this node custodies that it authored toward [peer] — a room tick must add none. */
    suspend fun custodiedChatsTo(peer: LabNode): Int =
        forwardStore.liveFrames(now()).count {
            it.envelope.type == FrameType.CHAT && it.envelope.senderId == nodeId && it.envelope.recipientId == peer.nodeId
        }

    /** How many live frames of any type this node's custody holds from [senderId] — a [LabSybil]'s bucket. */
    suspend fun custodiedFrom(senderId: String): Int = forwardStore.liveFrames(now()).count { it.envelope.senderId == senderId }

    /** The ids of every live custody frame [sender] wrote, of any type. */
    suspend fun custodyIdsFrom(sender: LabNode): Set<String> =
        forwardStore.liveFrames(now()).filter { it.envelope.senderId == sender.nodeId }.mapTo(HashSet()) { it.envelope.id }

    /** How many DM-form chat frames this node custodies from [sender] to [recipient] — what a carrier holds for an absent peer. */
    suspend fun custodiedChatsFrom(
        sender: LabNode,
        recipient: LabNode,
    ): Int =
        forwardStore.liveFrames(now()).count {
            it.envelope.type == FrameType.CHAT && it.envelope.senderId == sender.nodeId && it.envelope.recipientId == recipient.nodeId
        }

    /** Airs a compact DM reading [body] to [to] under [frameId], whatever frame that id named: one no build sends. */
    internal fun airCompactDm(
        to: LabNode,
        frameId: String,
        body: String,
    ) {
        val plaintext = checkNotNull(MessageContentV2.encodeOrNull(MessageContent(body = body)))
        checkNotNull(lora) { "$name has no board" }.offer(to.nodeId, frameId, now(), plaintext, DirectKind.MESSAGE)
    }

    /** The frame ids FSR §7's count holds toward [peer] now (`RatchetSessions.undecryptableIds`), for a failure's message. */
    fun undecryptableIdsFrom(peer: LabNode): List<String> = ratchetSessions.undecryptableIds(peer.nodeId)

    /** The custodied frame [frameId] as this node would re-serve it, or null when it holds none. */
    suspend fun custodied(frameId: String): WireEnvelope? =
        forwardStore.frame(frameId, now())?.let { WireEnvelope(sig = it.sig, signed = it.signed) }

    /** Sends the custodied frame [frameId] to every link as it stands, as a holder's relay would reach a neighbour. */
    suspend fun reServe(frameId: String) {
        val frame = checkNotNull(forwardStore.frame(frameId, now())) { "$name does not hold $frameId" }
        flood(WireEnvelope(sig = frame.sig, signed = frame.signed))
    }

    /** This node's board on the air, by its Meshtastic node number (what [FakeMeshtasticAir.knitAirings] counts). */
    internal val boardNum: UInt get() = loraNodeNum()

    /**
     * 1 once this node holds [peer]'s profile naming [peer]'s board and claiming the compact door (ADR 2026-10.x9fa) — the
     * two things `MeshManager.loraBoardMap` needs before a compact DM can go — else 0. A `tryAwait` count.
     */
    suspend fun knowsBoardOf(peer: LabNode): Int {
        val row = peers.find(peer.nodeId) ?: return 0
        val claims = (row.capabilities ?: 0L) and Protocol.CAP_LORA_DIRECT != 0L
        return if (row.loraNode == peer.boardNum.toLong() && claims) 1 else 0
    }

    /**
     * 1 once this node's board is ready to exchange compact DMs with [peer]: its board map names [peer]'s board with the
     * capability, and its pair seal's index holds [peer] — both kept off the peer table by collectors of their own, so a
     * pin in the database is not yet either. Else 0; a `tryAwait` count.
     */
    fun boardReadyFor(peer: LabNode): Int {
        val holder = lora?.boardHolderOf(peer.nodeId)
        val sealed = boardSeal?.knows(peer.nodeId) == true
        return if (holder?.direct == true && holder.addr.node == peer.boardNum && sealed) 1 else 0
    }

    /**
     * The DM-form ctl frames [author] sealed to anyone that carry an X3DH init without `FLAG_RESET`, among what this node
     * custodies — a ✓✓ or a reaction sealed as a fresh init or on an unanswered one (ADR 2026-10.x9fa's answer gate says
     * there are none). A ctl is a frame with no message row on its author's side.
     */
    suspend fun initBearingCtlsFrom(author: LabNode): List<String> =
        forwardStore
            .liveFrames(now())
            .filter { it.envelope.senderId == author.nodeId && it.envelope.type == FrameType.CHAT && it.envelope.recipientId != null }
            .filter { frame ->
                val r = WireCodec.decodePayload<ChatContent>(frame.envelope.payload)?.enc?.r
                r?.init != null && r.flags and RatchetHeader.FLAG_RESET == 0 && author.messages.find(frame.envelope.id) == null
            }.map { it.envelope.id }

    /** [author]'s DM-form chat frames to [to] parked on this node's pipe to [to], in send order, each with its ratchet header. */
    fun heldDmHeaders(
        author: LabNode,
        to: LabNode,
    ): List<Pair<RelayEnvelope, RatchetHeader>> = transport.held(to.transport).mapNotNull { wire -> dmHeaderOf(wire, author, to) }

    /**
     * Whether this node's pipe to [to] holds #189's two frames (ADR 2026-10.4mjm): an init-bearing ctl of [author]'s
     * sealed before [since] — a ctl, for the opening DM carries the same init but stops at the exists-gate — and a frame of
     * [author]'s with no init sealed since.
     */
    suspend fun holdsOldInitCtlAndAnswer(
        author: LabNode,
        to: LabNode,
        since: Long,
    ): Boolean {
        val held = heldDmHeaders(author, to)
        val oldInit =
            held.any { (env, r) ->
                r.init != null && r.flags and RatchetHeader.FLAG_RESET == 0 && env.sentAt < since && author.messages.find(env.id) == null
            }
        return oldInit && held.any { (env, r) -> r.init == null && env.sentAt >= since }
    }

    /** Opens this node's pipe to [to], delivering [author]'s init-bearing DM frames ahead of everything else parked there. */
    suspend fun releaseInitsFirst(
        author: LabNode,
        to: LabNode,
    ) {
        transport.release(to.transport) { batch -> batch.sortedBy { dmHeaderOf(it, author, to)?.second?.init == null } }
    }

    private fun dmHeaderOf(
        wire: WireEnvelope,
        author: LabNode,
        to: LabNode,
    ): Pair<RelayEnvelope, RatchetHeader>? {
        val env = WireCodec.decodeEnvelope(wire.signed) ?: return null
        if (env.type != FrameType.CHAT || env.senderId != author.nodeId || env.recipientId != to.nodeId) return null
        val r = WireCodec.decodePayload<ChatContent>(env.payload)?.enc?.r ?: return null
        return env to r
    }

    /**
     * Of [initBearingCtlsFrom]'s frames, the ✓✓s and reactions — the ctls `RatchetSessions.sealAnswer` gates (ADR
     * 2026-10.x9fa's 2026-10-29 amendment) — each opened by [reader], their addressee, with [openInitCtl]. The race
     * winner's intro answer carries its init on purpose (rule C closes it at the loser, ADR 2026-10.4mjm) and is left out.
     * Every such ctl must open: one that does not would otherwise be no ✓✓ by default, and the oracle would pass blind.
     */
    suspend fun initBearingAnswersFrom(
        author: LabNode,
        reader: LabNode,
    ): List<String> {
        val ids = initBearingCtlsFrom(author).toSet()
        return forwardStore
            .liveFrames(now())
            .filter { it.envelope.id in ids && it.envelope.recipientId == reader.nodeId }
            .filter { frame ->
                val ctl = checkNotNull(reader.openInitCtl(frame.envelope, author)) { "${reader.name} cannot open ${frame.envelope.id}" }.ctl
                ctl == MessageContent.CTL_RECEIPT || ctl == MessageContent.CTL_REACTION
            }.map { it.envelope.id }
    }

    /**
     * What [env], an init-bearing DM-form frame [author] sealed to this node, says — opened from nothing: a fresh session
     * service over an empty store answers the X3DH init with this node's identity and prekeys alone, so it reads the frame
     * however often this node's own ratchet has consumed it, and commits nothing anywhere. Null when it does not open.
     */
    suspend fun openInitCtl(
        env: RelayEnvelope,
        author: LabNode,
    ): MessageContent? {
        val enc = WireCodec.decodePayload<ChatContent>(env.payload)?.enc ?: return null
        val header = enc.r?.takeIf { it.init != null } ?: return null
        val ik = peer(author)?.pubKey?.let { PublicKeyBundle.decode(it) }?.dhPublicKey() ?: return null
        val aad = MessageCrypto.header(env.id, env.senderId, env.sentAt, env.recipientId.orEmpty())
        val nonce = enc.nonce.takeIf { enc.v != EncEnvelope.VERSION_DM_V3 }
        val fresh =
            RatchetSessions(
                store = MemoryRatchetStore(),
                dhIdentityPriv = keyStore::dhIdentityPrivate,
                spkPrivFor = keyStore::prekeyPrivFor,
            )
        val opened =
            fresh.peekOpen(
                nodeId,
                author.nodeId,
                ik,
                header,
                nonce,
                enc.ct,
                aad,
                now(),
                env.sentAt,
            ) as? RatchetEngine.OpenOutcome.Opened
        return opened?.let {
            if (enc.v ==
                EncEnvelope.VERSION_DM_V3
            ) {
                MessageContentV2.decode(it.plaintext)
            } else {
                MessageContent.decode(it.plaintext)
            }
        }
    }

    /**
     * The ctls [author] sealed to [to] that this node custodies, a reset aside: frames with no message row on the author's
     * side (a ✓✓, a reaction, a profile) and no `FLAG_RESET` — what a signed ✓✓ leaves behind once it is sealed.
     */
    suspend fun ctlsFromTo(
        author: LabNode,
        to: LabNode,
    ): Set<String> =
        forwardStore
            .liveFrames(now())
            .filter { it.envelope.senderId == author.nodeId && it.envelope.recipientId == to.nodeId && it.envelope.type == FrameType.CHAT }
            .filter { frame ->
                val r = WireCodec.decodePayload<ChatContent>(frame.envelope.payload)?.enc?.r
                (r == null || r.flags and RatchetHeader.FLAG_RESET == 0) && author.messages.find(frame.envelope.id) == null
            }.mapTo(HashSet()) { it.envelope.id }

    /**
     * What [frame], a DM-form ctl [author] sealed to this node, says — opened by a peek on this node's ratchet, which
     * commits nothing (`RatchetSessions.peekOpen`), so its key is still there for the real open. Peek while the frame is
     * held off this node (`LabTransport.held`): once it is delivered, its key is spent and this answers null.
     */
    suspend fun peekDmCtl(
        frame: WireEnvelope,
        author: LabNode,
    ): MessageContent? {
        val env = WireCodec.decodeEnvelope(frame.signed) ?: return null
        val enc = WireCodec.decodePayload<ChatContent>(env.payload)?.enc ?: return null
        val header = enc.r ?: return null
        val ik = peer(author)?.pubKey?.let { PublicKeyBundle.decode(it) }?.dhPublicKey() ?: return null
        val aad = MessageCrypto.header(env.id, env.senderId, env.sentAt, env.recipientId.orEmpty())
        val nonce = enc.nonce.takeIf { enc.v != EncEnvelope.VERSION_DM_V3 }
        val peek =
            RatchetSessions(
                store = RatchetRepository(db.ratchetDao()),
                dhIdentityPriv = keyStore::dhIdentityPrivate,
                spkPrivFor = keyStore::prekeyPrivFor,
            ).peekOpen(nodeId, author.nodeId, ik, header, nonce, enc.ct, aad, now(), env.sentAt)
        val opened = peek as? RatchetEngine.OpenOutcome.Opened ?: return null
        return if (enc.v ==
            EncEnvelope.VERSION_DM_V3
        ) {
            MessageContentV2.decode(opened.plaintext)
        } else {
            MessageContent.decode(opened.plaintext)
        }
    }

    /** How many skipped DM ratchet keys this node holds, every peer together — what a never-opened signed copy leaves. */
    suspend fun skippedDmKeys(): Int = db.ratchetDao().countSkippedKeys()

    /**
     * Whether [peer]'s receive chain has reached every frame this node has sealed to it in its current send epoch (that
     * epoch only), under the root that sealed it. Read before [skippedDmKeys] is a verdict: a frame sealed ahead of another
     * can land behind it, and the key the later one banks for it on arrival stands until it lands. A re-root since the last
     * seal (a lost race, a replacement, a reclaim) moves that root to `prevRoot` and clears the send chain, leaving the
     * send epoch and count on what it sealed.
     */
    suspend fun sealsReached(peer: LabNode): Boolean {
        val mine = db.ratchetDao().session(peer.nodeId) ?: return true
        if (mine.sendCount == 0) return true
        val sealedUnder = if (mine.sendChainKey == null) mine.prevRoot else mine.root
        val tag = RatchetCrypto.rootTag(sealedUnder ?: return true)
        val chain =
            peer.db
                .ratchetDao()
                .recvEpochs(nodeId, mine.sendEpoch)
                .firstOrNull { it.rootTag == tag }
        return chain != null && chain.next >= mine.sendCount
    }

    /** The `lora_direct_seen` mark for [frameId] (ADR 2026-10.x9fa), or null. */
    suspend fun loraSeen(frameId: String) = db.loraDirectSeenDao().find(frameId)

    /** Deletes [messageId] from this phone only, as the chat's long-press Delete does (`LocalMessageDelete`). */
    suspend fun deleteLocally(messageId: String) {
        val hash = messages.find(messageId)?.attachmentHash
        LocalMessageDelete(messages, reactionStore, receipts, blobs, PinRepository(db.pinDao(), db)).delete(messageId, hash)
    }

    /** How many `lora tx <label>…` lines this boot logged — what the board actually put on the air. */
    fun loraTx(label: String): Int = loraLog.count { it.startsWith("lora tx $label") }

    /**
     * 1 once this node's board has put frame [id] on the air, else 0 — a `tryAwait` count. Live is a
     * `lora tx <live>` line past the [liveBefore] a scenario read before the frame existed (the fan-out's label names
     * the type, never the id); a re-offer or a re-probe names the id (`lora tx reoffer:<id>`, `lora tx reprobe:<id>`).
     * The bridge's backfill that used to be a third road left with the bridge (ADR 2026-10.rp3s).
     */
    fun loraAired(
        id: String,
        live: String,
        liveBefore: Int = 0,
    ): Int = if (loraTx(live) > liveBefore || loraTx("reoffer:$id") > 0 || loraTx("reprobe:$id") > 0) 1 else 0

    /**
     * Who reacted with what on [messageId], as (reactor, emoji): the stored rows, before any screen's reactor filter. A
     * retraction is a tombstone and is not listed.
     */
    suspend fun reactions(messageId: String): Set<Pair<String, String>> =
        reactionStore
            .observeReactions()
            .first()
            .filter { r -> r.messageId == messageId }
            .mapNotNull { r -> r.emoji?.let { r.reactorNodeId to it } }
            .toSet()

    /**
     * Who reacted with what on [messageId] as the chat screen draws [conversationId]: [reactions] after the thread's
     * reactor filter (`ReactionRepository.observeReactionsIn`), so a row stored from outside the thread is not listed.
     */
    suspend fun shownReactions(
        conversationId: String,
        messageId: String,
    ): Set<Pair<String, String>> =
        reactionStore
            .observeReactionsIn(conversationId, nodeId)
            .first()
            .filter { r -> r.messageId == messageId }
            .mapNotNull { r -> r.emoji?.let { r.reactorNodeId to it } }
            .toSet()

    /** The group row as this node holds it, or null. */
    suspend fun group(groupId: String): GroupEntity? = groups.find(groupId)

    /**
     * Issues [payload] as this node's scope config for [conversationId] — a peer's node id or a group's id
     * (`MeshManager.sendScopeConfig`, docs/SPOOL_PROTOCOL.md §5). True when it was sealed and flooded.
     */
    suspend fun sendScopeConfig(
        conversationId: String,
        payload: ScopeConfigPayload,
    ): Boolean = manager.sendScopeConfig(conversationId, payload)

    /**
     * The scope config [conversationId] runs on here, with the conversation id blanked: a DM's is the *peer's* id on
     * each side, so two nodes holding the same config compare equal only without it.
     */
    suspend fun scopeConfig(conversationId: String): ScopeConfig? = manager.scopeConfigs.winning(conversationId)?.copy(conversationId = "")

    /**
     * The versions of every scope-config row this node holds for [conversationId], eligible or deferred, [issuer]'s alone
     * when given: what a node whose clock runs behind has stored but cannot read yet, or the proof that a peer's row
     * landed beside our own.
     */
    suspend fun heldScopeConfigs(
        conversationId: String,
        issuer: LabNode? = null,
    ): Set<Int> =
        db
            .scopeConfigDao()
            .configsOf(conversationId)
            .filter { issuer == null || it.issuer == issuer.nodeId }
            .mapTo(HashSet()) { it.version }

    /** Drops every scope-config row this node holds for [conversationId]: a restore from before them, or rows lost. */
    suspend fun forgetScopeConfigs(conversationId: String) {
        val dao = db.scopeConfigDao()
        dao.configsOf(conversationId).forEach { dao.deleteIssuer(conversationId, it.issuer) }
    }

    /**
     * Whether this node holds a committed receive chain for [sender]'s messages in [groupId] — a seed adopted
     * *and* committed. `groupSeedsAdopted` moves inside the seed's ratchet transaction, before it commits, so a
     * restart in that gap rolls the chain back while the counter says adopted.
     */
    suspend fun holdsGroupChainFrom(
        groupId: String,
        sender: LabNode,
    ): Boolean =
        db.useReaderConnection { connection ->
            connection.usePrepared("SELECT 1 FROM group_recv_chains WHERE groupId = ? AND senderId = ? LIMIT 1") {
                it.bindText(1, groupId)
                it.bindText(2, sender.nodeId)
                it.step()
            }
        }

    /**
     * What every member must agree on about a group: who is in, who left, the name and the photo. Not
     * `nameUpdatedAt` — the renamer stamps it from the wall clock and everyone else from the frame, so it
     * legitimately differs by a few milliseconds.
     */
    suspend fun groupShape(groupId: String): GroupShape? =
        group(groupId)?.let {
            GroupShape(
                members = GroupMembersStore.decode(it.members).toSet(),
                departed = GroupMembersStore.decode(it.departed).toSet(),
                name = it.name,
                photoHash = it.photoHash,
                photoUpdatedAt = it.photoUpdatedAt,
                left = it.left,
            )
        }

    private suspend fun row(
        conversationId: String,
        messageId: String,
    ): MessageEntity? = messages.observeNewestMessages(conversationId, MeshLab.WINDOW).first().firstOrNull { it.id == messageId }

    /** Whether the bytes behind the message's attachment are held here (true for a message that has none). */
    suspend fun attachmentHeld(
        conversationId: String,
        messageId: String,
    ): Boolean {
        val hash = row(conversationId, messageId)?.attachmentHash ?: return true
        return blobs.exists(hash)
    }

    /** Whether the blob [hash] is held here, whether or not a row names it — a carried attachment's included. */
    suspend fun holdsBlob(hash: String): Boolean = blobs.exists(hash)

    /** The playing time this node's row for the voice note [messageId] shows, or null: undescribed, or no row. */
    suspend fun voiceDurationOf(
        conversationId: String,
        messageId: String,
    ): Int? = row(conversationId, messageId)?.voiceDurationMs

    /** Whether screening here flagged the blob [hash] — an avatar or a group photo, which no message row names. */
    suspend fun imageFlagged(hash: String): Boolean = db.blobVerdictDao().find(hash)?.flagged == true

    /** The content hash the message's row names (the ciphertext hash for a DM or a group), or null. */
    suspend fun attachmentHash(
        conversationId: String,
        messageId: String,
    ): String? = row(conversationId, messageId)?.attachmentHash

    /** The key the message's row opens its attachment with, or null — a room picture, or a key-less forward of one. */
    suspend fun attachmentKey(
        conversationId: String,
        messageId: String,
    ): String? = row(conversationId, messageId)?.attachmentKey

    /** Whether screening here has reached a verdict on the message's attachment. */
    suspend fun attachmentScreened(
        conversationId: String,
        messageId: String,
    ): Boolean {
        val hash = row(conversationId, messageId)?.attachmentHash ?: return false
        return db.blobVerdictDao().find(hash) != null
    }

    /** Whether screening here flagged the message's attachment. */
    suspend fun attachmentFlagged(
        conversationId: String,
        messageId: String,
    ): Boolean {
        val hash = row(conversationId, messageId)?.attachmentHash ?: return false
        return db.blobVerdictDao().find(hash)?.flagged == true
    }

    /** The attachment's plaintext as this node can read it (opened with the sealed key for a DM or a group). */
    suspend fun attachmentPlain(
        conversationId: String,
        messageId: String,
    ): ByteArray? {
        val row = row(conversationId, messageId) ?: return null
        val hash = row.attachmentHash ?: return null
        val stored = blobs.bytes(hash) ?: return null
        val key = row.attachmentKey ?: return stored
        return AttachmentCrypto.open(stored, b64d(key))
    }

    /** [peer]'s row on this node: name, status, flag, avatar and the profile version they were last seen at. */
    suspend fun peer(peer: LabNode): PeerEntity? = peers.find(peer.nodeId)

    /** How many badge rows this node stores for [peer], verified or not. */
    suspend fun badgeRowsFor(peer: LabNode): Int = peers.observeBadges().first().count { it.nodeId == peer.nodeId }

    /** The badge ids this node would draw on [peer]'s avatar now: its stored rows, verified at its own clock. */
    suspend fun badgesShownFor(peer: LabNode): List<String> =
        PeerBadges
            .verifyAll(peers.observeBadges().first(), now() / 1_000, listOf(BadgeKeys.RFC8032_TEST1))[peer.nodeId]
            ?.map { it.b }
            .orEmpty()

    /** How this node presents [peer], in the fields a profile carries; null without a row. */
    suspend fun presentationOf(peer: LabNode): Presentation? =
        peer(peer)?.let { Presentation(it.name, it.status, it.openToChat, it.avatarHash, it.updatedAt) }

    /** How this node presents itself — what every other node's [presentationOf] must converge on. */
    suspend fun ownPresentation(): Presentation =
        Presentation(
            settings.displayName.first(),
            settings.status.first(),
            settings.openToChat.first(),
            settings.ownAvatarHash.first(),
            // The version peers hold: past the cleartext one when a badge-only change (ADR 2026-10.r99s) or a MeshCore claim
            // change (ADR 2026-11.gsqu, Stage 4) was published since.
            maxOf(settings.profileVersion.first(), badges.sealedVersion.first(), meshcoreClaims.sealedVersion.first()),
        )

    /** The DM session with [peer] as Diagnostics lists it, or null when this node holds no row for them. */
    suspend fun session(peer: LabNode): RatchetPeerState? = manager.ratchetState().firstOrNull { it.peerId == peer.nodeId }

    /** Live custody rows addressed by their sender to themselves — always a bug (the self-pin loop's signature). */
    suspend fun selfAddressedCustody(): List<String> =
        forwardStore
            .liveFrames(now())
            .filter { it.envelope.recipientId != null && it.envelope.recipientId == it.envelope.senderId }
            .map { it.envelope.id }

    /** The status-notice kinds in [conversationId], oldest first (`MessageEntity.KIND_*`). */
    suspend fun notices(conversationId: String): List<Int> =
        messages
            .observeNewestMessages(conversationId, MeshLab.WINDOW)
            .first()
            .filter { it.kind != MessageEntity.KIND_NORMAL }
            .sortedBy { it.sentAt }
            .map { it.kind }

    /** The status notice [id] in [conversationId] as this node holds it — its subject and `sentAt` — or null. */
    suspend fun notice(
        conversationId: String,
        id: String,
    ): MessageEntity? =
        messages
            .observeNewestMessages(conversationId, MeshLab.WINDOW)
            .first()
            .firstOrNull { it.id == id && it.kind != MessageEntity.KIND_NORMAL }

    /** Where the intro toward [peer] stands, or null when none is pending. */
    suspend fun introState(peer: LabNode): IntroState? = manager.introState(peer.nodeId).first()

    /**
     * Whether this node's intro driver answers an init from [peer] (ADR 2026-11.sc3w): not blocked, and their DM accepted
     * or they share a group this node accepts. The third clause of the gate, a row this node ever sealed on, is the
     * oracle's own `sendEpoch == 0` test (`LabSessionOracle.heldAnswer`).
     */
    suspend fun answersInitsFrom(peer: LabNode): Boolean {
        if (peer.nodeId in settings.blockedNodeIds.first()) return false
        val acceptance = AcceptanceSnapshot.of(settings, peers, messages, nodeId)
        if (acceptance.isAccepted(peer.nodeId)) return true
        return groups.active().any { acceptance.isAccepted(it.groupId) && peer.nodeId in GroupMembersStore.decode(it.members) }
    }

    /** Who stands asking this node to add them back (ADR 2026-11.sc3w), as Message Requests lists them. */
    suspend fun contactRequesters(): Set<String> =
        settings.contactRequests.standing
            .first()
            .mapTo(HashSet()) { it.nodeId }

    /** Dismisses [peer]'s request to be added back, as Message Requests' Dismiss does. */
    suspend fun dismissRequest(peer: LabNode) = settings.contactRequests.dismiss(peer.nodeId, now())

    /** The DM scope root this node exports for [peer] (`RatchetSessions.exportedRoots`), or null when it exports none. */
    suspend fun dmExportRoot(peer: LabNode): ByteArray? =
        ratchetSessions.exportedRoots().firstOrNull { it.peerId == peer.nodeId }?.pairwiseRoot

    /** The export root of [peer]'s relay unit anchor on this node (the session-set contract §11), or null. */
    suspend fun unitAnchorRoot(peer: LabNode): ByteArray? =
        ratchetSessions
            .exportOf(peer.nodeId)
            ?.sessions
            ?.firstOrNull { it.unitIndex == 0 }
            ?.exportRoot

    /** The open order at the newest first open under [peer]'s session whose id reads [sessionId], or null. Read-only. */
    suspend fun lastOpenSeqOfSession(
        peer: LabNode,
        sessionId: String,
    ): Long? =
        sessionSetWith(peer)
            ?.set
            ?.sessions
            ?.firstOrNull { it.id.toString() == sessionId }
            ?.lastOpenSeq

    /** [peer]'s open order on this node (`PeerSessions.openSeq`, revision 118), or null with none yet. Read-only. */
    suspend fun openSeqWith(peer: LabNode): Long? = sessionSetWith(peer)?.set?.openSeq

    /** [peer]'s entry of `RatchetSessions.exportedRoots`, or null when this node exports none for it. Read-only. */
    suspend fun exportedRootsFor(peer: LabNode): RatchetSessions.ExportedRoots? =
        ratchetSessions.exportedRoots().firstOrNull { it.peerId == peer.nodeId }

    /** Every DM scope root this node exports with [peer]: each held session's for a set peer (§11), else the one root. */
    suspend fun dmExportRoots(peer: LabNode): List<ByteArray> =
        ratchetSessions
            .exportedRoots()
            .firstOrNull { it.peerId == peer.nodeId }
            ?.let { exported ->
                exported.sessions.map { it.exportRoot }.ifEmpty { listOf(exported.pairwiseRoot) }
            }.orEmpty()

    /**
     * Scans [card] as Add contact's scanner does on a `VERIFIED` result (`AddContactViewModel.onScanned`): pins the key and
     * marks it verified, then registers the intro that asks the code's owner to add us back (ADR 2026-11.sc3w).
     */
    suspend fun scanCode(card: String) {
        val parsed = checkNotNull(ContactCard.parse(card) as? ContactCard.Parsed.Card) { "$name could not scan the code" }
        val existing = peers.find(parsed.nodeId)
        when (existing?.pubKey) {
            null -> peers.upsert((existing ?: PeerEntity(parsed.nodeId)).copy(pubKey = parsed.bundle, verified = true))
            parsed.bundle -> peers.setVerified(parsed.nodeId, true)
            else -> error("$name holds another key for ${parsed.nodeId}")
        }
        ContactImporter(peers, settings, identity, manager, internetPlane = spool != null).registerScanned(parsed.nodeId)
    }

    private companion object {
        /** Our re-seals held for the link (#434): device-local, so a restore leaves them out ([restoreFromBackup]). */
        const val HELD_RESEALS = "held_reseals"
        const val IMAGE_MIME = "image/jpeg"
        const val VIDEO_MIME = "video/mp4"
        const val LORA_LOG_LINES = 24
        const val SCOPE_JOIN_MS = 5_000L

        /**
         * The manager's private [ForwardSync], whose waiting credits the lab reads. Reflection because the change that added
         * it was held to test code; a one-line `internal` read on `MeshManager` would replace it.
         */
        val FORWARD_SYNC_FIELD: java.lang.reflect.Field =
            MeshManager::class.java.getDeclaredField("forwardSync").apply { isAccessible = true }

        /** The manager's private [InboundPipeline], for [LabNode.evictPqKeysOf]'s note of the evicted id; as [FORWARD_SYNC_FIELD]. */
        val PIPELINE_FIELD: java.lang.reflect.Field =
            MeshManager::class.java.getDeclaredField("pipeline").apply { isAccessible = true }

        /** The manager's private held store ([HeldReceipts]), for [LabNode.heldBoundState]; as [FORWARD_SYNC_FIELD]. */
        val HELD_FIELD: java.lang.reflect.Field =
            MeshManager::class.java.getDeclaredField("held").apply { isAccessible = true }

        /** The held store's `keptAtTrim`, the authors its last trim read as kept. */
        val HELD_KEPT_FIELD: java.lang.reflect.Field =
            HeldReceipts::class.java.getDeclaredField("keptAtTrim").apply { isAccessible = true }

        /** The held store's `keepSetUnread`: its last trim promoted no one. */
        val HELD_UNREAD_FIELD: java.lang.reflect.Field =
            HeldReceipts::class.java.getDeclaredField("keepSetUnread").apply { isAccessible = true }

        /** The pipeline's `downgradeClock`, which [LabLimits.downgradeOnLabClock] points at the node's lab clock. */
        val DOWNGRADE_CLOCK_FIELD: java.lang.reflect.Field =
            InboundPipeline::class.java.getDeclaredField("downgradeClock").apply { isAccessible = true }

        /** The text classifier's answer to words it minds, under [flaggedText]. */
        val FLAGGED_TEXT = TextVerdict(allowed = false, category = TextVerdict.Category.TOXICITY, score = 0.99f)

        /** The classifier's answer to a picture it minds, under [picturesExplicit]. */
        val EXPLICIT = ImageVerdict(allowed = false, score = 0.99f)

        /** The LoRa log lines worth reading on a failure — the radio's own traffic, not the bridge loop's bookkeeping. */
        val LORA_LOG_KEYS = listOf("rx ", "ready", "direct", "fanout:", "resend", "probe", "too long", "drop", "stale")

        /** The frame id in the key engine's `presence keys sealed to <peer>: frame <id>, <n> generations` debug line. */
        val PRESENCE_KEY_FRAME = Regex("""presence keys sealed to \S+: frame (\S+),""")
    }
}

/** A peer as a profile presents them — the fields every other node's row must converge on. */
data class Presentation(
    val name: String,
    val status: String,
    val openToChat: Boolean,
    val avatarHash: String?,
    val version: Long,
)

/** The part of a group row every member must hold alike (see [LabNode.groupShape]). */
data class GroupShape(
    val members: Set<String>,
    val departed: Set<String>,
    val name: String,
    val photoHash: String?,
    val photoUpdatedAt: Long,
    val left: Boolean,
)

/**
 * Whether [a] presents [b] as [b] presents itself. The differences allowed are an avatar [a]'s screening refused with
 * content filtering on (#109) and one longer than a receiver takes as a face (`FileIntake.MAX_AVATAR_BYTES`, #234):
 * [a] must not show it, and keeps whatever it showed before.
 */
private suspend fun presentsAsItIs(
    a: LabNode,
    b: LabNode,
    sealed: MeshLab.SealedCopy? = null,
): Boolean {
    val held = a.presentationOf(b) ?: return false
    // The key the newest copy sealed to [a] carried, which the presentation does not show (the 5b-1 mesh-lab review).
    if (sealed != null && a.peer(b)?.meshcoreKey != sealed.meshcoreKey) return false
    val own = expectedPresentation(a, b, sealed?.version)
    val avatar = own.avatarHash
    val flagged = avatar != null && a.settings.contentFilteringEnabled.first() && a.imageFlagged(avatar)
    val overCeiling = avatar != null && (b.blobs.sizes(listOf(avatar))[avatar] ?: 0L) > FileIntake.MAX_AVATAR_BYTES
    val refused = flagged || overCeiling
    return if (refused) held.avatarHash != avatar && held.copy(avatarHash = null) == own.copy(avatarHash = null) else held == own
}

/**
 * How [a] should hold [b]: [b]'s own presentation, at the version [a] can have been told. A spared session holds it at the
 * newest version [b] sealed it ([sealedVersion], ADR 2026-11.gsqu, Stage 5b-1). And [b] seals its profile only to the
 * sessions it exports (ADR 2026-11.sc3w): a stranger whose init [b] holds unanswered gets the cleartext profile alone, so
 * it holds [b] at the cleartext version past a sealed-only one (a badge's).
 */
private suspend fun expectedPresentation(
    a: LabNode,
    b: LabNode,
    sealedVersion: Long?,
): Presentation {
    val newest = b.ownPresentation()
    if (sealedVersion != null) return if (sealedVersion < newest.version) newest.copy(version = sealedVersion) else newest
    val cleartext = b.settings.profileVersion.first()
    return if (newest.version > cleartext && b.dmExportRoot(a) == null) newest.copy(version = cleartext) else newest
}

/** The coding rate every lab MeshCore board reports: 4/5 (the denominator). */
private const val LAB_CR = 5

// Peer updates in the lab (ADR 2026-11.29m7): a phone's API level for the eligibility rule, and the coordinator's timers
// shrunk so a scenario's dwell and ask take a moment rather than half a minute.
private const val LAB_SDK = 34
private val LAB_UPDATE_TIMINGS = UpdateTimings(dwellMs = 300L, announceRetryMs = 300L)

private const val NANOS_PER_MS = 1_000_000L

/** The MeshCore session's own backoff (`MeshcoreSession.BASE_BACKOFF_MS`, `MAX_BACKOFF_MS`), unless [LabLimits] shortens it. */
private const val MESHCORE_FIELD_BACKOFF_MS = 5_000L
private const val MESHCORE_BACKOFF_MAX_MS = 180_000L

/** `GATT_ERROR`: the status a refused redial reports while a node goes down. */
private const val GATT_ERROR = 133

private val FRAG_ID_SOURCE = java.security.SecureRandom()

/** Production's fragment-id draw (`LoraMeshTransport.fragIds`): SecureRandom over the 16-bit id. */
private fun secureFragId(): Int = FRAG_ID_SOURCE.nextInt(LoraMeshTransport.FRAG_ID_MASK + 1)

/**
 * [inner]'s dials on [air]'s serial context: a new [FakeNusChannel] joins its board's interfaces there, never beside a
 * delivery iterating them, and leaves them there too ([SerialChannel]). The power poll inside a dial suspends, so it holds
 * nothing. `FakeNusChannel.write` hops on its own.
 */
private class SerialDialer(
    private val inner: FakeMeshcoreDialer,
    private val air: FakeMeshcoreAir,
) : MeshcoreDialer by inner {
    override suspend fun dial(
        address: String,
        mode: app.getknit.knit.mesh.lora.DialMode,
        timeoutMs: Long,
    ): NusDialResult =
        when (val r = withContext(checkNotNull(air.serial)) { inner.dial(address, mode, timeoutMs) }) {
            is NusDialResult.Opened -> r.copy(channel = SerialChannel(r.channel as FakeNusChannel, air))
            else -> r
        }
}

/** [inner], closed on [air]'s serial context: the session closes its channel from its own thread. */
private class SerialChannel(
    private val inner: FakeNusChannel,
    private val air: FakeMeshcoreAir,
) : NusChannel by inner {
    override fun close() {
        air.scope.launch(checkNotNull(air.serial)) { air.confined { inner.close() } }
    }
}

/** Runs [block] on [this] air's serial context, as one of its own bodies: how a scenario edits a MeshCore topology. */
internal suspend fun <T> FakeMeshcoreAir.meshcoreEdit(block: FakeMeshcoreAir.() -> T): T = snapshot { confined { block() } }

/**
 * [assertConverged]'s custody leg: [across] holding one live id set (`liveFingerprint` parity), or, with [across] null for
 * a scenario the row cap binds, every one of [stores] at or under its cap ([LabNode.custodyCap]) instead.
 */
private suspend fun MeshLab.assertCustodyAgrees(
    stores: List<LabNode>,
    across: List<LabNode>?,
    timeoutMs: Long,
) {
    if (across == null) {
        stores.forEach { n ->
            val held = n.custodyIds().size
            assertTrue("${n.name} holds $held custody rows, past its cap of ${n.custodyCap}", held <= n.custodyCap)
        }
        return
    }
    val custodied = tryAwait(1, timeoutMs) { if (across.map { it.custodyFingerprint() }.distinct().size == 1) 1 else 0 }
    val rows = across.map { n -> "  ${n.name}: ${n.custodyIds().sorted()}" }.joinToString("\n")
    assertTrue("custody did not converge across ${across.map { it.name }} within ${timeoutMs}ms:\n$rows\n${report(stores)}", custodied)
}

/** The carry reader a node's repository reads: its ledger, or with [zeroSpread] the ledger with no spread ([ZeroSpread]). */
private fun custodyReader(
    ledger: CarryLedger,
    zeroSpread: Boolean,
): CarryReader = if (zeroSpread) ZeroSpread(ledger) else ledger

/**
 * [ledger] as the repository reads it with [LabLimits.custodyZeroSpread]: its held-set events still reach it, so the serve
 * order's rosters, the memo and the credits work as they do on a phone, while the cap's snapshot reads no holders and
 * orders the largest bucket by `(sentAt, id)` alone (key 2 of the custody-carry-policy contract's §5 off).
 */
private class ZeroSpread(
    private val ledger: CarryLedger,
) : CarryReader by ledger {
    override fun snapshot(
        newcomer: String,
        source: String?,
    ): CarrySnapshot = CarrySnapshot.EMPTY
}

/** One beacon the mesh handed a lab node's group call layer: who sent it, on which group, and what it said. */
data class HeardBeacon(
    val sender: String,
    val groupId: String,
    val sid: String,
    val phase: Int,
    val kid: Int,
)

/**
 * Waits until [a] and [b] hold each other's ✓✓ for every DM between them, a minute of lab clock at a time, as the field
 * gets a lost ✓✓ back: on a paced re-answer (one frame per peer per minute, the session-set contract §4) or once 8hn6's
 * floor lets an exact copy draw it again. Each round drains [b] then [a] and waits [waitMs] on the wall for the ticks;
 * else one more minute passes (the clock, then each side's 60 s pass), up to [minutes] of them.
 */
suspend fun MeshLab.awaitTicksOverPacedMinutes(
    a: LabNode,
    b: LabNode,
    minutes: Int = PACED_TICK_MINUTES,
    waitMs: Long = PACED_TICK_WAIT_MS,
) {
    var ticked = false
    var passed = 0
    while (!ticked && passed++ <= minutes) {
        withContext(Dispatchers.Default) {
            b.transport.awaitInboundDrained()
            a.transport.awaitInboundDrained()
        }
        ticked =
            tryAwait(1, timeoutMs = waitMs) {
                val missing = a.missingAcks(a.dmWith(b), listOf(a, b)) + b.missingAcks(b.dmWith(a), listOf(a, b))
                if (missing.isEmpty()) 1 else 0
            }
        if (!ticked) {
            clock.advance(PACED_MINUTE_MS)
            a.reoffer()
            b.reoffer()
        }
    }
    assertTrue("the ✓✓s between ${a.name} and ${b.name} never all landed\n${report(listOf(a, b))}", ticked)
}

/**
 * [awaitTicksOverPacedMinutes]'s defaults: a minute past the re-answer pace's (`InboundPipeline.RE_ANSWER_MS`),
 * the minutes a lost ✓✓ may take (past 8hn6's 15 min floor, `DmReAckLedger.FLOOR_MS`), and each round's wall wait.
 */
internal const val PACED_MINUTE_MS = 61_000L
internal const val PACED_TICK_MINUTES = 18
internal const val PACED_TICK_WAIT_MS = 5_000L

/** A node's backup taken at one moment ([LabNode.snapshotBackup]): per carried table its columns and rows, and the stripped settings. */
class BackupSnapshot internal constructor(
    internal val tables: Map<String, Pair<List<String>, List<List<Any?>>>>,
    internal val settings: androidx.datastore.preferences.core.Preferences,
)
