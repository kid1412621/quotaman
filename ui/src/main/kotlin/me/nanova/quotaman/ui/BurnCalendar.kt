package me.nanova.quotaman.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import me.nanova.quotaman.domain.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun BurnCalendar(provider: Provider, state: MonitorState, reading: Reading, today: LocalDate) {
    val windows = reading.burnWindows
    if (windows.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val feedback = LocalHapticFeedback.current
    var key by rememberSaveable(provider, state.demo) { mutableStateOf(windows.firstOrNull { it.unit == "tokens" }?.burnKey) }
    val window = windows.find { it.burnKey == key } ?: windows.first()
    val history = state.accounts[provider]?.burn.orEmpty()
    val start = today.minusDays(84L + today.dayOfWeek.value - 1)
    val last = (today.toEpochDay() - start.toEpochDay()).toInt()
    var position by rememberSaveable(today.toString(), provider, state.demo) { mutableIntStateOf(last) }
    val values = remember(history, window.burnKey, state.demo, start, last) {
        state.burnValues(provider, window, start, today)
    }
    val peak = values.filterNotNull().maxOrNull()?.takeIf { it > 0 } ?: 1.0
    val date = start.plusDays(position.toLong()).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    val unit = if (window.unit == "%") "percentage points" else window.unit
    val summary = values[position]?.let { "${number(it)} $unit" } ?: "No reading"
    fun select(index: Int): Boolean {
        if (index !in values.indices || index == position) return false
        position = index
        feedback.performHapticFeedback(HapticFeedbackType.SegmentTick)
        return true
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(if (state.demo) "Daily burn · Demo" else "Daily burn")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                windows.forEach { item ->
                    FilterChip(selected = window == item, onClick = {
                        if (window != item) {
                            key = item.burnKey
                            feedback.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        }
                    }, label = { Text(item.displayLabel()) })
                }
            }
            val palette = listOf(colors.surfaceContainerHighest) +
                (1..4).map { lerp(colors.primaryContainer, colors.primary, it / 4f) }
            val x by animateFloatAsState((position / 7).toFloat(), MaterialTheme.motionScheme.fastSpatialSpec(), label = "Week")
            val y by animateFloatAsState((position % 7).toFloat(), MaterialTheme.motionScheme.fastSpatialSpec(), label = "Weekday")
            val formatter = DateTimeFormatter.ofPattern("MMM d")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(start.format(formatter), style = MaterialTheme.typography.labelMedium)
                Text("13 weeks · Mon–Sun", style = MaterialTheme.typography.labelMedium)
                Text(today.format(formatter), style = MaterialTheme.typography.labelMedium)
            }
            Canvas(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 468.dp).fillMaxWidth().aspectRatio(13f / 7)
                .semantics {
                    contentDescription = "Daily burn, ${window.label}"
                    stateDescription = "$date, $summary"
                    progressBarRangeInfo = ProgressBarRangeInfo(position.toFloat(), 0f..last.toFloat(), last - 1)
                    setProgress { select(kotlin.math.round(it).toInt()) }
                }
                .pointerInput(last) {
                    detectTapGestures { point ->
                        select((point.x * 13 / size.width).toInt() * 7 + (point.y * 7 / size.height).toInt())
                    }
                }) {
                val step = size.width / 13
                val box = Size(step * .76f, step * .76f)
                val corner = CornerRadius(step * .16f)
                values.forEachIndexed { index, value ->
                    val origin = Offset((index / 7 + .12f) * step, (index % 7 + .12f) * step)
                    if (value == null) drawRoundRect(colors.outlineVariant, origin, box, corner, Stroke(1.dp.toPx()))
                    else drawRoundRect(palette[kotlin.math.ceil(value / peak * 4).toInt()], origin, box, corner)
                }
                drawRoundRect(colors.onSurface, Offset((x + .05f) * step, (y + .05f) * step),
                    Size(step * .9f, step * .9f), corner, Stroke(2.dp.toPx()))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Zero", style = MaterialTheme.typography.labelSmall)
                palette.forEach { Box(Modifier.size(14.dp).background(it, MaterialTheme.shapes.extraSmall)) }
                Text("Peak", style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.weight(1f))
                Text("Outline = no data", style = MaterialTheme.typography.labelSmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ select(position - 1) }, enabled = position > 0, modifier = Modifier.semantics { contentDescription = "Previous day" }) {
                    QuotaIcon("Back")
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(date, style = MaterialTheme.typography.labelLarge)
                    AnimatedContent(summary, label = "Daily usage") {
                        Text(it, style = MaterialTheme.typography.titleMedium)
                    }
                }
                IconButton({ select(position + 1) }, enabled = position < last, modifier = Modifier.semantics { contentDescription = "Next day" }) {
                    QuotaIcon("Next")
                }
            }
            Text(when {
                state.demo -> "Sample activity. Select a day to see its usage."
                values.all { it == null } -> "History starts after two comparable refreshes. Earlier usage isn’t counted."
                else -> "Changes are counted on the day of refresh. Gaps and resets can hide usage."
            }, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}
