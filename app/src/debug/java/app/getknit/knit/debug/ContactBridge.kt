package app.getknit.knit.debug

import android.content.Intent
import app.getknit.knit.contacts.ContactRemover
import app.getknit.knit.contacts.DirectContacts
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.PinRepository
import app.getknit.knit.data.draft.DraftRepository
import app.getknit.knit.data.message.ConversationKind
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.identity.Identity
import app.getknit.knit.ui.contacts.ContactSignals
import app.getknit.knit.ui.contacts.contactStanding
import app.getknit.knit.ui.contacts.observeContactSignals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import org.json.JSONArray
import org.json.JSONObject
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

/**
 * `…debug.CONTACT`: who a peer is to this phone, and the person's own contact actions, with no profile, chat or inbox on
 * screen. Each op makes the call the screen named makes, and nothing here sends: a block, a removal and a request's
 * accept or decline are local decisions (ADR 010, ADR 2026-09.adgd). Every reply ends with the target's standing, read
 * after the op.
 *
 * - `state` (the default) with `--es peer <nodeId>`: the standing by the contacts rule (`contactStanding`): `accepted`,
 *   `commonsAccept`, `verified`, `authoredDm`, the `bindingGroups`, `blocked` / `tagBlocked`, `contact`, `direct` (a
 *   presence-key audience member, `DirectContacts`), `request` (the Message Requests inbox's predicate), `thread`, and
 *   `removal` (what the profile's Remove would do). With `--es conv <g-…>`, a group's request standing. With neither, the
 *   lists: accepted, blocked (and how many device tags), verified, direct, requests.
 * - `accept --es peer|conv <id>`: Message Requests' Accept (also the profile's Message tap).
 * - `decline --es peer|conv <id>`: Message Requests' Delete: the DM thread, or the group row, and the draft. Refused for a
 *   conversation that is not a request.
 * - `block` / `unblock --es peer <id>`: the profile's Block (the device tag with it, and their pins) and Unblock.
 * - `remove --es peer <id>`: the profile's Remove contact ([ContactRemover.remove]); refused where the profile offers no
 *   Remove (`removal` `notOffered`) or only explains it (`groupsOnly`).
 * - `verify` / `unverify --es peer <id>`: the profile's mark as verified and its undo, on a peer this phone holds a row for.
 */
internal object ContactBridge : KoinComponent {
    private const val EXTRA_OP = "op"
    private val PEER_OPS = setOf("block", "unblock", "remove", "verify", "unverify")

    @Suppress("CyclomaticComplexMethod", "ReturnCount") // a flat dispatch over the ops
    suspend fun handle(intent: Intent): JSONObject {
        val op = intent.getStringExtra(EXTRA_OP) ?: "state"
        val id = (intent.getStringExtra("peer") ?: intent.getStringExtra("conv"))?.trim()?.takeIf { it.isNotEmpty() }
        val me = get<Identity>().nodeId()
        if (id == null) {
            return if (op == "state") overview(me) else reply("error", "missing --es peer <nodeId> (or --es conv <g-…>)")
        }
        if (id == me) return reply("error", "that is this phone")
        // A person or a group as the app reads an id (`Conversations.kindFor`), never a room: fixture and seeded peers
        // carry ids shorter than a minted node id, and the screens act on them all the same.
        val kind = Conversations.kindFor(id)
        when {
            kind != ConversationKind.DM && kind != ConversationKind.GROUP -> return reply("error", "a room, not a person or a group: $id")
            kind == ConversationKind.GROUP && op in PEER_OPS -> return reply("error", "$op takes a peer node id, not a group")
        }
        val settings = get<SettingsStore>()
        val peers = get<PeerRepository>()
        // A write never names someone this phone holds nothing of: the screens only offer these on a row, a thread or a
        // block, so a mistyped id is refused instead of landing in the accepted or blocked set.
        if (op != "state" && !known(id, kind)) {
            return reply("refused", if (kind == ConversationKind.GROUP) "unknown group: $id" else "unknown peer: $id")
        }
        val result: JSONObject =
            when (op) {
                "state" -> {
                    reply("ok", "standing")
                }

                "accept" -> {
                    settings.accept(id)
                    reply("ok", "accepted")
                }

                "decline" -> {
                    decline(id, kind, me) ?: reply("ok", "declined")
                }

                "block" -> {
                    settings.block(id, peers.find(id)?.deviceTag)
                    get<PinRepository>().unpinFrom(id)
                    reply("ok", "blocked")
                }

                "unblock" -> {
                    settings.unblock(id, peers.find(id)?.deviceTag)
                    reply("ok", "unblocked")
                }

                "remove" -> {
                    remove(id, me) ?: reply("ok", "removed")
                }

                "verify", "unverify" -> {
                    if (peers.find(id) == null) return reply("refused", "no peer row for $id")
                    peers.setVerified(id, op == "verify")
                    reply("ok", if (op == "verify") "verified" else "unverified")
                }

                else -> {
                    return reply("error", "unknown op: $op (state|accept|decline|block|unblock|remove|verify|unverify)")
                }
            }
        val standing = if (kind == ConversationKind.GROUP) groupStanding(id, me) else peerStanding(id, me)
        return result.put("op", op).put("standing", standing)
    }

    // Message Requests' Delete (`MessageRequestsViewModel.delete`), offered only on a request: null when it ran.
    private suspend fun decline(
        id: String,
        kind: ConversationKind,
        me: String,
    ): JSONObject? {
        val signals = signals(me)
        if (!isRequest(id, signals, verified(), blocked())) return reply("refused", "not a request: $id")
        get<DraftRepository>().clear(id)
        if (kind == ConversationKind.GROUP) {
            get<SettingsStore>().declined.decline(id, System.currentTimeMillis())
            get<GroupRepository>().decline(id)
        } else {
            get<MessageRepository>().deleteByConversation(id)
        }
        return null
    }

    // The profile's Remove contact, offered as `removalFor` offers it: null when it ran.
    private suspend fun remove(
        id: String,
        me: String,
    ): JSONObject? {
        val standing = contactStanding(id, signals(me), verified(), blocked())
        if (!standing.isContact) return reply("refused", "notOffered: not a contact")
        if (!standing.ownSignals) return reply("refused", "groupsOnly: a contact through groups alone")
        get<ContactRemover>().remove(id)
        return null
    }

    private suspend fun peerStanding(
        id: String,
        me: String,
    ): JSONObject {
        val settings = get<SettingsStore>()
        val signals = signals(me)
        val verified = verified()
        val blocked = blocked()
        val standing = contactStanding(id, signals, verified, blocked)
        val row = get<PeerRepository>().find(id)
        val removal =
            when {
                !standing.isContact -> "notOffered"
                standing.ownSignals -> "removes"
                else -> "groupsOnly"
            }
        return JSONObject()
            .put("peer", id)
            .put("known", row != null)
            .put("name", row?.name ?: JSONObject.NULL)
            .put("accepted", standing.accepted)
            .put("commonsAccept", id in settings.commonsAccepts.first())
            .put("verified", standing.verified)
            .put("authoredDm", standing.authoredDm)
            .put("bindingGroups", JSONArray(standing.bindingGroups.map { it.groupId }))
            .put("blocked", standing.blocked)
            .put("tagBlocked", row?.deviceTag?.let { it in settings.blockedDeviceTags.first() } ?: false)
            .put("contact", standing.isContact)
            .put("direct", id in get<DirectContacts>().read())
            .put("request", isRequest(id, signals, verified, blocked))
            .put("thread", get<MessageRepository>().hasMessagesIn(id))
            .put("removal", removal)
    }

    private suspend fun groupStanding(
        id: String,
        me: String,
    ): JSONObject {
        val signals = signals(me)
        val verified = verified()
        val group = signals.groups.firstOrNull { it.groupId == id }
        val senders = signals.groupSenders[id].orEmpty()
        return JSONObject()
            .put("conv", id)
            .put("exists", group != null)
            .put("left", group?.left ?: JSONObject.NULL)
            .put("declined", id in get<SettingsStore>().declinedGroups.first())
            .put("accepted", Conversations.isAccepted(id, signals.accepted, verified, signals.authored, senders))
            .put("request", isRequest(id, signals, verified, blocked()))
            .put("thread", get<MessageRepository>().hasMessagesIn(id))
    }

    private suspend fun overview(me: String): JSONObject {
        val settings = get<SettingsStore>()
        val signals = signals(me)
        val verified = verified()
        val blocked = blocked()
        val requests =
            (signals.conversations + signals.groups.filter { !it.left }.map { it.groupId })
                .filter { isRequest(it, signals, verified, blocked) }
                .sorted()
        return reply("ok", "contacts")
            .put("accepted", JSONArray(signals.accepted.sorted()))
            .put("commonsAccepts", settings.commonsAccepts.first().size)
            .put("blocked", JSONArray(blocked.sorted()))
            .put("blockedTags", settings.blockedDeviceTags.first().size)
            .put("verified", JSONArray(verified.sorted()))
            .put("direct", JSONArray(get<DirectContacts>().read().sorted()))
            .put("requests", JSONArray(requests))
    }

    // Message Requests' predicate (`MessageRequestsViewModel.requests`): a DM or a live group, not blocked, not accepted.
    private fun isRequest(
        id: String,
        signals: ContactSignals,
        verified: Set<String>,
        blocked: Set<String>,
    ): Boolean {
        val kind = Conversations.kindFor(id)
        if (kind != ConversationKind.DM && kind != ConversationKind.GROUP) return false
        if (kind == ConversationKind.GROUP && signals.groups.none { it.groupId == id && !it.left }) return false
        if (kind == ConversationKind.DM && id !in signals.conversations) return false
        return id !in blocked &&
            !Conversations.isAccepted(id, signals.accepted, verified, signals.authored, signals.groupSenders[id].orEmpty())
    }

    // A thread, and for a person a peer row or a block, for a group its row.
    private suspend fun known(
        id: String,
        kind: ConversationKind,
    ): Boolean =
        get<MessageRepository>().hasMessagesIn(id) ||
            if (kind == ConversationKind.GROUP) {
                get<GroupRepository>().find(id) != null
            } else {
                get<PeerRepository>().find(id) != null || id in blocked()
            }

    private suspend fun signals(me: String): ContactSignals =
        observeContactSignals(get<MessageRepository>(), get<GroupRepository>(), get<SettingsStore>(), flowOf(me)).first()

    private suspend fun verified(): Set<String> = get<PeerRepository>().verifiedNodeIds().toSet()

    private suspend fun blocked(): Set<String> = get<SettingsStore>().blockedNodeIds.first()

    private fun reply(
        status: String,
        message: String,
    ): JSONObject = JSONObject().put("status", status).put("message", message)
}
