package app.getknit.knit.detekt

import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType

/** The name of the call [literal] is passed to as an argument, or null when it is not an argument. */
internal fun calleeOf(literal: KtFunctionLiteral): String? {
    val lambda = literal.parent as? KtLambdaExpression ?: return null
    val argument = (lambda.parent as? KtLabeledExpression)?.parent ?: lambda.parent
    if (argument !is KtValueArgument) return null
    return argument.getParentOfType<KtCallExpression>(true)?.calleeExpression?.text
}
