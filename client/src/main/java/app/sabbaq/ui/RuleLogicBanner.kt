package app.sabbaq.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import app.sabbaq.R

/**
 * The price and time rule said as one sentence (audit 31-13): «يقبل سبّاق العرض إذا كانت الأجرة 15 فأكثر و الوصول
 * خلال 8 دقائق». Built from the same fields the engine reads, so «و» and «أو» read as what they do.
 */
@Composable
internal fun RuleLogicBanner(draft: FilterDraft) {
    val price = draft.minPrice.trim().takeIf { draft.priceEnabled && it.isNotEmpty() }
    val maxPrice = draft.maxPrice.trim().takeIf { draft.priceEnabled && it.isNotEmpty() && it != "0" }
    val minTime = draft.minTime.trim().takeIf { draft.timeEnabled && it.isNotEmpty() && it != "0" }
    val maxTime = draft.maxTime.trim().takeIf { draft.timeEnabled && it.isNotEmpty() }
    val pricePart = when {
        price != null && maxPrice != null -> stringResource(R.string.rule_price_range, price, maxPrice)
        price != null -> stringResource(R.string.rule_price_min, price)
        maxPrice != null -> stringResource(R.string.rule_price_max, maxPrice)
        else -> null
    }
    val timePart = when {
        minTime != null && maxTime != null -> stringResource(R.string.rule_time_range, minTime, maxTime)
        maxTime != null -> stringResource(R.string.rule_time_max, maxTime)
        minTime != null -> stringResource(R.string.rule_time_min, minTime)
        else -> null
    }
    val text = when {
        pricePart != null && timePart != null -> stringResource(R.string.rule_sentence_two, pricePart,
            stringResource(if (draft.logicOr) R.string.rule_or else R.string.rule_and), timePart)
        pricePart != null || timePart != null -> stringResource(R.string.rule_sentence_one, pricePart ?: timePart!!)
        else -> stringResource(R.string.rule_sentence_none)
    }
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.testTag("rule-sentence"))
}
