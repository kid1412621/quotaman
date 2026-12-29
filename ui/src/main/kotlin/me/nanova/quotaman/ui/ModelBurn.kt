package me.nanova.quotaman.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.nanova.quotaman.ui.theme.MdSpacing
import me.nanova.quotaman.domain.CodexModelHistory
import me.nanova.quotaman.domain.ModelBurn
import me.nanova.quotaman.domain.MonitorState
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.modelBurn
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CodexModelBreakdown(
    history: CodexModelHistory,
    date: LocalDate,
    start: LocalDate,
    today: LocalDate,
    onSelect: (LocalDate) -> Unit,
) {
    val rows = history.rows(date)
    val formatter = DateTimeFormatter.ofPattern("MMM d")
    val colors = MaterialTheme.colorScheme
    Spacer(Modifier.height(MdSpacing.xxs))
    Text("Model activity · ${date.format(formatter)}", style = MaterialTheme.typography.titleSmall)
    if (rows.isEmpty()) {
        val latest = (history.usage.keys + history.turns.keys).filter { it in start..today }.maxOrNull()
        Text("No model activity reported for this day.", style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant)
        if (latest != null && latest != date) {
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { onSelect(latest) }) {
                Text("Latest model activity · ${latest.format(formatter)}")
            }
        }
        return
    }
    val percent = NumberFormat.getPercentInstance().apply { maximumFractionDigits = 2 }
    val accent = colorResource(Provider.CODEX.accentRes)
    rows.forEach { row ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(row.model, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                val share = row.share
                val label = when {
                    share == null -> null
                    share > 0 && share < 0.0001 -> "<${percent.format(0.0001)}"
                    else -> percent.format(share)
                }
                val turns = row.turns?.let { if (it == 1L) "1 turn" else "$it turns" }
                Text(listOfNotNull(label, turns).joinToString(" · "), style = MaterialTheme.typography.labelLarge)
            }
            row.share?.let { share ->
                LinearProgressIndicator(
                    progress = { share.toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                    color = accent,
                    trackColor = colors.surfaceContainerHighest,
                    strokeCap = StrokeCap.Round,
                )
            }
        }
    }
    Text("Percentages show each model’s share of reported allowance use for this day. Tokens are reported only for all models combined.",
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
}

@Composable
internal fun ModelBurnSection(
    state: MonitorState,
    providers: List<Provider>,
    start: LocalDate,
    today: LocalDate,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    SettingsCard(
        header = { SectionToggle("By model", expanded, onToggle = onToggle) },
        showContent = expanded,
    ) {
        val rows = remember(state, providers, start, today) { state.modelBurn(providers, start, today) }
        val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        Text(
            "${start.format(formatter)} – ${today.format(formatter)}",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (rows.isEmpty()) {
            Text(
                if (state.demo) "No sample model totals in this range."
                else "No provider reported token totals in this range.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            ModelBurnBars(rows)
            if (rows.any { it.turnShare != null }) {
                Text("≈ Codex tokens are estimated from each model’s share of turns each day.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (rows.any { it.model == "All models" }) {
                Text("All models includes only days without a model breakdown.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun ModelBurnBars(rows: List<ModelBurn>) {
    val peak = rows.maxOf { it.tokens }.coerceAtLeast(1.0)
    val total = rows.sumOf { it.tokens }.coerceAtLeast(1.0)
    val percent = NumberFormat.getPercentInstance().apply { maximumFractionDigits = 1 }
    fun share(value: Double) = if (value < 0.001) "<${percent.format(0.001)}" else percent.format(value)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { row ->
            val accent = colorResource(row.provider.accentRes)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ProviderGlyph(row.provider)
                    Column(Modifier.weight(1f)) {
                        Text(row.model, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        val subtitle = row.turnShare?.let { "${row.provider.label} · ${share(it)} of turns" } ?: row.provider.label
                        Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val prefix = if (row.turnShare == null) "" else "≈"
                    Text(
                        "$prefix${number(row.tokens)} · ${share(row.tokens / total)}",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                LinearProgressIndicator(
                    progress = { (row.tokens / peak).toFloat().coerceIn(0.02f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(10.dp),
                    color = accent,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    strokeCap = StrokeCap.Round,
                )
            }
        }
    }
}
