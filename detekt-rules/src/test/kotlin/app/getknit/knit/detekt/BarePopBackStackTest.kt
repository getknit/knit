package app.getknit.knit.detekt

import dev.detekt.api.Config
import dev.detekt.test.TestConfig
import dev.detekt.test.lint
import org.junit.Assert.assertEquals
import org.junit.Test

/** Parsed, not compiled: the snippets name Navigation APIs that are not on this module's test classpath. */
class BarePopBackStackTest {
    private val rule = BarePopBackStack(Config.empty)

    private fun findings(code: String) = rule.lint(code, compile = false)

    private fun assertFlagged(code: String) = assertEquals(code, 1, findings(code).size)

    private fun assertClean(code: String) = assertEquals(code, 0, findings(code).size)

    @Test
    fun aBarePopIsFlaggedWhereverItStands() {
        assertFlagged("fun f() { navController.popBackStack() }")
        assertFlagged("fun f() { Screen(onBack = { navController.popBackStack() }) }")
        assertFlagged("fun f() { Screen(onRemoved = { if (under) nav.popBackStack(CHAT, inclusive = true) else nav.popBackStack() }) }")
        assertFlagged("fun NavController.back() { popBackStack() }")
    }

    @Test
    fun aPopInsideTheOnTopCheckIsClean() {
        assertClean("fun NavController.popFrom(entry: NavBackStackEntry) = ifOnTop(entry) { popBackStack() }")
        assertClean("fun f() { nav.ifOnTop(entry) { inbox.clear(); popBackStack() } }")
        assertClean("fun f() { nav.ifOnTop(entry) { if (dm) { popBackStack() } else { navigate(chat) } } }")
    }

    @Test
    fun aPopThatNamesItsRouteIsClean() {
        assertClean("fun f() { nav.popBackStack(CHAT_LIST, inclusive = false) }")
        assertClean("fun f() { nav.popBackStack(route = RELAY_DETAIL, inclusive = true) }")
    }

    @Test
    fun workTheCheckOnlyStartsRunsAfterItAndIsFlagged() =
        assertFlagged("fun f() { nav.ifOnTop(entry) { scope.launch { save(); popBackStack() } } }")

    @Test
    fun aGuardTheConfigNamesCounts() {
        val code = "fun f() { nav.whileShown(entry) { popBackStack() } }"
        assertFlagged(code)
        assertEquals(0, BarePopBackStack(TestConfig("guards" to listOf("whileShown"))).lint(code, compile = false).size)
    }
}
