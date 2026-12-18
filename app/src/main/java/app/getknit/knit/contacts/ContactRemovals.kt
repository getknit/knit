package app.getknit.knit.contacts

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The contacts just removed whose screens the app has yet to leave (#415, ADR 2026-09.adgd). [ContactRemover] offers a
 * node id once its writes are done, whoever asked for the removal; `KnitApp` closes every copy of that person's deleted
 * DM on the stack, and their profile if it is on top, then consumes the id.
 *
 * A state rather than an event: the profile that asked may be gone by the time the writes finish (the user pressed Back
 * at once), and the activity may be stopped or being recreated. Whoever draws the app next still finds the id waiting.
 */
class ContactRemovals {
    private val _pending = MutableStateFlow<Set<String>>(emptySet())
    val pending: StateFlow<Set<String>> = _pending.asStateFlow()

    /** Records that [nodeId] was just removed. */
    fun offer(nodeId: String) = _pending.update { it + nodeId }

    /** Marks [nodeId]'s screens as left, so only the first reader acts on it. */
    fun consume(nodeId: String) = _pending.update { it - nodeId }
}
