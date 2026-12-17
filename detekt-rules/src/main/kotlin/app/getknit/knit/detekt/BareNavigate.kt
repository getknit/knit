package app.getknit.knit.detekt

import dev.detekt.api.Config
import dev.detekt.api.Configuration
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import dev.detekt.api.config
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * A `navigate(…)` a screen of the graph makes outside a check that it is still on top. A screen takes taps until the next
 * one is laid out over it, and keeps collecting until its transition ends, so a quick second tap opens the next screen
 * twice, and an event that lands late opens one over wherever the user went (#416). Open through
 * `navigateFrom(entry, route)`, or `ifOnTop(entry) { … }` when there is more to do (`ui/KnitApp.kt`).
 *
 * Matched on the tree alone: a screen is the lambda of a `composable(…)` call. A `navigate` outside one answers
 * something other than a screen (a share, a notification tap) and is left alone. A guard counts only as the lambda
 * closest round the call, as in [BarePopBackStack].
 */
class BareNavigate(
    config: Config,
) : Rule(
        config,
        "A screen that calls navigate() may no longer be the one on top. Open through navigateFrom(entry, route) or " +
            "ifOnTop(entry) { … } (ui/KnitApp.kt).",
    ) {
    @Configuration("Calls that run their lambda only while the screen that asked is still on top.")
    private val guards: List<String> by config(listOf(IF_ON_TOP))

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (expression.calleeExpression?.text != NAVIGATE || !inScreen(expression)) return
        val around = expression.getParentOfType<KtFunctionLiteral>(true)
        if (around != null && calleeOf(around) in guards) return
        report(
            Finding(
                Entity.from(expression),
                "This screen may no longer be the one on top: a second tap opens the next screen twice, and a late event " +
                    "opens it over wherever the user went (#416). Use navigateFrom(entry, route), or ifOnTop(entry) { … } " +
                    "when there is more to do.",
            ),
        )
    }

    private fun inScreen(call: KtCallExpression): Boolean =
        call.parents.filterIsInstance<KtFunctionLiteral>().any { calleeOf(it) == COMPOSABLE }

    private companion object {
        const val NAVIGATE = "navigate"
        const val COMPOSABLE = "composable"
        const val IF_ON_TOP = "ifOnTop"
    }
}
