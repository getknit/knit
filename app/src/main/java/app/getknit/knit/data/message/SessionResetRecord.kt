package app.getknit.knit.data.message

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What a [MessageEntity.KIND_SESSION_RESET] row's [MessageEntity.body] records: whose reset it was, and why when it was
 * ours. [cause] is null for the contact's reset, whose reason never crosses the wire.
 *
 * A small JSON object, the [CallRecord] convention, so the row needs no new column. [cause] is stored by its enum name.
 */
@Serializable
data class SessionResetRecord(
    val ours: Boolean,
    val cause: Cause? = null,
) {
    /** Why this phone reset the session. */
    enum class Cause {
        /** This phone lost its own session state: a restore, or a lost database key. */
        STATE_LOST,

        /** The contact's messages would not open. */
        UNREADABLE,

        /** The contact sent under a classical session after its post-quantum keys were pinned here. */
        DOWNGRADE,

        /** An earlier reset went two days without an answer. */
        UNANSWERED,

        /** An earlier reset, declared under classical keys, was declared again under post-quantum ones. */
        UPGRADED,

        /** Asked for by hand (the debug bridge). */
        REQUESTED,
    }

    fun encode(): String = json.encodeToString(this)

    companion object {
        // A cause this build does not know reads as none, so the line still says whose reset it was.
        private val json =
            Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
            }

        /** Reads [body]; null for anything that is not an encoded record. */
        fun decode(body: String): SessionResetRecord? = runCatching { json.decodeFromString<SessionResetRecord>(body) }.getOrNull()
    }
}
