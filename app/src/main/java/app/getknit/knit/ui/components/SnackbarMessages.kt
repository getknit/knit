package app.getknit.knit.ui.components

import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Shows messages on [host] for a collector that also has other events to answer: each call returns at once, and its
 * message replaces the one still showing.
 *
 * `showSnackbar` waits until its message has gone, about four seconds. Called from the collector itself it holds back
 * every event behind it for that long, and a view model's one-slot flow drops the second (#419).
 */
internal fun CoroutineScope.snackbarMessages(host: SnackbarHostState): (String) -> Unit {
    var showing: Job? = null
    return { message ->
        showing?.cancel()
        showing = launch { host.showSnackbar(message) }
    }
}
