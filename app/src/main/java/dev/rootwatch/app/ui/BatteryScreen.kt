package dev.rootwatch.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.rootwatch.app.data.BatteryItem
import dev.rootwatch.app.data.BatteryReport
import dev.rootwatch.app.data.TabState
import java.util.Locale

@Composable
fun BatteryScreen(
    state: TabState<BatteryReport>,
    onRetry: () -> Unit,
    onReset: () -> Unit,
) {
    var confirm by remember { mutableStateOf(false) }
    val context = LocalContext.current

    TabContainer(state, onRetry) { report ->
        val maxPct = report.items.maxOfOrNull { it.percent } ?: 1.0
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { SummaryCard(report) }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { confirm = true }, modifier = Modifier.weight(1f)) {
                        Text("Reset stats")
                    }
                    OutlinedButton(
                        onClick = { copyToClipboard(context, report.diagnostics) },
                        modifier = Modifier.weight(1f),
                    ) { Text("Copy diagnostics") }
                }
            }
            item {
                Text(
                    "Apps by estimated real share of battery capacity",
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            if (report.items.isEmpty()) {
                item {
                    Text(
                        if (report.capacityMah == null) "Battery capacity was not reported, so percentages cannot be computed."
                        else "No app is above 0.05% of capacity yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text("Parser diagnostics", style = MaterialTheme.typography.titleSmall)
                            Text(
                                report.diagnostics,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }
            }
            items(report.items, key = { it.key }) { BatteryRow(it, maxPct) }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Reset battery stats?") },
            text = { Text("Runs dumpsys batterystats --reset. All collected usage since the last charge is cleared.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    onReset()
                }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SummaryCard(r: BatteryReport) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Since last charge", style = MaterialTheme.typography.titleMedium)
            StatRow("Capacity", r.capacityMah?.let { String.format(Locale.US, "%.0f mAh", it) } ?: "not reported")
            StatRow("Computed drain", fmt(r.computedMah, r.capacityMah))
            StatRow("Actual drain", fmtRange(r.actualLowMah, r.actualHighMah, r.capacityMah))
            StatRow("Total discharge", fmt(r.dischargeMah, r.capacityMah))
            StatRow("Screen-on drain", fmt(r.screenOnMah, r.capacityMah))
            StatRow("Screen-off drain", fmt(r.screenOffMah, r.capacityMah))
            if (r.hiddenCount > 0) {
                Text(
                    "${r.hiddenCount} entries below 0.05% hidden",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun BatteryRow(item: BatteryItem, maxPct: Double) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(item.app)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        item.app.label,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        item.app.packageName ?: "uid ${item.token}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        String.format(Locale.US, "%.2f%%", item.percent),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        String.format(Locale.US, "~%.1f mAh (raw %.1f)", item.mah, item.rawMah),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val times = listOfNotNull(
                item.fgMs.takeIf { it >= 1000 }?.let { "FG: ${fmtDuration(it)}" },
                item.cpuMs.takeIf { it >= 1000L }?.let { "CPU: ${fmtDuration(it)}" },
                item.bgMs.takeIf { it >= 1000 }?.let { "BG: ${fmtDuration(it)}" },
            ).joinToString(" • ")
            if (times.isNotEmpty()) {
                Text(
                    times,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            LinearProgressIndicator(
                progress = { (item.percent / maxPct).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
            )
        }
    }
}

private fun fmt(v: Double?, cap: Double?): String = when {
    v == null -> "n/a"
    cap != null && cap > 0 -> String.format(Locale.US, "%.1f mAh (%.2f%%)", v, v / cap * 100)
    else -> String.format(Locale.US, "%.1f mAh", v)
}

private fun fmtRange(lo: Double?, hi: Double?, cap: Double?): String = when {
    lo == null -> "n/a"
    hi == null -> fmt(lo, cap)
    cap != null && cap > 0 -> String.format(
        Locale.US, "%.0f-%.0f mAh (%.1f-%.1f%%)", lo, hi, lo / cap * 100, hi / cap * 100,
    )
    else -> String.format(Locale.US, "%.0f-%.0f mAh", lo, hi)
}

private fun fmtDuration(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val sec = total % 60
    return when {
        h > 0 -> "${h}h ${m}m"
        m > 0 -> "${m}m ${sec}s"
        else -> "${sec}s"
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm?.setPrimaryClip(ClipData.newPlainText("RootWatch diagnostics", text))
}
