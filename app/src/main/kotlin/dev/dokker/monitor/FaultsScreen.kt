package dev.dokker.monitor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.dokker.obd.CarState
import dev.dokker.obd.Dtc

@Composable
fun FaultsScreen(car: CarState, onReadAgain: () -> Unit) {
    val faults = car.faults
    LazyColumn(contentPadding = PaddingValues(16.dp), modifier = Modifier.fillMaxSize()) {
        item {
            Text("Fault codes", style = MaterialTheme.typography.headlineSmall)
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    when (faults?.engineLightOn) {
                        true -> "Engine light: on"
                        false -> "Engine light: off"
                        null -> "Engine light: not reported"
                    },
                    color = if (faults?.engineLightOn == true) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = onReadAgain, enabled = car.live && !car.readingFaults) {
                    Text(if (car.readingFaults) "Reading" else "Read again")
                }
            }
        }
        codes("Stored", "Confirmed by the car.", faults?.stored, "No stored faults.")
        codes("Pending", "Seen recently, but not confirmed yet.", faults?.pending, "No pending faults.")
        item {
            Text(
                "This app only reads. It cannot clear codes or change anything in the car.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 32.dp),
            )
        }
    }
}

private fun LazyListScope.codes(title: String, meaning: String, codes: List<Dtc>?, none: String) {
    item {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 28.dp))
        Text(
            when {
                codes == null -> "The car did not answer this question, so there may or may not be faults."
                codes.isEmpty() -> none
                else -> meaning
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )
    }
    items(codes.orEmpty()) { dtc ->
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
            Text(dtc.code, Modifier.width(84.dp).alignByBaseline(), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
            Text(dtc.description ?: "No description in this app yet. Search for the code with \"Renault 1.5 dCi\".", Modifier.weight(1f).alignByBaseline())
        }
    }
}
