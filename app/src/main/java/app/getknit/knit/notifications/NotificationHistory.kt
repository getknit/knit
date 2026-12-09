package app.getknit.knit.notifications

/**
 * Capped, in-order buffer of the most recent inbound messages backing the single MessagingStyle
 * notification. Keeping the last few messages lets a busy room update one notification that still
 * shows recent context from several senders. Pure (no Android deps) so it is unit-tested directly.
 */
class NotificationHistory(
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    private val items = ArrayDeque<NotifMessage>()

    /** Appends [message], evicting the oldest beyond [capacity], and returns the current snapshot. */
    fun add(message: NotifMessage): List<NotifMessage> {
        items.addLast(message)
        while (items.size > capacity) items.removeFirst()
        return items.toList()
    }

    fun snapshot(): List<NotifMessage> = items.toList()

    fun isEmpty(): Boolean = items.isEmpty()

    fun clear() = items.clear()

    /** Removes the line posted under [key] ([NotifMessage.key]); returns true if there was one. */
    fun removeKey(key: String): Boolean = items.removeAll { it.key == key }

    /**
     * Rewrites the line posted under [key] in place, keeping its position and time ([NotifMessage.key]); returns true
     * if there was one.
     */
    fun replaceKey(
        key: String,
        transform: (NotifMessage) -> NotifMessage,
    ): Boolean {
        val index = items.indexOfFirst { it.key == key }
        if (index < 0) return false
        items[index] = transform(items[index])
        return true
    }

    /** Removes every message for [conversationId]; returns true if any were removed. */
    fun remove(conversationId: String): Boolean = items.removeAll { it.conversationId == conversationId }

    private companion object {
        const val DEFAULT_CAPACITY = 8
    }
}
