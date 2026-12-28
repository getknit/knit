package app.getknit.knit.ui.relay

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.mesh.spool.KeyAnswer
import app.getknit.knit.mesh.spool.MoveResult
import app.getknit.knit.mesh.spool.ScopeSync
import app.getknit.knit.mesh.spool.SpoolConnection
import app.getknit.knit.mesh.spool.SpoolErrCode
import app.getknit.knit.ui.theme.KnitTheme
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.TimeZone

/**
 * The words [relayErrorLabel], [ticketLine], [accountLine] and a move's snackbar find for each state, read off the
 * functions themselves. What the screens do with them is [RelayDetailScreenContentTest]'s and
 * [InternetRelayScreenContentTest]'s.
 */
@RunWith(AndroidJUnit4::class)
class RelayLinesTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private val hostZone = TimeZone.getDefault()

    /** The lines carry local times, so the zone is the test's rather than the host's. */
    @Before
    fun pinTheZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreTheZone() = TimeZone.setDefault(hostZone)

    /** The platform sets a narrow no-break space before AM and PM. */
    private fun plainSpaces(line: String) = line.replace('\u202f', ' ')

    /** What [line] says for each of [states], in their order. */
    private fun <T> said(
        states: List<T>,
        line: @Composable (T) -> String,
    ): List<String> {
        var lines = emptyList<String>()
        compose.setContent { KnitTheme { lines = states.map { line(it) } } }
        compose.waitForIdle()
        return lines
    }

    @Test
    fun everyErrorARelayCanGiveHasItsOwnWords() {
        val words =
            mapOf(
                ScopeSync.UNREACHABLE to "Cannot be reached",
                ScopeSync.NO_HELLO to "Not answering",
                SpoolConnection.UNRESPONSIVE to "Not answering",
                SpoolErrCode.TOO_LARGE to "Not compatible with this version of Knit",
                ScopeSync.OVERLONG_LISTING to "Not compatible with this version of Knit",
                SpoolErrCode.QUOTA to "Full — it is holding all it can for this conversation",
                SpoolErrCode.RATE to "Asking us to slow down",
                SpoolErrCode.POW to "Wants more setup work before it accepts this conversation",
                "http 503" to "Busy — it is not taking new connections right now",
                "close 4001 bad token" to "Rejected the access token",
                // Neither a code we word nor one we know: quoted, so the user can pass it on.
                SpoolErrCode.INTERNAL to "Refused a request (internal)",
                "http 502" to "Refused a request (http 502)",
            )
        assertEquals(words.values.toList(), said(words.keys.toList()) { relayErrorLabel(it) })
    }

    @Test
    fun aTicketSaysWhereItStands() {
        val lines =
            said(
                listOf(
                    RelayTicket.None to false,
                    RelayTicket.None to true,
                    RelayTicket.Presenting to true,
                    RelayTicket.Refused("audience") to true,
                    RelayTicket.Live(exp = NOON_S, turn = true, walkie = false) to true,
                    RelayTicket.Expired(exp = NOON_S) to true,
                ),
            ) { (ticket, turn) -> ticketLine(ticket, turn) }

        assertEquals(
            listOf(
                "None",
                "None — TURN here needs one",
                "Presenting…",
                "Refused (audience)",
                "Good until Nov 14, 12:00 PM",
                "Ran out Nov 14, 12:00 PM",
            ),
            lines.map(::plainSpaces),
        )
    }

    @Test
    fun aTicketKeySaysWhatItsIssuerLastAnswered() {
        fun key(
            answer: KeyAnswer?,
            endsAt: Long? = null,
            failures: Int = 0,
        ) = RelayAccount(ISSUER, answer, endsAt, failures)

        assertEquals(
            listOf(
                "$ISSUER · asking for a ticket",
                "$ISSUER · not answering",
                "$ISSUER · ends Nov 14, 2023",
                ISSUER,
                "$ISSUER doesn't recognise this key",
                "$ISSUER · ended Nov 14, 2023",
                "$ISSUER · has ended",
                "$ISSUER · in use on another phone",
            ),
            said(
                listOf(
                    key(answer = null),
                    key(answer = null, failures = 1),
                    key(KeyAnswer.OK, endsAt = NOON_S * 1_000),
                    key(KeyAnswer.OK),
                    key(KeyAnswer.UNKNOWN_KEY),
                    key(KeyAnswer.ENDED, endsAt = NOON_S * 1_000),
                    key(KeyAnswer.ENDED),
                    key(KeyAnswer.BOUND_ELSEWHERE),
                ),
            ) { accountLine(it) },
        )
    }

    /** C-7.6-37: a free key has no end to show and is never called an account. */
    @Test
    fun aFreeKeySaysOnlyWhetherItIsHeld() {
        fun free(
            answer: KeyAnswer?,
            failures: Int = 0,
        ) = RelayAccount(ISSUER, answer, endsAt = NOON_S * 1_000, failures = failures, free = true)

        assertEquals(
            listOf("$ISSUER · asking for one", "$ISSUER · not answering", "From $ISSUER"),
            said(listOf(free(answer = null), free(answer = null, failures = 1), free(KeyAnswer.OK))) { accountLine(it) },
        )
    }

    /** C-7.6-44: each outcome of "Move it here" has its own snackbar. */
    @Test
    fun aMoveSaysHowItWent() {
        val results =
            listOf(
                MoveResult.Moved,
                MoveResult.UnknownKey,
                MoveResult.Ended,
                MoveResult.Failed("http 502"),
                MoveResult.Unavailable,
                MoveResult.TooSoon(movableAt = null),
                MoveResult.TooSoon(movableAt = NOON_S * 1_000),
            )
        val hosts = results.map { SnackbarHostState() }
        compose.setContent {
            results.forEachIndexed { i, result ->
                key(i) { RelayEventsEffect(remember { flowOf(InternetRelayEvent.Moved(result)) }, hosts[i]) }
            }
        }
        compose.waitForIdle()

        val lines =
            hosts.map { host ->
                host.currentSnackbarData
                    ?.visuals
                    ?.message
                    ?.let(::plainSpaces)
            }
        assertEquals(
            listOf(
                "Knit Anywhere now works on this phone",
                "The issuer doesn't recognise this key",
                "This ticket key has ended",
                "Couldn't move it. Try again later.",
                "Couldn't move it. Try again later.",
                "Couldn't move it. Try again later.",
                "You can move it here from Nov 14, 12:00 PM",
            ),
            lines,
        )
    }

    private companion object {
        const val ISSUER = "issuer.example.org"

        // 2023-11-14T12:00Z.
        const val NOON_S = 1_699_963_200L
    }
}
