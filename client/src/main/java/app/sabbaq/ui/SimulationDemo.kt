package app.sabbaq.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.ParsedRide
import kotlinx.coroutines.delay

/**
 * «شاهد عرضًا توضيحيًا» (audit 31-15): before Accessibility is on and without any ride app, two made-up offers go through
 * the same decision the service uses, under an example rule (fare 15 or more, pickup within 8 minutes): the first is
 * accepted, the second turned down with its reason. Nothing is read or tapped outside Sabbaq.
 */
@Composable
internal fun SimulationDemo(onClose: () -> Unit) {
    val rule = remember { EngineConfig(priceEnabled = true, minPrice = 15.0, timeEnabled = true, maxTime = 8) }
    val offers = remember {
        listOf(ParsedRide(price = 22.0, minutes = 4, destination = "King Fahd Road", addresses = listOf("King Fahd Road")),
            ParsedRide(price = 11.0, minutes = 4, destination = "Olaya Street", addresses = listOf("Olaya Street")))
    }
    var shown by remember { mutableIntStateOf(0) }
    // One offer after the other, as they would arrive.
    LaunchedEffect(Unit) { while (shown < offers.size) { delay(1_200); shown++ } }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SabbaqPageHeader(stringResource(R.string.demo_title), stringResource(R.string.demo_intro))
        offers.take(shown).forEachIndexed { i, ride ->
            val d = remember(ride) { DecisionEngine.decide(ride, rule, zones = null) }
            SabbaqCard(title = stringResource(R.string.demo_offer, i + 1), modifier = Modifier.testTag("demo-offer-$i")) {
                Text(stringResource(R.string.demo_offer_line, ride.price?.toInt() ?: 0, ride.minutes ?: 0, ride.destination.orEmpty()),
                    style = MaterialTheme.typography.bodyLarge)
                Text(if (d.accept) stringResource(R.string.demo_accepted) else stringResource(R.string.demo_rejected, reasonLabel(d.reason.orEmpty()).removeSuffix(".")),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (d.accept) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
        }
        if (shown >= offers.size) {
            Text(stringResource(R.string.demo_after), style = MaterialTheme.typography.bodyMedium)
            SabbaqButton(text = stringResource(R.string.demo_close), onClick = onClose, modifier = Modifier.fillMaxWidth())
        }
    }
}
