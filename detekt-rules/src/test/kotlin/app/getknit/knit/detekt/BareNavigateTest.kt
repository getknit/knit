package app.getknit.knit.detekt

import dev.detekt.api.Config
import dev.detekt.test.TestConfig
import dev.detekt.test.lint
import org.junit.Assert.assertEquals
import org.junit.Test

/** Parsed, not compiled: the snippets name Navigation APIs that are not on this module's test classpath. */
class BareNavigateTest {
    private val rule = BareNavigate(Config.empty)

    private fun findings(code: String) = rule.lint(code, compile = false)

    private fun assertFlagged(code: String) = assertEquals(code, 1, findings(code).size)

    private fun assertClean(code: String) = assertEquals(code, 0, findings(code).size)

    @Test
    fun aScreensBareNavigateIsFlagged() {
        assertFlagged("fun f() { composable(LIST) { List(onOpen = { id -> nav.navigate(chat(id)) }) } }")
        assertFlagged("fun f() { composable(PICKER) { e -> Picker(onPick = { nav.navigate(chat(it)) { popUpTo(PICKER) } }) } }")
        assertFlagged("fun f() { composable(route = CHAT, arguments = args) { e -> LaunchedEffect(Unit) { nav.navigate(LIST) } } }")
    }

    @Test
    fun aNavigateInsideTheOnTopCheckIsClean() {
        assertClean("fun f() { composable(LIST) { e -> List(onOpen = { nav.navigateFrom(e, chat(it)) }) } }")
        assertClean("fun f() { composable(PROFILE) { e -> Profile(onMessage = { nav.ifOnTop(e) { navigate(chat(it)) } }) } }")
    }

    @Test
    fun aNavigateThatIsNoScreensIsClean() {
        assertClean("fun f() { LaunchedEffect(share) { nav.navigate(SHARE) { launchSingleTop = true } } }")
        assertClean("fun NavController.navigateFrom(entry: NavBackStackEntry, route: String) = ifOnTop(entry) { navigate(route) }")
    }

    @Test
    fun workTheCheckOnlyStartsRunsAfterItAndIsFlagged() =
        assertFlagged("fun f() { composable(LIST) { e -> nav.ifOnTop(e) { scope.launch { save(); navigate(CHAT) } } } }")

    @Test
    fun aGuardTheConfigNamesCounts() {
        val code = "fun f() { composable(LIST) { e -> nav.whileShown(e) { navigate(CHAT) } } }"
        assertFlagged(code)
        assertEquals(0, BareNavigate(TestConfig("guards" to listOf("whileShown"))).lint(code, compile = false).size)
    }
}
