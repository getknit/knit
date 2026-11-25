package app.getknit.knit.data.image

import app.getknit.knit.mesh.protocol.Thumb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The ThumbHashes the messages on this phone carried, held for the process's life and never written down (the
 * experimental cut keeps them off the database; a restart falls back to the arriving card). A deleted message's thumb
 * goes with it ([forget]); a blocked or removed contact's, or a cleared chat's, stays until a restart or eviction, with
 * no row left to draw it.
 *
 * A thumb is keyed by **who sent it and under which id** ([Key]): a sender picks its own frame id, so a frame under
 * another author's id never reaches that author's entry, and a row reads only the entry its own sender wrote. Every
 * write is a [putIfAbsent], as the row it decorates is first-write-wins, and callers write only once their row is
 * committed.
 *
 * Two partitions, each dropping its oldest entry when full: [Partition.PRIVATE] (DM, group, our own sends) and [Partition.PUBLIC]
 * (room and commons posts), so a busy room cannot push out a DM's thumb that a re-seal or a re-probe still needs.
 */
class PreviewThumbs(
    privateCapacity: Int = PRIVATE_CAPACITY,
    publicCapacity: Int = PUBLIC_CAPACITY,
) {
    /** One message as its sender wrote it. */
    data class Key(
        val senderId: String,
        val messageId: String,
    )

    enum class Partition { PRIVATE, PUBLIC }

    private val privateThumbs = bounded(privateCapacity)
    private val publicThumbs = bounded(publicCapacity)
    private val all = MutableStateFlow<Map<Key, Thumb>>(emptyMap())

    /** Every thumb held, as one snapshot; it changes on each write or forget. */
    val thumbs: StateFlow<Map<Key, Thumb>> = all.asStateFlow()

    /** [senderId]'s thumb for [messageId], or null. */
    fun get(
        senderId: String,
        messageId: String,
    ): Thumb? = all.value[Key(senderId, messageId)]

    /** Holds [thumb] for [senderId]'s [messageId] unless that message already has one. */
    @Synchronized
    fun putIfAbsent(
        senderId: String,
        messageId: String,
        thumb: Thumb,
        partition: Partition,
    ) {
        val key = Key(senderId, messageId)
        if (privateThumbs.containsKey(key) || publicThumbs.containsKey(key)) return
        (if (partition == Partition.PRIVATE) privateThumbs else publicThumbs)[key] = thumb
        publish()
    }

    /** Drops every thumb held under [messageIds], whoever sent it: the messages are gone from this phone. */
    @Synchronized
    fun forget(messageIds: Collection<String>) {
        if (messageIds.isEmpty()) return
        val ids = messageIds.toSet()
        val removed = privateThumbs.keys.removeAll { it.messageId in ids } or publicThumbs.keys.removeAll { it.messageId in ids }
        if (removed) publish()
    }

    private fun publish() {
        all.value = privateThumbs + publicThumbs
    }

    private companion object {
        const val PRIVATE_CAPACITY = 512
        const val PUBLIC_CAPACITY = 256
        const val LOAD_FACTOR = 0.75f

        fun bounded(capacity: Int): LinkedHashMap<Key, Thumb> =
            object : LinkedHashMap<Key, Thumb>(capacity, LOAD_FACTOR, false) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Thumb>?): Boolean = size > capacity
            }
    }
}
