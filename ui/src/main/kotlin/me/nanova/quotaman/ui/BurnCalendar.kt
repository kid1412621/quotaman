package me.nanova.quotaman.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import me.nanova.quotaman.domain.*
import me.nanova.quotaman.ui.theme.MdSpacing
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun BurnScreen(
    state: MonitorState,
    today: LocalDate,
    request: MonitorLink.Burn?,
    onHandled: () -> Unit,
    onAccounts: () -> Unit,
    onGrokBilling: () -> Unit,
    onGrokUsage: () -> Unit,
) {
    val providers = state.monitoredProviders
    val list = rememberLazyListState()
    val showOverall = providers.size > 1
    var metrics by rememberSaveable(state.demo) { mutableStateOf(mapOf<Provider?, String>()) }
    var selectedDay by rememberSaveable(state.demo, today) { mutableLongStateOf(today.toEpochDay()) }
    var overallOpen by rememberSaveable { mutableStateOf(true) }
    var providersOpen by rememberSaveable { mutableStateOf(true) }
    var modelsOpen by rememberSaveable { mutableStateOf(true) }
    var collapsedProviders by rememberSaveable { mutableStateOf(listOf<String>()) }
    if (providers.isEmpty()) {
        EmptyAccounts(onAccounts)
        return
    }
    val start = today.minusDays(84L + today.dayOfWeek.value - 1)
    val position = (selectedDay.coerceIn(start.toEpochDay(), today.toEpochDay()) - start.toEpochDay()).toInt()
    val calendar: @Composable (Provider?, Boolean, () -> Unit) -> Unit = { provider, expanded, onToggle ->
        val windows = remember(state, provider, today) {
            if (provider == null) state.combinedBurn(providers, start, today)
            else state.calendarSeries(provider, start, today)
        }
        BurnCalendar(
            provider, windows, state.demo, start, today, position,
            account = provider?.takeUnless { state.demo }?.let { state.accounts[it] },
            onGrokUsage = onGrokUsage,
            onGrokBilling = onGrokBilling,
            onSelect = { selectedDay = start.toEpochDay() + it },
            metric = metrics[provider], onMetric = { metrics = metrics + (provider to it) },
            expanded = expanded, onToggle = onToggle,
            nested = showOverall && provider != null,
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = MdSpacing.sm)) {
        val columns = ((maxWidth - 8.dp) / 332.dp).toInt().coerceIn(1, providers.size)
        val rows = providers.chunked(columns)
        LaunchedEffect(request) {
            if (request == null) return@LaunchedEffect
            request.metric?.takeUnless { request.models }?.let { metrics = metrics + (request.provider to it) }
            if (request.provider != null || request.metric != null) selectedDay = today.toEpochDay()
            if (request.models) modelsOpen = true
            if (request.provider != null) {
                providersOpen = true
                collapsedProviders = collapsedProviders - request.provider.name
            } else if (!request.models) overallOpen = true
            list.requestScrollToItem(burnTargetIndex(request, rows, providersOpen))
            onHandled()
        }
        val shape = MaterialTheme.shapes.extraLarge
        val square = CornerSize(0.dp)
        val groupColor = MaterialTheme.colorScheme.surfaceContainer
        LazyColumn(state = list, contentPadding = PaddingValues(vertical = MdSpacing.sm)) {
            if (showOverall) {
                item(key = "overall") {
                    calendar(null, overallOpen) { overallOpen = !overallOpen }
                    Spacer(Modifier.height(12.dp))
                }
                item(key = "providers") {
                    Surface(
                        color = groupColor,
                        shape = if (providersOpen) shape.copy(bottomStart = square, bottomEnd = square) else shape,
                    ) {
                        SectionToggle("By provider", providersOpen, onToggle = { providersOpen = !providersOpen })
                    }
                }
            }
            // Keep each row addressable by widget links while drawing one continuous group.
            if (!showOverall || providersOpen) {
                itemsIndexed(rows, key = { _, row -> row.first().name }) { index, row ->
                    val last = index == rows.lastIndex
                    val panel = if (!showOverall) Modifier else Modifier
                        .background(groupColor, if (last) shape.copy(topStart = square, topEnd = square) else RectangleShape)
                        .padding(start = 8.dp, end = 8.dp, bottom = if (last) 8.dp else 4.dp)
                    Row(panel.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { provider ->
                            key(provider) {
                                Box(Modifier.weight(1f)) {
                                    calendar(provider, provider.name !in collapsedProviders) {
                                        collapsedProviders = if (provider.name in collapsedProviders) collapsedProviders - provider.name
                                        else collapsedProviders + provider.name
                                    }
                                }
                            }
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            item(key = "models") {
                Spacer(Modifier.height(12.dp))
                ModelBurnSection(
                    state, providers, start, today,
                    expanded = modelsOpen, onToggle = { modelsOpen = !modelsOpen },
                )
            }
        }
    }
}

internal fun burnTargetIndex(request: MonitorLink.Burn, rows: List<List<Provider>>, providersOpen: Boolean): Int {
    val grouped = rows.size > 1 || rows.firstOrNull().orEmpty().size > 1
    val offset = if (grouped) 2 else 0
    if (request.models) return offset + if (!grouped || providersOpen) rows.size else 0
    val index = rows.indexOfFirst { request.provider in it }
    return if (index < 0) 0 else offset + index
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SectionToggle(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    titleContent: (@Composable RowScope.() -> Unit)? = null,
) {
    val haptics = LocalHapticFeedback.current
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "Section expand",
    )
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(
                role = Role.Button,
                onClick = {
                    haptics.performHapticFeedback(
                        if (expanded) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn,
                    )
                    onToggle()
                },
            )
            .semantics {
                heading()
                stateDescription = if (expanded) "Expanded" else "Collapsed"
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MdSpacing.xs),
    ) {
        leading?.invoke()
        if (titleContent != null) titleContent()
        else Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
        trailing?.invoke()
        QuotaIcon(
            "Expand",
            Modifier.rotate(rotation).semantics {
                contentDescription = if (expanded) "Collapse $title" else "Expand $title"
            },
        )
    }
}

private fun shortMetric(label: String) = when (label) {
    "5-hour window" -> "5h"
    "Weekly limit" -> "Weekly"
    else -> label
}

internal fun copilotBurnNote(plan: String?, reported: Boolean, value: Double?, isToday: Boolean): String {
    if (reported) return "GitHub reports daily usage in UTC."
    if (!plan.equals("Free", ignoreCase = true)) {
        return "GitHub reports load newest first. Where a value is missing, the chart uses changes observed on this device."
    }
    val tracking = "Copilot Free has no daily billing history. Burn compares quota readings on this device."
    return when {
        value == null && isToday -> "$tracking The first reading sets the baseline. Refresh again after using Copilot."
        value == null -> "$tracking A blank day means there were no comparable readings. Earlier usage can’t be reconstructed."
        value == 0.0 -> "$tracking Zero means usage didn’t increase between refreshes. Earlier usage isn’t counted."
        else -> "$tracking Usage before the first reading is excluded."
    }
}

private fun codexReportNote(account: Account?, today: LocalDate): String {
    val reading = account?.reading
    return when {
        account?.status != AccountStatus.CONNECTED -> "Check the Codex connection to refresh daily tokens."
        reading == null || reading.fetchedAt.atZone(ZoneId.systemDefault()).toLocalDate() != today ->
            "Refresh Codex to check today’s tokens."
        else -> when (reading.tokenReportStatus) {
            TokenReportStatus.UNAVAILABLE -> "Quota refreshed, but the token request failed. Try refreshing again."
            TokenReportStatus.UNREADABLE -> "Quotaman couldn’t read the Codex token report."
            TokenReportStatus.EMPTY -> "Codex returned no daily token totals."
            TokenReportStatus.RECEIVED -> "The latest Codex report has no token count for today."
            null -> "Refresh Codex to check today’s tokens."
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BurnCalendar(
    provider: Provider?,
    windows: List<BurnSeries>,
    demo: Boolean,
    start: LocalDate,
    today: LocalDate,
    position: Int,
    account: Account?,
    onGrokBilling: () -> Unit,
    onGrokUsage: () -> Unit,
    onSelect: (Int) -> Unit,
    metric: String?,
    onMetric: (String) -> Unit,
    expanded: Boolean,
    onToggle: () -> Unit,
    nested: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val feedback = LocalHapticFeedback.current
    SettingsCard(
        containerColor = when {
            provider == null -> colors.primaryContainer
            nested -> colors.surfaceContainerLowest
            else -> colors.surfaceContainerLow
        },
        shape = if (nested) RoundedCornerShape(20.dp) else MaterialTheme.shapes.extraLarge,
        header = {
            SectionToggle(
                title = provider?.label ?: "Overall",
                expanded = expanded,
                onToggle = onToggle,
                leading = provider?.let { { if (nested) ProviderGlyph(it, 24.dp) else ProviderMark(it) } },
                trailing = if (demo) {
                    { StatusTag("Demo", colors.secondaryContainer, colors.onSecondaryContainer) }
                } else null,
                titleContent = if (provider == null) null else {
                    { ProviderName(provider, Modifier.weight(1f)) }
                },
            )
        },
        showContent = expanded,
    ) {
        val dashboard = account?.connectionMethod == ConnectionMethod.GROK_DASHBOARD
        if (provider == Provider.GROK) {
            if (!demo && account != null) {
                val linked = account.grokBillingLinked
                val status = account.reading?.tokenReportStatus
                val active = dashboard || linked
                val online = account.status == AccountStatus.CONNECTED
                val noTotals = status == TokenReportStatus.EMPTY && account.grokBillingDates.isEmpty()
                val needsHelp = !active || noTotals || status == TokenReportStatus.UNREADABLE ||
                    status == TokenReportStatus.UNAVAILABLE
                val note = when {
                    !online && !account.showingCache -> "Refresh your Grok connection to sync usage."
                    !online && !linked -> "Refresh to link billing and update usage. Saved totals stay available."
                    !online -> "Refresh to update usage. Saved totals stay available."
                    !active -> "Link Billing V2 to sync daily tokens for the last 91 days."
                    status == TokenReportStatus.UNREADABLE -> "Couldn’t read Billing V2. Check your billing sign-in."
                    status == TokenReportStatus.UNAVAILABLE -> "Token sync failed. Saved totals are unchanged. Refresh to retry."
                    status == null -> "Syncing personal token history…"
                    noTotals -> "Billing V2 returned no personal coding tokens."
                    else -> null
                }
                if (note != null) Text(note, style = MaterialTheme.typography.bodySmall)
                when (grokBillingAction(account, needsHelp)) {
                    GrokBillingAction.MANAGE ->
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = onGrokBilling) { Text("Manage billing") }
                    GrokBillingAction.LINK ->
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = onGrokBilling) { Text("Link Billing V2") }
                    GrokBillingAction.NONE -> Unit
                }
                TextButton(shapes = ButtonDefaults.shapes(), onClick = onGrokUsage) { Text("Open Grok usage") }
                if (windows.none { window -> window.values.any { it != null } }) {
                    if (!dashboard) Text("Daily quota tracking starts after two comparable refreshes.",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    return@SettingsCard
                }
            }
            Spacer(Modifier.height(MdSpacing.xxs))
        }
        if (windows.isEmpty()) {
            Text(when (provider) {
                null -> "No providers report token totals yet."
                Provider.COPILOT -> when {
                    account?.reading?.subscriptionPlan.equals("Free", ignoreCase = true) ->
                        "Copilot Free has no daily billing history. Refresh Copilot to start tracking quota changes on this device."
                    account?.dailyReports.isNullOrEmpty() -> "Checking GitHub for daily usage reports."
                    else -> "GitHub hasn’t reported daily usage for this provider."
                }
                else -> "No usage counter available for this provider yet."
            })
            return@SettingsCard
        }
        val window = windows.selectedBurnSeries(metric)
        val date = start.plusDays(position.toLong())
        val daily = window.key == dailyTokensBurnKey
        if (windows.size == 1 && !daily) {
            Text(window.label, style = MaterialTheme.typography.titleSmall)
        } else if (windows.size > 1) {
            val chips = windows
            val row = rememberLazyListState()
            val selectedIndex = chips.indexOf(window)
            LaunchedEffect(selectedIndex, window.key) {
                val layout = row.layoutInfo
                val selected = layout.visibleItemsInfo.find { it.index == selectedIndex }
                if (selected == null || selected.offset < layout.viewportStartOffset ||
                    selected.offset + selected.size > layout.viewportEndOffset
                ) row.scrollToItem(selectedIndex)
            }
            LazyRow(state = row, horizontalArrangement = Arrangement.spacedBy(MdSpacing.xs)) {
                items(chips.size, key = { chips[it].key }) { index ->
                    val item = chips[index]
                    val label = shortMetric(item.label)
                    FilterChip(
                        selected = item.key == window.key,
                        onClick = {
                            onMetric(item.key)
                            if (item.key != window.key) feedback.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        },
                        label = {
                            Text(label, maxLines = 1, modifier = Modifier.clearAndSetSemantics {
                                contentDescription = item.label
                            })
                        },
                    )
                }
            }
        }
        val source = when {
            demo || provider == null -> null
            provider == Provider.CODEX && window.unit == "tokens" -> if (date in window.reportedDates) "Codex daily report" else null
            provider == Provider.GROK && window.unit == "tokens" -> when {
                date !in window.reportedDates -> null
                account != null && date in account.grokBillingDates -> "Billing V2"
                else -> "Previously saved usage"
            }
            provider == Provider.COPILOT && date in window.reportedDates -> "GitHub daily report · UTC"
            provider == Provider.COPILOT && window.values[position] == null -> null
            else -> "Local tracking"
        }
        BurnChart(provider, window, start, today, position, onSelect, source)
        Text(when {
            !demo && provider == Provider.CODEX && daily && date == today && window.values[position] == null ->
                codexReportNote(account, today)
            !demo && provider == Provider.CODEX && window.unit == "tokens" && window.values[position] == null ->
                "No Codex token count for this date. The calendar shows reported tokens only."
            !demo && window.unit == "%" && date == today && window.values[position] == null ->
                "No comparable refreshes yet today. A limit reset or a gap between readings can interrupt tracking."
            provider == null && window.values[position] == null ->
                "No provider has a token count for this date."
            provider == null -> "Only providers that report tokens are included."
            demo -> "Sample activity. Select a day to compare providers."
            provider == Provider.COPILOT -> copilotBurnNote(
                account?.reading?.subscriptionPlan, date in window.reportedDates, window.values[position], date == today,
            )
            provider == Provider.GROK && window.unit == "tokens" && window.values[position] == null ->
                "No personal token count for this date."
            provider == Provider.GROK && window.unit == "tokens" ->
                "Grok Build and Cursor usage includes prompt, completion and cache tokens by local date."
            provider == Provider.GROK -> "Daily quota changes are measured between refreshes."
            provider == Provider.CODEX && window.unit == "tokens" ->
                "Daily totals from Codex use its reporting dates. Recent days may arrive late."
            provider == Provider.CODEX && windows.none { it.unit == "tokens" } ->
                codexReportNote(account, today)
            window.values.all { it == null } -> "History starts after two comparable refreshes. Earlier usage isn’t counted."
            else -> "Changes are counted on the day of refresh. Gaps and resets can hide usage."
        }, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        if (provider == Provider.CODEX && account != null) {
            CodexModelBreakdown(account.codexModels, date, start, today) { selected ->
                onSelect((selected.toEpochDay() - start.toEpochDay()).toInt())
            }
        }
    }
}

internal fun IntSize.burnDayAt(point: Offset, last: Int): Int? {
    if (point.x < 0 || point.x >= width || point.y < 0 || point.y >= height) return null
    val week = (point.x * 13 / width).toInt()
    val weekday = (point.y * 7 / height).toInt()
    return (week * 7 + weekday).takeIf { it <= last }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ColumnScope.BurnChart(
    provider: Provider?,
    window: BurnSeries,
    start: LocalDate,
    today: LocalDate,
    position: Int,
    onSelect: (Int) -> Unit,
    source: String?,
) {
    val colors = MaterialTheme.colorScheme
    val feedback = LocalHapticFeedback.current
    val values = window.values
    val last = values.lastIndex
    val peak = values.filterNotNull().maxOrNull()?.takeIf { it > 0 } ?: 1.0
    val date = start.plusDays(position.toLong()).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    val summary = values[position]?.let { value ->
        val unit = when (window.unit) {
            "%" -> "percentage points"
            else -> window.unit
        }
        "${number(value)} ${if (value == 1.0) unit.removeSuffix("s") else unit}"
    } ?: when {
        window.unit == "tokens" -> "No token report"
        window.unit == "%" -> "No comparison"
        else -> "No reading"
    }
    val description = listOfNotNull(date, summary, source).joinToString(", ")
    fun select(index: Int): Boolean {
        if (index !in values.indices || index == position) return false
        onSelect(index)
        feedback.performHapticFeedback(HapticFeedbackType.SegmentTick)
        return true
    }
    val summaryEffects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            { select(position - 1) },
            enabled = position > 0,
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.semantics { contentDescription = "Previous day" },
        ) {
            QuotaIcon("Back")
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(date, style = MaterialTheme.typography.labelLarge)
            AnimatedContent(
                summary,
                transitionSpec = { fadeIn(summaryEffects) togetherWith fadeOut(summaryEffects) },
                label = "Daily usage",
            ) {
                Text(it, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            }
        }
        IconButton(
            { select(position + 1) },
            enabled = position < last,
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.semantics { contentDescription = "Next day" },
        ) {
            QuotaIcon("Next")
        }
    }
    val palette = listOf(colors.surfaceContainerHighest) +
        (1..4).map { lerp(colors.primaryContainer, colors.primary, it / 4f) }
    var draggedDay by remember(start, window.key) { mutableStateOf<Int?>(null) }
    val currentSelect by rememberUpdatedState(onSelect)
    val motion = if (draggedDay != null) snap<Float>() else MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val x by animateFloatAsState((position / 7).toFloat(), motion, label = "Week")
    val y by animateFloatAsState((position % 7).toFloat(), motion, label = "Weekday")
    val formatter = DateTimeFormatter.ofPattern("MMM d")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(start.format(formatter), style = MaterialTheme.typography.labelMedium)
        Text(if (window.key == dailyTokensBurnKey) "Daily tokens" else "13 weeks · Mon–Sun",
            style = MaterialTheme.typography.labelMedium)
        Text(today.format(formatter), style = MaterialTheme.typography.labelMedium)
    }
    Canvas(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 468.dp).fillMaxWidth().aspectRatio(13f / 7)
        .semantics {
            contentDescription = "Daily burn, ${provider?.label ?: "All providers"}, ${window.label}"
            stateDescription = description
            progressBarRangeInfo = ProgressBarRangeInfo(position.toFloat(), 0f..last.toFloat(), last - 1)
            setProgress { select(kotlin.math.round(it).toInt()) }
        }
        .pointerInput(last, position) {
            detectTapGestures { point ->
                size.burnDayAt(point, last)?.let { select(it) }
            }
        }
        .pointerInput(start, window.key, last, feedback) {
            detectDragGesturesAfterLongPress(
                onDragStart = { point ->
                    val day = size.burnDayAt(point, last) ?: return@detectDragGesturesAfterLongPress
                    draggedDay = day
                    currentSelect(day)
                    feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                },
                onDragEnd = {
                    if (draggedDay != null) feedback.performHapticFeedback(HapticFeedbackType.GestureEnd)
                    draggedDay = null
                },
                onDragCancel = { draggedDay = null },
            ) { change, _ ->
                val day = size.burnDayAt(change.position, last)
                if (draggedDay != null && day != null && day != draggedDay) {
                    draggedDay = day
                    currentSelect(day)
                    feedback.performHapticFeedback(HapticFeedbackType.SegmentTick)
                }
            }
        }) {
        val step = size.width / 13
        val box = Size(step * .76f, step * .76f)
        val corner = CornerRadius(step * .16f)
        values.forEachIndexed { index, value ->
            val origin = Offset((index / 7 + .12f) * step, (index % 7 + .12f) * step)
            if (value == null) drawRoundRect(colors.outlineVariant, origin, box, corner, Stroke(1.dp.toPx()))
            else {
                val index = kotlin.math.ceil(value / peak * 4).toInt().coerceIn(0, palette.lastIndex)
                drawRoundRect(palette[index], origin, box, corner)
            }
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
    // Keep optional details below the grid so they don't move the cells during a drag.
    if (source != null) {
        Text(source, modifier = Modifier.align(Alignment.CenterHorizontally),
            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center)
    }
    if (window.unit == "tokens" && values[position] == null) {
        val latest = values.indexOfLast { it != null }
        if (latest >= 0) {
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { select(latest) }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Latest tokens · ${start.plusDays(latest.toLong()).format(formatter)}")
            }
        }
    }
    if (provider == null) {
        var expanded by rememberSaveable { mutableStateOf(false) }
        TextButton(shapes = ButtonDefaults.shapes(), onClick = { expanded = !expanded }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text(if (expanded) "Hide breakdown" else "Show breakdown")
        }
        if (expanded) window.sources.forEach { (source, days) ->
            val value = days[position]
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ProviderName(source, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(when {
                    value == null -> "No reading"
                    else -> number(value)
                }, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

internal enum class GrokBillingAction { LINK, MANAGE, NONE }

internal fun grokBillingAction(account: Account, needsHelp: Boolean): GrokBillingAction = when {
    account.grokBillingLinked -> GrokBillingAction.MANAGE
    account.status == AccountStatus.CONNECTED && needsHelp -> GrokBillingAction.LINK
    else -> GrokBillingAction.NONE
}

internal fun canLinkGrokBilling(account: Account) = account.status == AccountStatus.CONNECTED
