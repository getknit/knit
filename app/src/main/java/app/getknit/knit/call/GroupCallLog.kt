package app.getknit.knit.call

import app.getknit.knit.mesh.protocol.FrameId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The card of each group mesh call in its thread (ADR 2026-11.ry36's amendment of 2026-12-01), on the app scope beside
 * [GroupCallUpkeep]: it follows [GroupCallManager.offers] and [GroupCallManager.latest] through [GroupCallEpisodes],
 * writes each card's row ([save]: local and never sent; the first write inserts it, every later one rewrites it in place,
 * and false says the row is gone, which retires the card) into a group this phone holds and has not left ([held]; a
 * group left keeps what its members beaconed for a minute, ADR 2026-11.ry36's rejoin, but gets no card), and offers the
 * calls on now ([live]) for
 * the cards' Join, Open and Rejoin. While a card is open it looks again every [TICK_MS], so one ends after its grace with
 * nothing else moving. A failed write costs that write, never the next. `GroupCallLogTest` runs it on the JVM.
 */
class GroupCallLog(
    private val calls: GroupCallManager,
    private val save: suspend (row: GroupCallEpisodes.Row) -> Boolean,
    private val held: suspend (groupId: String) -> Boolean,
    private val selfId: suspend () -> String,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val log: (String) -> Unit = {},
    newId: () -> String = FrameId::new,
) {
    private val episodes = GroupCallEpisodes(newId)
    private val _live = MutableStateFlow<Map<String, LiveGroupCall>>(emptyMap())

    /** The group calls on now, by group id, each with its card's row. */
    val live: StateFlow<Map<String, LiveGroupCall>> = _live.asStateFlow()

    /** Starts following the calls; to be called once. */
    fun start(): Job =
        scope.launch {
            val me = selfId()
            combine(calls.offers, calls.latest) { offers, session -> offers to session }.collectLatest { (offers, session) ->
                while (true) {
                    val rows = episodes.update(offers, session, me, clock())
                    // Every row decided is written, though the next change cancels this round: the episodes count it written.
                    withContext(NonCancellable) {
                        for (row in rows) {
                            try {
                                if (!held(row.groupId) || !save(row)) episodes.retire(row.groupId, row.record.id)
                            } catch (
                                // Whatever the store throws costs this one write.
                                @Suppress("TooGenericExceptionCaught") e: Exception,
                            ) {
                                log("group walkie: card ${row.record.id.take(ID_CHARS)} not saved: ${e.javaClass.simpleName}")
                            }
                        }
                    }
                    // After the writes: a card the store answered gone for is no longer on.
                    _live.value = episodes.live(offers, session, me)
                    if (!episodes.anyOpen) break
                    delay(TICK_MS)
                }
            }
        }

    companion object {
        /** How often an open card is looked at with nothing else moving. */
        const val TICK_MS = 5_000L

        private const val ID_CHARS = 8
    }
}
