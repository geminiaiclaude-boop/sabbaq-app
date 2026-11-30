package app.sabbaq.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.sabbaq.R
import androidx.compose.ui.res.stringResource
import app.sabbaq.core.OfferStatsTotals
import app.sabbaq.stats.OfferStatsStore
import app.sabbaq.ui.theme.LocalSabbaqBrand
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
internal fun OfferStatsCard(modifier: Modifier = Modifier, onFixReason: ((String) -> Unit)? = null) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(context) { OfferStatsStore.init(context) }
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) OfferStatsStore.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val snapshot by OfferStatsStore.snapshots.collectAsState()
    val numberFormat = remember { NumberFormat.getIntegerInstance(SabbaqLocale) }
    val displayDate = remember(snapshot.date) {
        runCatching { LocalDate.parse(snapshot.date).format(DateTimeFormatter.ofPattern("d MMMM yyyy", sabbaqDateLocale())) }
            .getOrDefault(snapshot.date)
    }

    SabbaqCard(
        title = stringResource(R.string.osc_title),
        subtitle = stringResource(R.string.osc_sub),
        modifier = modifier,
    ) {
        Text(stringResource(R.string.osc_today_date, displayDate), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        PeriodStatsPanel(stringResource(R.string.osc_today), snapshot.today, numberFormat)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        PeriodStatsPanel(stringResource(R.string.osc_week), snapshot.week, numberFormat)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        PeriodStatsPanel(stringResource(R.string.osc_month), snapshot.month, numberFormat)

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(stringResource(R.string.osc_top_reject), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        val topReasons = snapshot.today.topRejectionReasons(3)
        if (topReasons.isEmpty()) {
            Text(stringResource(R.string.osc_no_rejected), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            topReasons.forEach { (reason, count) ->
                // A top reason opens the condition behind it (audit 31-11).
                Row(Modifier.fillMaxWidth().then(if (onFixReason != null) Modifier.clickable { onFixReason(reason) }.heightIn(min = 48.dp) else Modifier),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(reasonLabel(reason).removeSuffix("."), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text(numberFormat.format(count), style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Text(
            stringResource(R.string.osc_privacy_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun PeriodStatsPanel(label: String, totals: OfferStatsTotals, numberFormat: NumberFormat) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                StatValue(stringResource(R.string.osc_visible), totals.visibleOffers, numberFormat, MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                StatValue(stringResource(R.string.osc_rejected), totals.rejectedOffers, numberFormat, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.weight(1f))
                StatValue(stringResource(R.string.osc_accepted), totals.acceptedOffers, numberFormat, LocalSabbaqBrand.current.success, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun StatValue(label: String, count: Long, numberFormat: NumberFormat, tint: Color, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(numberFormat.format(count), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = tint)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Today on the work page, under the dial (owner, 2026-11-09): seen, matched the conditions, accepted and not
 * accepted, one row of small tiles; any tile opens «النشاط والتشخيص». The same day totals as the statistics card.
 */
@Composable
internal fun TodayStatsStrip(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // The strip stays on screen across midnight: the store rolls to the new day at each midnight,
    // so yesterday's numbers never read as today's.
    LaunchedEffect(context) {
        OfferStatsStore.init(context)
        while (true) {
            OfferStatsStore.refresh()
            val now = java.time.ZonedDateTime.now()
            val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
            kotlinx.coroutines.delay(java.time.Duration.between(now, midnight).toMillis() + 1_000L)
        }
    }
    val today by OfferStatsStore.snapshots.collectAsState()
    val t = today.today
    val numbers = remember { NumberFormat.getIntegerInstance(SabbaqLocale) }
    val tiles = listOf(
        Triple(stringResource(R.string.ui_seen), t.visibleOffers, MaterialTheme.colorScheme.primary),
        // Counted by the ledger when an offer matched (ui review #38): «seen − turned down» also counted undecided offers.
        Triple(stringResource(R.string.ui_matched), t.matchedOffers, MaterialTheme.colorScheme.tertiary),
        Triple(stringResource(R.string.ui_accepted), t.acceptedOffers, LocalSabbaqBrand.current.success),
        Triple(stringResource(R.string.ui_not_accepted), t.rejectedOffers, MaterialTheme.colorScheme.onSurfaceVariant),
    )
    // The same highlight as the «باقي الشروط في طلبات تناسبك» button above it (owner, 2026-11-11): the secondary
    // button's soft grey fill, its 1.5 dp grey rim and its corners (SabbaqButtonStyle.Secondary).
    androidx.compose.material3.Card(
        modifier = modifier.fillMaxWidth().testTag("today-stats"),
        shape = MaterialTheme.shapes.medium,
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = androidx.compose.foundation.BorderStroke(1.5.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.osc_today), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tiles.forEach { (label, value, color) ->
                    Surface(
                        shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = stringResource(R.string.ui_activity), onClick = onOpen),
                    ) {
                        Column(Modifier.padding(vertical = 10.dp, horizontal = 4.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                            Text(numbers.format(value), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = color, maxLines = 1)
                            Text(label, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 2,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
