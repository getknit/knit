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

/**
 * A `popBackStack()` that names no screen, outside a check that the screen asking is still on top. A screen on its way
 * out stays drawn, takes taps and keeps collecting until its transition ends, so a second tap on its Back, or an event
 * that lands late, pops the screen underneath: from one deep that is the chat list, and the app is left blank (GitHub
 * #55). Pop through `popFrom(entry)`, or `ifOnTop(entry) { … }` when there is more to do (`ui/KnitApp.kt`).
 *
 * Matched on the tree alone. A call with an argument names its route and is left alone, since a second one finds nothing
 * to pop. A guard counts only as the lambda closest round the call: one launched or remembered inside it runs later,
 * when the check no longer holds.
 */
class BarePopBackStack(
    config: Config,
) : Rule(
        config,
        "popBackStack() pops whatever is on top, which may no longer be the screen that asked. Pop through popFrom(entry) " +
            "or ifOnTop(entry) { … } (ui/KnitApp.kt).",
    ) {
    @Configuration("Calls that run their lambda only while the screen that asked is still on top.")
    private val guards: List<String> by config(listOf(IF_ON_TOP))

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (expression.calleeExpression?.text != POP_BACK_STACK || expression.valueArguments.isNotEmpty()) return
        val around = expression.getParentOfType<KtFunctionLiteral>(true)
        if (around != null && calleeOf(around) in guards) return
        report(
            Finding(
                Entity.from(expression),
                "This pops whatever is on top, which may no longer be the screen that asked: a second tap or a late event " +
                    "closes the screen underneath (GitHub #55). Use popFrom(entry), or ifOnTop(entry) { … } when there is " +
                    "more to do.",
            ),
        )
    }

    private companion object {
        const val POP_BACK_STACK = "popBackStack"
        const val IF_ON_TOP = "ifOnTop"
    }
}
