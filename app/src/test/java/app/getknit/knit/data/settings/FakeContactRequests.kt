package app.getknit.knit.data.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** [ContactRequests] in memory, over [ContactRequestBook]'s rules, as [ContactRequestStore] applies them to DataStore. */
class FakeContactRequests : ContactRequests {
    val book = MutableStateFlow(ContactRequestBook())

    override val standing: Flow<List<ContactRequest>> get() = book.map { it.requests }

    override suspend fun record(
        nodeId: String,
        initEph: ByteArray,
        now: Long,
    ): ContactRequestBook.Recorded {
        val (next, outcome) = book.value.record(nodeId, initEph, now)
        book.value = next
        return outcome
    }

    override suspend fun dismiss(
        nodeId: String,
        now: Long,
    ) {
        book.value = book.value.dismiss(nodeId, now)
    }

    override suspend fun clear(nodeIds: Collection<String>) {
        book.value = book.value.clear(nodeIds)
    }

    /** The senders whose request stands now. */
    val requesters: Set<String> get() = book.value.requests.mapTo(HashSet()) { it.nodeId }
}
