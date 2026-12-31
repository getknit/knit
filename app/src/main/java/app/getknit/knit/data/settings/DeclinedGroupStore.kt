package app.getknit.knit.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The group requests the user deleted from Message Requests, and when (#386). Deleting one removes the group's row, and
 * every member's phone re-sends the roster by itself, so without this record the next one re-creates the group and the
 * request comes back. `InboundPipeline.reconcileGroup` reads it on first sight only. Local: no custody or relay decision
 * reads it, and nothing is sent. Kept in the settings DataStore beside the accepted set (ADR 028/037's posture for a
 * handful of ids), and riding a backup.
 */
interface DeclinedGroups {
    /** Each declined group's id → when the user declined it, on this phone's clock. */
    val declinedAt: Flow<Map<String, Long>>

    /** The user declined [groupId] at [now]. Written before the group's row goes, so a frame landing between finds it. */
    suspend fun decline(
        groupId: String,
        now: Long,
    )

    /**
     * [groupId] may be created again: the user created or accepted it, or a contact wrote in it. With [declinedAt], only
     * the decline made then is lifted, so a newer one made meanwhile stands.
     */
    suspend fun lift(
        groupId: String,
        declinedAt: Long? = null,
    )
}

/** The pure rules of [DeclinedGroups] over one snapshot. Immutable; every operation answers the next book. */
class DeclinedGroupBook(
    val declinedAt: Map<String, Long> = emptyMap(),
) {
    /** [groupId] declined at [now], a repeat taking the new time; past [MAX_DECLINED] the oldest is forgotten. */
    fun decline(
        groupId: String,
        now: Long,
    ): DeclinedGroupBook = DeclinedGroupBook(capped(declinedAt + (groupId to now)))

    /** [groupId] no longer declined; with [at], only if it was declined then. */
    fun lift(
        groupId: String,
        at: Long? = null,
    ): DeclinedGroupBook {
        val held = declinedAt[groupId] ?: return this
        return if (at == null || at == held) DeclinedGroupBook(declinedAt - groupId) else this
    }

    companion object {
        /** Declines remembered, as many as [ContactRequestBook.MAX_DISMISSED]; the oldest goes past it. */
        const val MAX_DECLINED = 32

        internal fun capped(declinedAt: Map<String, Long>): Map<String, Long> =
            if (declinedAt.size <= MAX_DECLINED) {
                declinedAt
            } else {
                declinedAt.entries
                    .sortedBy { it.value }
                    .takeLast(MAX_DECLINED)
                    .associate { it.key to it.value }
            }
    }
}

/**
 * [DeclinedGroups] over the settings DataStore: one key, `declined_groups`, holding the [DeclinedGroupBook] as JSON, every
 * change one read-modify-write edit. A value that fails to parse reads as an empty book: the requests it named may come
 * back once, and the user deletes them again.
 */
class DeclinedGroupStore(
    private val dataStore: DataStore<Preferences>,
) : DeclinedGroups {
    override val declinedAt: Flow<Map<String, Long>> =
        dataStore.data.map { decode(it[KEY]).declinedAt }.distinctUntilChanged()

    override suspend fun decline(
        groupId: String,
        now: Long,
    ) {
        dataStore.edit { it[KEY] = encode(decode(it[KEY]).decline(groupId, now)) }
    }

    override suspend fun lift(
        groupId: String,
        declinedAt: Long?,
    ) {
        dataStore.edit { liftIn(it, groupId, declinedAt) }
    }

    /** Names nothing it holds. */
    override fun toString(): String = "DeclinedGroupStore"

    internal companion object {
        val KEY = stringPreferencesKey(SettingsKeys.DECLINED_GROUPS)
        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = MapSerializer(String.serializer(), Long.serializer())

        /** [lift] inside a caller's own edit, so an accept and the lift it means commit together. */
        fun liftIn(
            prefs: MutablePreferences,
            groupId: String,
            declinedAt: Long? = null,
        ) {
            val before = decode(prefs[KEY])
            val after = before.lift(groupId, declinedAt)
            if (after !== before) prefs[KEY] = encode(after)
        }

        fun encode(book: DeclinedGroupBook): String = json.encodeToString(serializer, book.declinedAt)

        fun decode(text: String?): DeclinedGroupBook {
            text ?: return DeclinedGroupBook()
            val stored = runCatching { json.decodeFromString(serializer, text) }.getOrNull() ?: return DeclinedGroupBook()
            return DeclinedGroupBook(DeclinedGroupBook.capped(stored))
        }
    }
}
