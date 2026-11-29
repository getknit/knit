package app.getknit.knit.debug

import android.content.Intent
import android.os.Build
import app.getknit.knit.BuildConfig
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.message.TransferRecord
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.mesh.MeshController
import app.getknit.knit.mesh.protocol.AppUpdatePayload
import app.getknit.knit.transfer.OfferOutcome
import app.getknit.knit.transfer.TransferManager
import app.getknit.knit.update.AndroidAppBuild
import app.getknit.knit.update.AppBuild
import app.getknit.knit.update.AskOutcome
import app.getknit.knit.update.AskState
import app.getknit.knit.update.InstallState
import app.getknit.knit.update.PeerUpdates
import app.getknit.knit.update.UpdateEligibility
import app.getknit.knit.update.UpdateHint
import app.getknit.knit.update.UpdateInstaller
import app.getknit.knit.update.UpdateStaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import java.util.Locale

/**
 * `…debug.UPDATE`: Knit's own update between nearby contacts (ADR 2026-11.29m7, `BuildConfig.PEER_UPDATE`) with no chat
 * on screen. Each op makes the call the chat's `PeerUpdateViewModel` makes for the same tap; the direct-transfer
 * disclosure is skipped, as `XFER` skips it, and `consented` reports where it stands.
 *
 * - `state` (the default): this phone's build ([AndroidAppBuild.local]), the install grant and free space, what each
 *   contact announced ([PeerUpdates.heard]) with whether it makes a hint here and why not, this phone's asks and the
 *   contacts' asks of it, when this phone last announced to each, and the staged and installing updates.
 * - `ask --es peer <id>`: the hint's Ask. Refused `noHint` when the chat would show none ([PeerUpdates.hintFor], less a
 *   version the person closed), `needsGrant` without "Install unknown apps", `noSpace` without room for the announced
 *   size; otherwise [PeerUpdates.ask]'s [AskOutcome].
 * - `send --es peer <id>`: the band's Send, [PeerUpdates.claim] then [TransferManager.offerApp]; the reply's `id` is the
 *   transfer, which `XFER` follows. An offer that cannot start declines the request as busy, as the band does.
 * - `notnow --es peer <id>`: the band's Not now ([PeerUpdates.decline], which keeps that contact quiet for an hour).
 * - `install --es id <transferId>`: a staged card's Install and restart ([UpdateInstaller.install]). Android asks for a
 *   confirm unless Knit is already the installer of record (API 31+, `USER_ACTION_NOT_REQUIRED`), so from a phone's
 *   second peer update on it can finish with no tap.
 */
internal object UpdateBridge : KoinComponent {
    private const val EXTRA_OP = "op"
    private const val EXTRA_PEER = "peer"
    private const val EXTRA_ID = "id"
    private const val GRANT_HINT = "adb shell appops set app.getknit.knit REQUEST_INSTALL_PACKAGES allow"

    suspend fun handle(intent: Intent): JSONObject {
        if (!BuildConfig.PEER_UPDATE) return reply("error", "this build has no peer updates (BuildConfig.PEER_UPDATE)")
        val updates = get<PeerUpdates>()
        val op = intent.getStringExtra(EXTRA_OP) ?: "state"
        if (op == "state") return state(updates)
        if (op == "install") return install(intent.getStringExtra(EXTRA_ID)?.trim())
        val peer =
            intent.getStringExtra(EXTRA_PEER)?.trim()?.takeIf { it.isNotEmpty() }
                ?: return reply("error", "missing --es peer <nodeId>")
        return when (op) {
            "ask" -> ask(updates, peer)
            "send" -> send(updates, peer)
            "notnow" -> notNow(updates, peer)
            else -> reply("error", "unknown op: $op (state|ask|send|notnow|install)")
        }
    }

    // The hint's Ask after its disclosure: the install grant and the space (`PeerUpdateViewModel.askNow`), then the ask.
    private suspend fun ask(
        updates: PeerUpdates,
        peer: String,
    ): JSONObject {
        val installer = get<UpdateInstaller>()
        val dismissed = get<SettingsStore>().peerUpdateDismissedVersion.first()
        val build =
            shownHint(updates, peer, dismissed)?.build
                ?: return reply("refused", "noHint").put("why", whyNoHint(updates, peer, dismissed))
        if (!installer.mayInstall()) return reply("refused", "needsGrant").put("hint", GRANT_HINT)
        if (installer.freeBytes() < build.size) return reply("refused", "noSpace").put("size", build.size)
        val outcome = updates.ask(peer)
        val ok = outcome == AskOutcome.Sent || outcome == AskOutcome.Already
        return reply(if (ok) "ok" else "refused", outcome.name)
            .put("outcome", outcome.name)
            .put("versionCode", build.versionCode)
    }

    // The band's Send (`PeerUpdateViewModel.sendNow`).
    private suspend fun send(
        updates: PeerUpdates,
        peer: String,
    ): JSONObject {
        val request =
            updates.claim(peer)
                ?: return reply("refused", "no waiting request from $peer (none, expired, or this build no longer matches)")
        return when (val outcome = get<TransferManager>().offerApp(peer, request.requestId, request.versionCode)) {
            is OfferOutcome.Started -> {
                reply("ok", "offered ${outcome.id}")
                    .put("id", outcome.id)
                    .put("requestId", request.requestId)
                    .put("versionCode", request.versionCode)
            }

            is OfferOutcome.Refused -> {
                updates.decline(peer, AppUpdatePayload.REASON_BUSY, request)
                reply("refused", outcome.refusal.name).put("declined", reasonName(AppUpdatePayload.REASON_BUSY))
            }
        }
    }

    private suspend fun notNow(
        updates: PeerUpdates,
        peer: String,
    ): JSONObject {
        if (peer !in updates.requests.value) return reply("refused", "no waiting request from $peer")
        updates.decline(peer)
        return reply("ok", "declined").put("reason", reasonName(AppUpdatePayload.REASON_NOT_NOW))
    }

    // A staged card's Install and restart: the record the transfer's row keeps, as the card hands it over.
    private suspend fun install(transferId: String?): JSONObject {
        if (transferId.isNullOrEmpty()) return reply("error", "missing --es id <transferId>")
        val row =
            get<MessageRepository>().observeMessage(TransferRecord.rowId(transferId)).first()
                ?: return reply("error", "no transfer row for $transferId")
        val record = TransferRecord.decode(row.body)
        val app = record?.app ?: return reply("error", "transfer $transferId carried no update")
        if (record.outgoing) return reply("error", "transfer $transferId is one this phone sent")
        val state = get<UpdateInstaller>().install(transferId, app)
        return reply(if (state == InstallState.Installing) "ok" else "refused", state.name)
            .put("state", state.name)
            .apply { if (state == InstallState.NeedsGrant) put("hint", GRANT_HINT) }
    }

    @Suppress("LongMethod") // one flat dump
    private suspend fun state(updates: PeerUpdates): JSONObject {
        val installer = get<UpdateInstaller>()
        val staging = get<UpdateStaging>()
        val settings = get<SettingsStore>()
        val local = get<AndroidAppBuild>().local()
        val near = get<MeshController>().neighbors.value.mapTo(HashSet()) { it.nodeId }
        val dismissed = settings.peerUpdateDismissedVersion.first()
        val now = System.currentTimeMillis()
        val heard = JSONArray()
        updates.heard().forEach { (peer, entry) ->
            val (build, at) = entry
            val hint = shownHint(updates, peer, dismissed)
            heard.put(
                buildJson(build)
                    .put("peer", peer)
                    .put("ageMs", now - at)
                    .put("near", peer in near)
                    .put("sameSigner", local?.build?.certPin == build.certPin)
                    .put(
                        "worthAsking",
                        local != null && UpdateEligibility.worthAsking(local.build, build, Build.VERSION.SDK_INT),
                    ).put("hint", hint != null)
                    .put("why", if (hint == null) whyNoHint(updates, peer, dismissed) else JSONObject.NULL)
                    .put("ask", hint?.ask?.let { askJson(it, now) } ?: JSONObject.NULL),
            )
        }
        val asks = JSONObject()
        updates.asks.value.forEach { (peer, ask) -> asks.put(peer, askJson(ask, now)) }
        val requests = JSONObject()
        updates.requests.value.forEach { (peer, r) ->
            requests.put(peer, JSONObject().put("requestId", r.requestId).put("versionCode", r.versionCode).put("ageMs", now - r.at))
        }
        val announced = JSONObject()
        updates.announced().forEach { (peer, at) -> announced.put(peer, now - at) }
        val installs = JSONObject()
        installer.states.value.forEach { (id, s) -> installs.put(id, s.name) }
        val (committed, pending, free) =
            withContext(Dispatchers.IO) { Triple(staging.committedIds(), staging.readPending(), installer.freeBytes()) }
        return reply("ok", "peer updates")
            .put(
                "local",
                local?.let { buildJson(it.build).put("canServe", it.canServe).put("canInstall", it.canInstall) } ?: JSONObject.NULL,
            ).put("mayInstall", installer.mayInstall())
            .put("freeBytes", free)
            .put("consented", settings.directTransferConsented.first())
            .put("dismissedVersion", dismissed)
            .put("near", JSONArray(near.sorted()))
            .put("heard", heard)
            .put("asks", asks)
            .put("requests", requests)
            .put("announcedAgoMs", announced)
            .put("staged", JSONArray(committed.sorted()))
            .put("installs", installs)
            .put(
                "pending",
                pending?.let {
                    JSONObject()
                        .put("transferId", it.transferId)
                        .put("versionCode", it.versionCode)
                        .put("sessionId", it.sessionId)
                        .put("ageMs", now - it.at)
                } ?: JSONObject.NULL,
            )
    }

    // The hint the chat shows (`PeerUpdateViewModel.hint`): [PeerUpdates.hintFor], less a version the person closed.
    private suspend fun shownHint(
        updates: PeerUpdates,
        peer: String,
        dismissed: Long,
    ): UpdateHint? = updates.hintFor(peer).first()?.takeIf { it.build.versionCode > dismissed }

    // Why the chat shows no hint for [peer]: the person's close, else [PeerUpdates.hintFor]'s other inputs, first failing
    // one only. With every one of them passing, what is left is the announce's age (`UpdateTimings.heardTtlMs`).
    private suspend fun whyNoHint(
        updates: PeerUpdates,
        peer: String,
        dismissed: Long,
    ): String {
        val build = updates.heard()[peer]?.first ?: return "nothing heard"
        if (updates.hintFor(peer).first() != null) return "dismissed (version $dismissed and older)"
        val local = get<AndroidAppBuild>().local() ?: return "no local build"
        return when {
            peer !in get<MeshController>().neighbors.value.map { it.nodeId } -> "not near"
            !local.canInstall -> "this build cannot install (Play or split install, or PEER_UPDATE off)"
            build.certPin != local.build.certPin -> "another signer"
            !UpdateEligibility.worthAsking(local.build, build, Build.VERSION.SDK_INT) -> "not worth asking"
            else -> "announce stale"
        }
    }

    private fun buildJson(b: AppBuild): JSONObject =
        JSONObject()
            .put("versionCode", b.versionCode)
            .put("versionName", b.versionName)
            .put("size", b.size)
            .put("minSdk", b.minSdk)
            .put("slim", b.slim)
            .put("certPin", String.format(Locale.ROOT, "%016x", b.certPin))

    private fun askJson(
        ask: AskState,
        now: Long,
    ): JSONObject {
        val o = JSONObject().put("versionCode", ask.build.versionCode)
        return when (ask) {
            is AskState.Waiting -> o.put("state", "waiting").put("requestId", ask.requestId).put("ageMs", now - ask.at)
            is AskState.Answered -> o.put("state", "answered").put("requestId", ask.requestId).put("ageMs", now - ask.at)
            is AskState.Failed -> o.put("state", "failed")
            is AskState.Declined -> o.put("state", "declined").put("reason", reasonName(ask.reason))
            is AskState.Unanswered -> o.put("state", "unanswered")
        }
    }

    private fun reasonName(reason: Int): String =
        when (reason) {
            AppUpdatePayload.REASON_NOT_NOW -> "notNow"
            AppUpdatePayload.REASON_BUSY -> "busy"
            AppUpdatePayload.REASON_GONE -> "gone"
            else -> reason.toString()
        }

    private fun reply(
        status: String,
        message: String,
    ): JSONObject = JSONObject().put("status", status).put("message", message)
}
