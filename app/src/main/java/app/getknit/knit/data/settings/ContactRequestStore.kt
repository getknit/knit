package app.getknit.knit.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64

/**
 * One standing request to add someone back (ADR 2026-11.sc3w): [nodeId] imported our contact link or scanned our code,
 * and the intro it sent marked so (`ProfilePayload.contactRequest`) opened here while their DM was not accepted. [initEph]
 * is the X3DH init ephemeral of the frame that raised it, which a re-send of the same pending intro repeats.
 */
class ContactRequest(
    val nodeId: String,
    val firstSeenAt: Long,
    val initEph: ByteArray,
    // Whether a new init has replaced the one that raised it: what a reinstall does once, and an identity that re-mints
    // inits does at will, so the cap evicts these first ([ContactRequestBook.record]).
    val replaced: Boolean = false,
) {
    override fun equals(other: Any?): Boolean =
        other is ContactRequest &&
            nodeId == other.nodeId &&
            firstSeenAt == other.firstSeenAt &&
            initEph.contentEquals(other.initEph) &&
            replaced == other.replaced

    override fun hashCode(): Int {
        val head = (nodeId.hashCode() * HASH_PRIME + firstSeenAt.hashCode()) * HASH_PRIME + initEph.contentHashCode()
        return head * HASH_PRIME + replaced.hashCode()
    }

    /** Names the sender, never the ephemeral. */
    override fun toString(): String = "ContactRequest($nodeId, firstSeenAt=$firstSeenAt, replaced=$replaced)"

    private companion object {
        const val HASH_PRIME = 31
    }
}

/**
 * The requests to add someone back that stand on this phone, and the ones the user dismissed (ADR 2026-11.sc3w). Bounded
 * by count alone ([ContactRequestBook.MAX_REQUESTS], [ContactRequestBook.MAX_DISMISSED]) and by Block: no cooldown, no
 * rate. Presentation state only — no custody, relay or delivery decision reads it — kept in the settings DataStore beside
 * the accepted set it feeds (ADR 028/037's posture for a handful of ids), and riding a backup.
 */
interface ContactRequests {
    /** The standing requests, oldest first seen first. */
    val standing: Flow<List<ContactRequest>>

    /** Records a marked intro from [nodeId] under [initEph]; see [ContactRequestBook.record]. */
    suspend fun record(
        nodeId: String,
        initEph: ByteArray,
        now: Long,
    ): ContactRequestBook.Recorded

    /** The user dismissed [nodeId]'s request: it goes, and its init never raises one again. */
    suspend fun dismiss(
        nodeId: String,
        now: Long,
    )

    /** [nodeIds] were accepted or blocked: their requests go, remembering nothing. */
    suspend fun clear(nodeIds: Collection<String>)
}

/**
 * The pure rules of [ContactRequests] over one snapshot: [requests] by node id (one per sender), and [dismissed], the
 * `(sender, init)` pairs the user dismissed with when each was dismissed. Immutable; every operation answers the next book.
 */
class ContactRequestBook(
    val requests: List<ContactRequest> = emptyList(),
    val dismissed: List<Dismissal> = emptyList(),
) {
    /** One dismissed request: the sender and the init ephemeral it was raised under. */
    class Dismissal(
        val nodeId: String,
        val initEph: ByteArray,
        val at: Long,
    ) {
        fun matches(
            nodeId: String,
            initEph: ByteArray,
        ): Boolean = this.nodeId == nodeId && this.initEph.contentEquals(initEph)

        override fun toString(): String = "Dismissal($nodeId, at=$at)"
    }

    /** What [record] did. */
    enum class Recorded {
        /** A request now stands where none stood: notify once. */
        RAISED,

        /**
         * A new init from a sender whose request stands (a reinstall, a reset) took its place, keeping when the request
         * was first seen. Silent: a modified client can mint a fresh init per frame, and the request it replaces was
         * already announced.
         */
        REPLACED,

        /** The same init already stands: a re-send of the same pending intro, which changes nothing. */
        SAME,

        /** The user dismissed this sender's request under this very init. */
        DISMISSED,
    }

    /**
     * A marked intro from [nodeId] opened under [initEph] at [now]. A pair the user dismissed raises nothing; the init
     * that already stands changes nothing; a new init from a sender whose request stands (a reinstall, a reset) replaces
     * its init and keeps its first-seen time, without a second notification. Past [MAX_REQUESTS] a request whose init was
     * replaced goes first, oldest first seen first, then the oldest of the rest. That is what keeps the cap from favouring
     * a flooder (the security review's finding): an honest pending intro re-sends one init, while identities that re-mint
     * inits to look new would otherwise stay newest and push every honest request out.
     */
    fun record(
        nodeId: String,
        initEph: ByteArray,
        now: Long,
    ): Pair<ContactRequestBook, Recorded> {
        if (dismissed.any { it.matches(nodeId, initEph) }) return this to Recorded.DISMISSED
        val standing = requests.firstOrNull { it.nodeId == nodeId }
        if (standing != null && standing.initEph.contentEquals(initEph)) return this to Recorded.SAME
        val entry = ContactRequest(nodeId, standing?.firstSeenAt ?: now, initEph.copyOf(), replaced = standing != null)
        val next = capped(requests.filter { it.nodeId != nodeId } + entry)
        return ContactRequestBook(next, dismissed) to if (standing != null) Recorded.REPLACED else Recorded.RAISED
    }

    /** [requests] within [MAX_REQUESTS], oldest first seen first: a replaced init's request evicted ahead of the rest. */
    private fun capped(requests: List<ContactRequest>): List<ContactRequest> {
        val kept = requests.sortedBy { it.firstSeenAt }.toMutableList()
        while (kept.size > MAX_REQUESTS) kept.remove(kept.firstOrNull { it.replaced } ?: kept.first())
        return kept
    }

    /** The user dismissed [nodeId]'s request at [now]: remembered by its init, past [MAX_DISMISSED] the oldest forgotten. */
    fun dismiss(
        nodeId: String,
        now: Long,
    ): ContactRequestBook {
        val standing = requests.firstOrNull { it.nodeId == nodeId } ?: return this
        val remembered =
            (dismissed.filterNot { it.matches(nodeId, standing.initEph) } + Dismissal(nodeId, standing.initEph, now))
                .sortedBy { it.at }
                .takeLast(MAX_DISMISSED)
        return ContactRequestBook(requests.filter { it.nodeId != nodeId }, remembered)
    }

    /** [nodeIds]' requests gone, nothing remembered. */
    fun clear(nodeIds: Collection<String>): ContactRequestBook {
        if (requests.none { it.nodeId in nodeIds }) return this
        return ContactRequestBook(requests.filter { it.nodeId !in nodeIds }, dismissed)
    }

    companion object {
        /** Standing requests at once; the oldest first seen goes past it. */
        const val MAX_REQUESTS = 32

        /** Dismissals remembered; the oldest goes past it. */
        const val MAX_DISMISSED = 32
    }
}

/**
 * [ContactRequests] over the settings DataStore: one key, `contact_requests`, holding the [ContactRequestBook] as JSON,
 * every change one read-modify-write edit. A value that fails to parse reads as an empty book (a lost request costs the
 * user one row; the sender's next re-send raises it again). It rides a backup: a restored phone still shows who asked, and
 * Add then registers an intro of its own (the restore holds no session to answer on).
 */
class ContactRequestStore(
    private val dataStore: DataStore<Preferences>,
) : ContactRequests {
    override val standing: Flow<List<ContactRequest>> =
        dataStore.data.map { decode(it[KEY]).requests }.distinctUntilChanged()

    override suspend fun record(
        nodeId: String,
        initEph: ByteArray,
        now: Long,
    ): ContactRequestBook.Recorded {
        var outcome = ContactRequestBook.Recorded.SAME
        update { book -> book.record(nodeId, initEph, now).also { outcome = it.second }.first }
        return outcome
    }

    override suspend fun dismiss(
        nodeId: String,
        now: Long,
    ) = update { it.dismiss(nodeId, now) }

    override suspend fun clear(nodeIds: Collection<String>) {
        if (nodeIds.isNotEmpty()) update { it.clear(nodeIds) }
    }

    private suspend fun update(transform: (ContactRequestBook) -> ContactRequestBook) {
        dataStore.edit { prefs ->
            val before = decode(prefs[KEY])
            val after = transform(before)
            if (after !== before) prefs[KEY] = encode(after)
        }
    }

    /** Names nothing it holds. */
    override fun toString(): String = "ContactRequestStore"

    @Serializable
    private class Stored(
        val r: List<StoredRequest> = emptyList(),
        val d: List<StoredDismissal> = emptyList(),
    )

    @Serializable
    private class StoredRequest(
        val n: String,
        val t: Long,
        val e: String,
        val x: Boolean = false,
    )

    @Serializable
    private class StoredDismissal(
        val n: String,
        val e: String,
        val t: Long,
    )

    internal companion object {
        val KEY = stringPreferencesKey(SettingsKeys.CONTACT_REQUESTS)
        private val json = Json { ignoreUnknownKeys = true }
        private val b64e = Base64.getEncoder()
        private val b64d = Base64.getDecoder()

        fun encode(book: ContactRequestBook): String =
            json.encodeToString(
                Stored.serializer(),
                Stored(
                    r = book.requests.map { StoredRequest(it.nodeId, it.firstSeenAt, b64e.encodeToString(it.initEph), it.replaced) },
                    d = book.dismissed.map { StoredDismissal(it.nodeId, b64e.encodeToString(it.initEph), it.at) },
                ),
            )

        fun decode(text: String?): ContactRequestBook {
            text ?: return ContactRequestBook()
            val stored = runCatching { json.decodeFromString(Stored.serializer(), text) }.getOrNull() ?: return ContactRequestBook()
            val bytes: (String) -> ByteArray? = { runCatching { b64d.decode(it) }.getOrNull() }
            return ContactRequestBook(
                requests =
                    stored.r
                        .mapNotNull { s -> bytes(s.e)?.let { ContactRequest(s.n, s.t, it, s.x) } }
                        .distinctBy { it.nodeId }
                        .sortedBy { it.firstSeenAt }
                        .takeLast(ContactRequestBook.MAX_REQUESTS),
                dismissed =
                    stored.d
                        .mapNotNull { s -> bytes(s.e)?.let { ContactRequestBook.Dismissal(s.n, it, s.t) } }
                        .sortedBy { it.at }
                        .takeLast(ContactRequestBook.MAX_DISMISSED),
            )
        }
    }
}
