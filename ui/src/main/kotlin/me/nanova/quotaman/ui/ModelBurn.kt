package me.nanova.quotaman.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.nanova.quotaman.domain.ModelBurn
import me.nanova.quotaman.domain.MonitorState
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.latestModelBurnDate
import me.nanova.quotaman.domain.modelBurn
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun ModelBurnSection(
    state: MonitorState,
    providers: List<Provider>,
    start: LocalDate,
    today: LocalDate,
    selected: LocalDate,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val rows = state.modelBurn(providers, selected)
    val latest = if (rows.isEmpty()) state.latestModelBurnDate(providers, start, today) else selected
    val shown = if (rows.isEmpty() && latest != null) state.modelBurn(providers, latest) else rows
    val date = latest ?: selected
    SettingsCard {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onToggle).semantics {
                heading()
                stateDescription = if (expanded) "Expanded" else "Collapsed"
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("By model", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            QuotaIcon("Expand", Modifier.rotate(if (expanded) 180f else 0f))
        }
        if (!expanded) return@SettingsCard
        Text(
            date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (shown.isEmpty()) {
            Text(
                if (state.demo) "No sample model totals for this date."
                else "No provider reported tokens by model for this date. Grok Build and Copilot can include a model on each billing row.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            if (rows.isEmpty() && latest != null && latest != selected) {
                Text(
                    "No model totals for the selected day. Showing ${latest.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ModelBurnBars(shown)
            Text(
                "Bars compare tokens for the selected date. Codex, Claude, Gemini and Antigravity currently report daily totals or quota, not a model split.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun ModelBurnBars(rows: List<ModelBurn>) {
    val peak = rows.maxOf { it.tokens }.coerceAtLeast(1.0)
    val total = rows.sumOf { it.tokens }.coerceAtLeast(1.0)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { row ->
            val accent = colorResource(row.provider.accentRes)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(row.model, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        Text(row.provider.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        "${number(row.tokens)} · ${((row.tokens / total) * 100).toInt()}%",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                Row(
                    Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                ) {
                    Box(
                        Modifier.fillMaxWidth((row.tokens / peak).toFloat().coerceIn(0.02f, 1f))
                            .height(10.dp)
                            .background(accent, RoundedCornerShape(50)),
                    )
                }
            }
        }
    }
}
