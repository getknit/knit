package app.getknit.knit.detekt

import dev.detekt.api.RuleName
import dev.detekt.api.RuleSet
import dev.detekt.api.RuleSetId
import dev.detekt.api.RuleSetProvider

/** Knit's own detekt rules, configured under `knit:` in `config/detekt/detekt.yml`. */
class KnitRuleSetProvider : RuleSetProvider {
    override val ruleSetId = RuleSetId("knit")

    override fun instance() =
        RuleSet(
            ruleSetId,
            mapOf(
                RuleName("BareNavigate") to ::BareNavigate,
                RuleName("BarePeriodicLoop") to ::BarePeriodicLoop,
                RuleName("BarePopBackStack") to ::BarePopBackStack,
                RuleName("HardcodedUiText") to ::HardcodedUiText,
            ),
        )
}
