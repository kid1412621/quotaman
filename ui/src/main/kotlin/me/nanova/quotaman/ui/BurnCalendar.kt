package me.nanova.quotaman.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import me.nanova.quotaman.domain.*
import me.nanova.quotaman.ui.theme.MdSpacing
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.text.NumberFormat
import java.util.Locale

@Composable
internal fun BurnScreen(
    state: MonitorState,
    today: LocalDate,
    request: MonitorLink.Burn?,
    onHandled: () -> Unit,
    onAccounts: () -> Unit,
    onGrokImport: (String, (LocalDate) -> Unit) -> Unit,
    grokReview: GrokImportResult.Review?,
    onGrokConfirm: (Boolean, (LocalDate) -> Unit) -> Unit,
    onGrokDismiss: () -> Unit,
    onForgetGrokLink: () -> Unit,
    onGrokUsage: () -> Unit,
) {
    val providers = state.monitoredProviders
    val grid = rememberLazyGridState()
    val showOverall = providers.size > 1
    var metrics by rememberSaveable(state.demo) { mutableStateOf(mapOf<Provider?, String>()) }
    var selectedDay by rememberSaveable(state.demo, today) { mutableLongStateOf(today.toEpochDay()) }
    val showImportedDay: (LocalDate) -> Unit = { latest ->
        metrics = metrics + (Provider.GROK to dailyTokensBurnKey)
        selectedDay = latest.toEpochDay()
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onGrokImport(uri.toString(), showImportedDay)
    }
    if (grokReview != null && !state.demo && Provider.GROK in providers) {
        GrokImportReview(grokReview, onGrokDismiss) { onGrokConfirm(it, showImportedDay) }
    }
    LaunchedEffect(request) {
        if (request == null) return@LaunchedEffect
        request.metric?.let { metrics = metrics + (request.provider to it) }
        if (request.provider != null || request.metric != null) selectedDay = today.toEpochDay()
        val index = providers.indexOf(request.provider)
        // The overview and the account heading each span a full row.
        grid.requestScrollToItem(if (showOverall && index >= 0) index + 2 else 0)
        onHandled()
    }
    if (providers.isEmpty()) {
        EmptyAccounts(onAccounts)
        return
    }
    val start = today.minusDays(84L + today.dayOfWeek.value - 1)
    val position = (selectedDay.coerceIn(start.toEpochDay(), today.toEpochDay()) - start.toEpochDay()).toInt()
    val calendar: @Composable (Provider?) -> Unit = { provider ->
        val windows = remember(state, provider, today) {
            if (provider == null) state.combinedBurn(providers, start, today)
            else state.providerBurn(provider, start, today)
        }
        BurnCalendar(
            provider, windows, state.demo, start, today, position,
            account = provider?.takeUnless { state.demo }?.let { state.accounts[it] },
            billingHistory = provider?.let { state.reading(it)?.billingHistory }.orEmpty(),
            onGrokImport = { importFile.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel", "application/octet-stream")) },
            onGrokUsage = onGrokUsage,
            forgetGrokLink = onForgetGrokLink.takeIf { state.accounts[Provider.GROK]?.grokCsvLink != null },
            onSelect = { selectedDay = start.toEpochDay() + it },
            metric = metrics[provider], onMetric = { metrics = metrics + (provider to it) },
        )
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(324.dp),
        state = grid,
        contentPadding = PaddingValues(MdSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showOverall) {
            item(key = "overall", span = { GridItemSpan(maxLineSpan) }) { calendar(null) }
            item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("By account") }
        }
        items(providers, key = { it.name }) { calendar(it) }
    }
}

private fun shortMetric(label: String) = when (label) {
    "Active providers" -> "Activity"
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

@Composable
private fun BurnCalendar(
    provider: Provider?,
    windows: List<BurnSeries>,
    demo: Boolean,
    start: LocalDate,
    today: LocalDate,
    position: Int,
    account: Account?,
    billingHistory: List<BillingPeriodUsage>,
    onGrokImport: () -> Unit,
    onGrokUsage: () -> Unit,
    forgetGrokLink: (() -> Unit)?,
    onSelect: (Int) -> Unit,
    metric: String?,
    onMetric: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val feedback = LocalHapticFeedback.current
    SettingsCard(containerColor = if (provider == null) colors.primaryContainer else colors.surfaceContainerLow) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MdSpacing.xs)) {
            if (provider == null) {
                Text("Overall", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            } else {
                ProviderMark(provider)
                ProviderName(provider, Modifier.weight(1f).semantics { heading() })
            }
            if (demo) StatusTag("Demo", colors.secondaryContainer, colors.onSecondaryContainer)
        }
        if (provider == Provider.GROK) {
            BillingHistory(billingHistory)
            if (!demo) {
                GrokImport(onGrokImport, onGrokUsage)
                if (forgetGrokLink != null) {
                    TextButton(onClick = forgetGrokLink) { Text("Forget CSV account link") }
                }
                val daily = windows.firstOrNull { it.unit == "%" }
                val first = daily?.values?.indexOfFirst { it != null } ?: -1
                if (first >= 0 && windows.none { it.unit == "tokens" }) {
                    val since = start.plusDays(first.toLong()).format(DateTimeFormatter.ofPattern("MMM d"))
                    val label = if (daily!!.values.none { it != null && it > 0 })
                        "No quota increase measured since $since." else "Daily quota changes tracked since $since."
                    Text("$label For earlier daily tokens, import an xAI usage CSV if available.",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (windows.none { window -> window.values.any { it != null } }) {
                    Text("Daily quota tracking starts after two comparable refreshes.",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    return@SettingsCard
                }
            }
            HorizontalDivider()
        }
        if (windows.isEmpty()) {
            Text(when (provider) {
                null -> "No accounts report measurable usage yet."
                Provider.COPILOT -> when {
                    account?.reading?.subscriptionPlan.equals("Free", ignoreCase = true) ->
                        "Copilot Free has no daily billing history. Refresh Copilot to start tracking quota changes on this device."
                    account?.dailyReports.isNullOrEmpty() -> "Checking GitHub for daily usage reports."
                    else -> "GitHub hasn’t reported daily usage for this account."
                }
                else -> "No usage counter available for this account yet."
            })
            return@SettingsCard
        }
        val window = windows.selectedBurnSeries(metric)
        val date = start.plusDays(position.toLong())
        val dailyLabel = if (date == today) "Today" else "Daily"
        if (windows.size == 1) {
            Text(if (window.key == dailyTokensBurnKey) "$dailyLabel · Tokens" else window.label,
                style = MaterialTheme.typography.titleSmall)
        } else {
            val chips = windows.sortedByDescending { it.unit == "providers" }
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
                    val label = if (item.key == dailyTokensBurnKey) dailyLabel else shortMetric(item.label)
                    FilterChip(
                        selected = item.key == window.key,
                        onClick = {
                            onMetric(item.key)
                            if (item.key != window.key) feedback.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        },
                        label = {
                            Text(label, maxLines = 1, modifier = Modifier.clearAndSetSemantics {
                                contentDescription = if (item.key == dailyTokensBurnKey) "$label, daily usage" else item.label
                            })
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.primary,
                            selectedLabelColor = colors.onPrimary,
                        ),
                    )
                }
            }
        }
        val daily = window.key == dailyTokensBurnKey
        val quotaOnly = remember(windows, daily) { if (daily) windows.daysWithQuotaOnly() else emptyMap() }
        val source = when {
            demo || provider == null -> null
            position in quotaOnly -> "Quota change in percentage points"
            provider == Provider.CODEX && window.unit == "tokens" -> if (date in window.reportedDates) "Codex daily report" else null
            provider == Provider.GROK && window.unit == "tokens" -> if (date in window.reportedDates) "xAI usage CSV" else null
            provider == Provider.COPILOT && date in window.reportedDates -> "GitHub daily report · UTC"
            provider == Provider.COPILOT && window.values[position] == null -> null
            else -> "Local tracking"
        }
        BurnChart(provider, window, start, today, position, onSelect, source, quotaOnly)
        Text(when {
            !demo && provider == Provider.CODEX && daily && date == today && window.values[position] == null ->
                codexReportNote(account, today)
            !demo && provider == Provider.CODEX && window.unit == "tokens" && window.values[position] == null ->
                "No Codex token count for this date. The calendar shows reported tokens only."
            !demo && window.unit == "%" && date == today && window.values[position] == null ->
                "No comparable refreshes yet today. A limit reset or a gap between readings can interrupt tracking."
            provider == null && window.unit == "tokens" && window.values[position] == null ->
                "No account has a token count for this date. Activity also includes quota changes."
            provider == null && window.unit == "tokens" -> "Only accounts that report tokens are included."
            provider == null -> "Each account with observed usage counts once per day."
            demo -> "Sample activity. Select a day to compare accounts."
            provider == Provider.COPILOT -> copilotBurnNote(
                account?.reading?.subscriptionPlan, date in window.reportedDates, window.values[position], date == today,
            )
            provider == Provider.GROK && window.unit == "tokens" && window.values[position] == null ->
                "No tokens imported for this date. Import an xAI usage CSV that covers this day."
            provider == Provider.GROK && window.unit == "tokens" ->
                "Grok Build and Cursor tokens, grouped by the device’s time zone at import."
            provider == Provider.GROK ->
                "Daily changes come from quota refreshes. Grok’s billing history can’t fill in missing days."
            provider == Provider.CODEX && window.unit == "tokens" ->
                "Daily totals from Codex use its reporting dates. Recent days may arrive late."
            provider == Provider.CODEX && windows.none { it.unit == "tokens" } ->
                codexReportNote(account, today)
            window.values.all { it == null } -> "History starts after two comparable refreshes. Earlier usage isn’t counted."
            else -> "Changes are counted on the day of refresh. Gaps and resets can hide usage."
        }, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun GrokImportReview(review: GrokImportResult.Review, onDismiss: () -> Unit, onConfirm: (Boolean) -> Unit) {
    var rememberLink by remember(review) { mutableStateOf(false) }
    val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    val range = if (review.first == review.latest) review.first.format(date)
        else "${review.first.format(date)} – ${review.latest.format(date)}"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Confirm Grok export") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(MdSpacing.sm)) {
                Text(when (review.emailCheck) {
                    GrokImportResult.EmailCheck.NO_SINGLE_ADDRESS ->
                        "The CSV doesn’t have one consistent email address to compare with your Grok account."
                    GrokImportResult.EmailCheck.UNVERIFIED ->
                        "Quotaman couldn’t get a verified email from Grok. Check your connection or confirm the export manually."
                    GrokImportResult.EmailCheck.DIFFERENT ->
                        "The email in this CSV differs from the verified email for your Grok account. Check which account you used to export it."
                })
                Text("CSV ID ${review.fileId} · Grok ID ${review.connectedId}", style = MaterialTheme.typography.bodySmall)
                Text(range, style = MaterialTheme.typography.titleSmall)
                Text("Continue only if you exported this file from the connected account. This replaces daily totals for ${review.days} ${if (review.days == 1) "day" else "days"}.")
                Row(
                    Modifier.fillMaxWidth().toggleable(rememberLink, role = Role.Checkbox) { rememberLink = it },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MdSpacing.xs),
                ) {
                    Checkbox(rememberLink, onCheckedChange = null)
                    Text("Remember this CSV ID for this account on this device")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(rememberLink) }) {
                Text(if (rememberLink) "Link and import" else "Import once")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun GrokImport(onImport: () -> Unit, onUsage: () -> Unit) {
    var showHelp by rememberSaveable { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(MdSpacing.xs)) {
        TextButton(onClick = onUsage) { Text("Open Grok usage") }
        OutlinedButton(onClick = { showHelp = true }) { Text("Import CSV") }
    }
    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text("Import Grok Build usage") },
            text = {
                Column {
                    Text("Download a personal usage CSV from the Grok dashboard. Export full days, then return here to choose the file.")
                    TextButton(onClick = onUsage) { Text("Open Grok usage") }
                    Text("Only Grok Build and Cursor tokens from the last 91 days count. Each imported day replaces its saved total. If IDs differ, Quotaman checks your verified Grok email. The comparison stays on this device.")
                }
            },
            confirmButton = {
                TextButton(onClick = { showHelp = false; onImport() }) { Text("Choose CSV") }
            },
            dismissButton = {
                TextButton(onClick = { showHelp = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun BillingHistory(periods: List<BillingPeriodUsage>) {
    val formatter = DateTimeFormatter.ofPattern("MMM d, yyyy")
    val usd = NumberFormat.getCurrencyInstance(Locale.US)
    fun amount(cents: Long) = usd.format(cents.toBigDecimal().movePointLeft(2))
    var expanded by rememberSaveable { mutableStateOf(false) }
    Text("Usage by billing period", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    if (periods.isEmpty()) {
        Text("No billing periods available in the last 91 days. Tap refresh to check Grok again.",
            style = MaterialTheme.typography.bodyMedium)
        return
    }
    for (period in if (expanded) periods else periods.take(3)) {
        Column {
            Text(
                "${period.start.format(formatter)} – ${period.endExclusive.minusDays(1).format(formatter)}",
                style = MaterialTheme.typography.labelLarge,
            )
            period.creditUsagePercent?.let { percent ->
                val asOf = period.observedOn?.let { " as of ${it.format(DateTimeFormatter.ofPattern("MMM d"))}" }.orEmpty()
                Text("${number(percent)}% used$asOf", style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(progress = { (percent / 100).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(vertical = MdSpacing.xs))
            }
            val amounts = if (period.totalCents == 0L && (period.includedCents ?: 0) == 0L &&
                (period.onDemandCents ?: 0) == 0L
            ) listOf("Grok reported $0.00 total") else listOfNotNull(
                period.includedCents?.let { "${amount(it)} included" },
                period.onDemandCents?.let { "${amount(it)} on demand" },
                period.totalCents?.let { "${amount(it)} total" },
            )
            if (amounts.isNotEmpty()) Text(amounts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (periods.size > 3) {
        TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "Show less" else "Show all ${periods.size} periods")
        }
    }
}

internal fun IntSize.burnDayAt(point: Offset, last: Int): Int? {
    if (point.x < 0 || point.x >= width || point.y < 0 || point.y >= height) return null
    val week = (point.x * 13 / width).toInt()
    val weekday = (point.y * 7 / height).toInt()
    return (week * 7 + weekday).takeIf { it <= last }
}

@Composable
private fun ColumnScope.BurnChart(
    provider: Provider?,
    window: BurnSeries,
    start: LocalDate,
    today: LocalDate,
    position: Int,
    onSelect: (Int) -> Unit,
    source: String?,
    quotaOnly: Map<Int, List<Pair<String, Double>>>,
) {
    val colors = MaterialTheme.colorScheme
    val feedback = LocalHapticFeedback.current
    val values = window.values
    val last = values.lastIndex
    val peak = values.filterNotNull().maxOrNull()?.takeIf { it > 0 } ?: 1.0
    val date = start.plusDays(position.toLong()).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    val summary = values[position]?.let { value ->
        val unit = when (window.unit) {
            "providers" -> "active accounts"
            "%" -> "percentage points"
            else -> window.unit
        }
        "${number(value)} ${if (value == 1.0) unit.removeSuffix("s") else unit}"
    } ?: when {
        position in quotaOnly -> quotaOnly.getValue(position).joinToString("  ·  ") { (label, change) ->
            "${shortMetric(label)} ${if (change > 0) "+" else ""}${number(change)}"
        }
        window.unit == "tokens" && provider == Provider.GROK -> "No imported tokens"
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
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton({ select(position - 1) }, enabled = position > 0, modifier = Modifier.semantics { contentDescription = "Previous day" }) {
            QuotaIcon("Back")
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(date, style = MaterialTheme.typography.labelLarge)
            AnimatedContent(summary, label = "Daily usage") {
                Text(it, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            }
        }
        IconButton({ select(position + 1) }, enabled = position < last, modifier = Modifier.semantics { contentDescription = "Next day" }) {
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
            contentDescription = "Daily burn, ${provider?.label ?: "All accounts"}, ${window.label}"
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
            if (index in quotaOnly) drawCircle(colors.primary, step * .14f, origin + Offset(box.width / 2, box.height / 2))
        }
        drawRoundRect(colors.onSurface, Offset((x + .05f) * step, (y + .05f) * step),
            Size(step * .9f, step * .9f), corner, Stroke(2.dp.toPx()))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Zero", style = MaterialTheme.typography.labelSmall)
        palette.forEach { Box(Modifier.size(14.dp).background(it, MaterialTheme.shapes.extraSmall)) }
        Text("Peak", style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.weight(1f))
        Text(if (quotaOnly.isEmpty()) "Outline = no data" else "• Quota only", style = MaterialTheme.typography.labelSmall)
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
            TextButton(onClick = { select(latest) }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Latest tokens · ${start.plusDays(latest.toLong()).format(formatter)}")
            }
        }
    }
    if (provider == null) {
        var expanded by rememberSaveable { mutableStateOf(false) }
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text(if (expanded) "Hide breakdown" else "Show breakdown")
        }
        if (expanded) window.sources.forEach { (source, days) ->
            val value = days[position]
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ProviderName(source, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(when {
                    value == null -> "No reading"
                    window.unit == "tokens" -> number(value)
                    value > 0 -> "Active"
                    else -> "No change"
                }, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
