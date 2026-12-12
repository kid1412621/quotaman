package me.nanova.quotaman.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import java.time.ZoneId
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.AppSettings
import me.nanova.quotaman.domain.MonitorState
import me.nanova.quotaman.domain.ProgressBarStyle
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.QuotaDateFormat
import me.nanova.quotaman.domain.QuotaStatus
import me.nanova.quotaman.domain.Reading
import me.nanova.quotaman.domain.UsageKind
import me.nanova.quotaman.ui.theme.MdSpacing
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

private val NAV_DESTINATIONS = listOf("Quota", "Accounts", "Widget", "Settings")

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MonitorScreen(
    viewModel: MonitorViewModel,
    openProvider: Flow<Provider>,
    requestNotifications: () -> Unit,
    pinWidget: (() -> Unit)?,
    openUrl: (String) -> Unit,
    appVersion: String = "0.1.0",
    openApprovalUrl: (String) -> Unit = openUrl,
    pinBurnWidget: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val connecting by viewModel.connecting.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var tab by rememberSaveable { mutableStateOf("Quota") }
    var detail by rememberSaveable { mutableStateOf<Provider?>(null) }
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(openProvider) { openProvider.collect { detail = it } }
    LaunchedEffect(message) {
        message?.let {
            snackbars.showSnackbar(it)
            viewModel.clearMessage()
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            now = Instant.now()
            delay(15_000)
        }
    }
    DisposableEffect(lifecycle, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                now = Instant.now()
                viewModel.refresh()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    BackHandler(detail != null) { detail = null }
    val haptics = LocalHapticFeedback.current
    fun navigate(destination: String) {
        if (destination != tab) {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            tab = destination
        }
    }
    val selectedProvider = detail
    val scrollBehavior = key(tab, selectedProvider) { TopAppBarDefaults.exitUntilCollapsedScrollBehavior() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        Row(Modifier.fillMaxSize()) {
            if (useRail && selectedProvider == null) {
                WideNavigationRail(
                    colors = WideNavigationRailDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    header = {
                        Surface(
                            modifier = Modifier.padding(top = MdSpacing.xs, bottom = MdSpacing.xs),
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { QuotaSymbol() }
                        }
                    },
                ) {
                    NAV_DESTINATIONS.forEach { destination ->
                        WideNavigationRailItem(
                            selected = destination == tab,
                            railExpanded = false,
                            onClick = { navigate(destination) },
                            icon = {
                                if (destination == "Quota") QuotaSymbol() else QuotaIcon(destination)
                            },
                            label = { Text(destination) },
                        )
                    }
                }
            }
            Scaffold(
                modifier = Modifier.weight(1f).nestedScroll(scrollBehavior.nestedScrollConnection),
                snackbarHost = { SnackbarHost(snackbars) },
                topBar = {
                    MediumFlexibleTopAppBar(
                        scrollBehavior = scrollBehavior,
                        title = {
                            Text(
                                selectedProvider?.label ?: stringResource(R.string.app_name),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        navigationIcon = {
                            if (selectedProvider != null) {
                                IconButton(onClick = { detail = null }, shapes = IconButtonDefaults.shapes()) {
                                    QuotaIcon("Back", describe = true)
                                }
                            } else if (!useRail) {
                                Surface(
                                    modifier = Modifier.padding(start = MdSpacing.sm, end = MdSpacing.xs),
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                ) { Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { QuotaSymbol() } }
                            }
                        },
                        actions = {
                            if (tab == "Quota" || selectedProvider != null) {
                                QuotaRefreshButton(refreshing) { viewModel.refresh(force = true) }
                            }
                        },
                    )
                },
                bottomBar = {
                    if (!useRail && selectedProvider == null) {
                        ShortNavigationBar {
                            NAV_DESTINATIONS.forEach { destination ->
                                ShortNavigationBarItem(
                                    selected = destination == tab,
                                    onClick = { navigate(destination) },
                                    icon = {
                                        if (destination == "Quota") QuotaSymbol() else QuotaIcon(destination)
                                    },
                                    label = { Text(destination) },
                                )
                            }
                        }
                    }
                },
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                    AnimatedContent(
                        targetState = selectedProvider?.name ?: tab,
                        modifier = Modifier.widthIn(max = 976.dp).fillMaxSize(),
                        transitionSpec = {
                            val from = NAV_DESTINATIONS.indexOf(initialState)
                            val to = NAV_DESTINATIONS.indexOf(targetState)
                            val direction = if (to < 0 || (from >= 0 && to > from)) 1 else -1
                            (fadeIn() + slideInHorizontally { direction * it / 8 }) togetherWith
                                (fadeOut() + slideOutHorizontally { -direction * it / 8 })
                        },
                        label = "Monitor navigation",
                    ) { route ->
                        val provider = Provider.entries.firstOrNull { it.name == route }
                        when {
                            provider != null -> ProviderDetail(
                                provider,
                                state,
                                now,
                                viewModel.access.getValue(provider),
                            ) { openUrl(viewModel.access.getValue(provider).url) }
                            route == "Accounts" -> AccountsScreen(
                                state, viewModel.access, now, connecting, viewModel,
                                openUrl, openApprovalUrl, requestNotifications,
                            )
                            route == "Widget" -> WidgetSettings(state, now, refreshing, viewModel, pinWidget, pinBurnWidget)
                            route == "Settings" -> PreferencesScreen(state, viewModel, appVersion)
                            else -> {
                                val pullState = rememberPullToRefreshState()
                                PullToRefreshBox(
                                    isRefreshing = refreshing,
                                    onRefresh = {
                                        haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                        viewModel.refresh(force = true)
                                    },
                                    state = pullState,
                                    indicator = {
                                        PullToRefreshDefaults.LoadingIndicator(
                                            state = pullState,
                                            isRefreshing = refreshing,
                                            modifier = Modifier.align(Alignment.TopCenter),
                                        )
                                    },
                                ) {
                                    Dashboard(state, now, onDetail = { detail = it }, onAccounts = { navigate("Accounts") })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Dashboard(
    state: MonitorState,
    now: Instant,
    onDetail: (Provider) -> Unit,
    onAccounts: () -> Unit,
) {
    val threshold = state.settings.lowQuotaThresholdPercent
    val interval = state.settings.refreshIntervalMinutes
    val providers = state.appOrder.filter { state.demo || state.accounts.containsKey(it) }
    var ready = 0
    var low = 0
    var exhausted = 0
    providers.forEach { provider ->
        val reading = state.reading(provider)
        val accountHealthy = state.demo || state.accounts[provider]?.status == AccountStatus.CONNECTED
        val status = state.previews(provider).minByOrNull { it.fractionLeft ?: Double.POSITIVE_INFINITY }?.quotaStatus(threshold)
        if (accountHealthy && reading?.isStale(now, interval) == false) {
            when (status) {
                QuotaStatus.AVAILABLE -> ready++
                QuotaStatus.LOW -> low++
                QuotaStatus.EXHAUSTED -> exhausted++
                else -> Unit
            }
        }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(324.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = MdSpacing.sm, end = MdSpacing.sm, top = MdSpacing.xs, bottom = MdSpacing.md),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Overview(ready, low, exhausted, providers.size, state.demo)
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(top = 12.dp, bottom = 2.dp, start = MdSpacing.xxs)) {
                SectionTitle("Provider limits")
                Text(
                    "Tap a provider for daily burn and reset times",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (providers.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Card(shape = MaterialTheme.shapes.extraLarge) {
                    Column(Modifier.padding(MdSpacing.md), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Add a provider", style = MaterialTheme.typography.titleLarge)
                        Text("Connect an account to see usage here, or switch on demo mode to explore sample quotas.")
                        Button(onClick = onAccounts, shapes = ButtonDefaults.shapes()) { Text("Manage accounts") }
                    }
                }
            }
        }
        items(providers, key = { it.name }) { provider ->
            ProviderCard(
                provider = provider,
                reading = state.reading(provider),
                previews = state.previews(provider),
                now = now,
                accountStatus = state.accounts[provider]?.status.takeUnless { state.demo },
                settings = state.settings,
                onClick = { onDetail(provider) },
            )
        }
    }
}

@Composable
private fun Overview(ready: Int, low: Int, exhausted: Int, total: Int, demo: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MdSpacing.sm),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MdSpacing.xs)) {
                StatusTag(
                    label = if (demo) "Demo data" else "Live accounts",
                    background = colors.surface.copy(alpha = 0.9f),
                    foreground = colors.onSurface,
                )
                Text(
                    if (total == 0) "Start tracking" else "$ready ready to use",
                    style = MaterialTheme.typography.headlineLarge,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    if (total > 0) if (ready + low + exhausted == total) "Based on your selected limits" else "${total - ready - low - exhausted} with stale or unknown limits" else "Connect a provider to get started",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (total > 0 && (low > 0 || exhausted > 0)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(MdSpacing.xs)) {
                        if (low > 0) {
                            StatusTag("$low low", colors.tertiaryContainer, colors.onTertiaryContainer)
                        }
                        if (exhausted > 0) {
                            StatusTag("$exhausted exhausted", colors.errorContainer, colors.onErrorContainer)
                        }
                    }
                }
            }
            if (total > 0 && LocalDensity.current.fontScale <= 1.3f) {
                val progress by animateFloatAsState(
                    targetValue = ready.toFloat() / total,
                    animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                    label = "Healthy quota",
                )
                Box(Modifier.size(76.dp), contentAlignment = Alignment.Center) {
                    CircularWavyProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxSize().clearAndSetSemantics {},
                        color = colors.onPrimaryContainer,
                        trackColor = colors.onPrimaryContainer.copy(alpha = .18f),
                        waveSpeed = 0.dp,
                    )
                    Text(
                        "$ready/$total",
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
        }
    }
}

@Composable
private fun ProviderCard(
    provider: Provider,
    reading: Reading?,
    previews: List<Allowance>,
    now: Instant,
    accountStatus: AccountStatus?,
    settings: AppSettings,
    onClick: () -> Unit,
) {
    val status = previews.minByOrNull { it.fractionLeft ?: Double.POSITIVE_INFINITY }
        ?.quotaStatus(settings.lowQuotaThresholdPercent)
    val colors = MaterialTheme.colorScheme
    val isWarning = status == QuotaStatus.LOW || status == QuotaStatus.EXHAUSTED
    Card(
        onClick = onClick,
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = if (status == QuotaStatus.EXHAUSTED) {
                colors.errorContainer.copy(alpha = 0.22f)
            } else {
                colors.surfaceContainerLow
            },
        ),
        border = if (isWarning) BorderStroke(1.dp, colors.error.copy(alpha = 0.35f)) else null,
    ) {
        Column(
            Modifier.fillMaxWidth()
                .padding(MdSpacing.sm)
                .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ProviderMark(provider)
                ProviderName(provider, Modifier.weight(1f))
                reading?.subscriptionPlan?.let { SubscriptionPlanBadge(it) }
                QuotaIcon("Next")
            }
            if (previews.isNotEmpty()) {
                previews.forEach { AllowanceSummary(it, now, settings) }
            } else {
                Text("Usage unavailable", style = MaterialTheme.typography.titleLarge)
            }
            Text(
                listOfNotNull(
                    reading?.updatedText(now, settings.refreshIntervalMinutes),
                    accountStatus?.takeUnless { it == AccountStatus.CONNECTED }?.statusText(),
                ).joinToString(" · ").ifEmpty { "No successful refresh" },
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AllowanceSummary(
    allowance: Allowance,
    now: Instant,
    settings: AppSettings,
    highlight: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val mode = settings.quotaValueMode
    val valueLabel = allowance.valueLabel(mode)
    val status = allowance.quotaStatus(settings.lowQuotaThresholdPercent)
    val isCritical = status in setOf(QuotaStatus.LOW, QuotaStatus.EXHAUSTED)
    val progressColor = if (isCritical) colors.error else colors.primary
    val trackColor = colors.surfaceContainerHighest
    val animatedFraction = allowance.displayedFraction(mode)?.let { fraction ->
        animateFloatAsState(
            targetValue = fraction.toFloat(),
            animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
            label = "Quota progress",
        ).value
    }
    Column(verticalArrangement = Arrangement.spacedBy(MdSpacing.xs)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MdSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (settings.appProgressStyle == ProgressBarStyle.CIRCLE && animatedFraction != null) {
                QuotaCircularProgress(
                    progress = animatedFraction,
                    color = progressColor,
                    trackColor = trackColor,
                    size = (if (highlight) 68.dp else 54.dp) * settings.quotaTextSize.scale.coerceAtMost(1.25f),
                    strokeWidth = if (highlight) 6.dp else 5.dp,
                    labelStyle = (if (highlight) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelMedium).scaleQuotaText(settings),
                )
            }
            Column(Modifier.weight(1f)) {
                Text(allowance.displayLabel(), style = MaterialTheme.typography.bodyMedium.scaleQuotaText(settings))
                val baseNumberStyle = if (highlight) MaterialTheme.typography.displayMedium else MaterialTheme.typography.headlineMedium
                Text(
                    allowance.valueText(mode),
                    style = baseNumberStyle.scaleQuotaText(settings).copy(fontFeatureSettings = "tnum"),
                )
                if (valueLabel.isNotEmpty()) {
                    Text(valueLabel, style = MaterialTheme.typography.bodySmall.scaleQuotaText(settings))
                }
            }
            when (status) {
                QuotaStatus.LOW, QuotaStatus.EXHAUSTED ->
                    StatusTag(status.label, colors.errorContainer, colors.onErrorContainer, dotColor = colors.error)
                QuotaStatus.AVAILABLE ->
                    StatusTag(status.label, colors.tertiaryContainer, colors.onTertiaryContainer, dotColor = colors.tertiary)
                QuotaStatus.UNKNOWN -> Unit
            }
        }
        if (settings.appProgressStyle != ProgressBarStyle.CIRCLE && animatedFraction != null) {
            QuotaLinearProgress(
                progress = animatedFraction,
                style = settings.appProgressStyle,
                color = progressColor,
                trackColor = trackColor,
                height = (if (highlight) 16.dp else 12.dp) * settings.quotaTextSize.scale,
            )
        }
        if (allowance.kind == UsageKind.INCLUDED && valueLabel == "used" && allowance.left == null && allowance.fractionLeft == null) {
            Text("Remaining unavailable", style = MaterialTheme.typography.bodySmall.scaleQuotaText(settings), color = colors.onSurfaceVariant)
        }
        if (allowance.kind in setOf(UsageKind.INCLUDED, UsageKind.TOTAL) || allowance.resetsAt != null) {
            Text(allowance.resetText(now, settings.quotaDateFormat), style = MaterialTheme.typography.bodyMedium.scaleQuotaText(settings))
        }
    }
}

@Composable
private fun ProviderDetail(
    provider: Provider,
    state: MonitorState,
    now: Instant,
    access: me.nanova.quotaman.domain.ProviderAccess,
    openProvider: () -> Unit,
) {
    val reading = state.reading(provider)
    val account = state.accounts[provider]
    val colors = MaterialTheme.colorScheme
    val dateFormat = state.settings.quotaDateFormat
    val interval = state.settings.refreshIntervalMinutes
    SettingsList {
        item {
            Surface(
                color = colors.primaryContainer,
                contentColor = colors.onPrimaryContainer,
                shape = MaterialTheme.shapes.extraLarge,
            ) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MdSpacing.xs),
                    ) {
                        ProviderMark(provider)
                        ProviderName(provider, Modifier.weight(1f))
                        reading?.subscriptionPlan?.let { SubscriptionPlanBadge(it) }
                    }
                    StatusTag(
                        if (state.demo) "Demo data" else account?.status?.statusText() ?: "Disconnected",
                        colors.surface, colors.onSurface,
                    )
                    when {
                        reading?.primary == null -> Text("Usage unavailable", style = MaterialTheme.typography.headlineMedium)
                        reading.primary?.kind == UsageKind.INCLUDED ->
                            Text("Most constrained", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                        else -> Text("Reported usage", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                    }
                    reading?.primary?.let { AllowanceSummary(it, now, state.settings, highlight = true) }
                    reading?.let {
                        Text(it.updatedText(now, interval), style = MaterialTheme.typography.bodyMedium)
                        if (dateFormat != QuotaDateFormat.RELATIVE) {
                            Text("Last successful refresh · ${localTime(it.fetchedAt, dateFormat)}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        if (reading != null) {
            item { BurnCalendar(provider, state, reading, now.atZone(ZoneId.systemDefault()).toLocalDate()) }
            val others = reading.allowances - listOfNotNull(reading.primary)
            if (others.isNotEmpty()) item { SectionTitle("Other windows and usage") }
            items(others.size) { index ->
                val allowance = others[index]
                ListItem(colors = ListItemDefaults.colors(containerColor = colors.surfaceContainerLow)) {
                    AllowanceSummary(allowance, now, state.settings)
                }
            }
        }
        if (!state.demo) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(MdSpacing.xs)) {
                    Text(access.note, color = colors.onSurfaceVariant)
                    OutlinedButton(onClick = openProvider, shapes = ButtonDefaults.shapes()) { Text(access.linkLabel) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun QuotaRefreshButton(refreshing: Boolean, onRefresh: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    FilledTonalIconButton(
        onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
            onRefresh()
        },
        shapes = IconButtonDefaults.shapes(),
        enabled = !refreshing,
        modifier = Modifier.semantics {
            contentDescription = if (refreshing) "Refreshing quotas" else "Refresh quotas"
        },
    ) {
        if (refreshing) {
            LoadingIndicator(modifier = Modifier.size(24.dp).clearAndSetSemantics {}, color = LocalContentColor.current)
        } else {
            QuotaIcon("Refresh")
        }
    }
}

@Composable
internal fun SectionTitle(title: String) {
    Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
}

@Composable
internal fun StatusTag(
    label: String,
    background: Color,
    foreground: Color,
    dotColor: Color? = null,
) {
    Surface(shape = RoundedCornerShape(50), color = background, contentColor = foreground) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (dotColor != null) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
            }
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun QuotaSymbol() {
    Icon(painterResource(R.drawable.ic_quota_symbol), contentDescription = null)
}


@Composable
internal fun QuotaIcon(icon: String, describe: Boolean = false) {
    val color = LocalContentColor.current
    val accessibility = if (describe) Modifier.semantics { contentDescription = icon } else Modifier
    Canvas(Modifier.size(24.dp).then(accessibility)) {
        val s = size.width / 24f
        val stroke = 1.9f * s
        fun line(vararg points: Pair<Int, Int>) {
            val path = Path().apply {
                moveTo(points.first().first * s, points.first().second * s)
                points.drop(1).forEach { (x, y) -> lineTo(x * s, y * s) }
            }
            drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        when (icon) {
            "Back" -> { line(12 to 5, 5 to 12, 12 to 19); line(5 to 12, 20 to 12) }
            "Next" -> line(9 to 6, 15 to 12, 9 to 18)
            "Refresh" -> {
                drawArc(color, 5f, 312f, false, Offset(5 * s, 5 * s), Size(14 * s, 14 * s), style = Stroke(stroke, cap = StrokeCap.Round))
                line(19 to 5, 19 to 10, 14 to 10)
            }
            "Accounts" -> {
                drawCircle(color, 3.2f * s, Offset(12 * s, 8 * s), style = Stroke(stroke))
                drawArc(color, 180f, 180f, false, Offset(5 * s, 13 * s), Size(14 * s, 10 * s), style = Stroke(stroke))
            }
            "Widget" -> {
                line(4 to 4, 20 to 4, 20 to 20, 4 to 20, 4 to 4)
                line(4 to 10, 20 to 10)
                line(11 to 10, 11 to 20)
            }
            "Settings" -> {
                drawCircle(color, 3.1f * s, Offset(12 * s, 12 * s), style = Stroke(stroke))
                drawCircle(color, 7.2f * s, Offset(12 * s, 12 * s), style = Stroke(stroke))
                for (angle in 0 until 360 step 45) {
                    val rad = Math.toRadians(angle.toDouble())
                    val x1 = (12 + 7.2 * kotlin.math.cos(rad)).toFloat() * s
                    val y1 = (12 + 7.2 * kotlin.math.sin(rad)).toFloat() * s
                    val x2 = (12 + 9.4 * kotlin.math.cos(rad)).toFloat() * s
                    val y2 = (12 + 9.4 * kotlin.math.sin(rad)).toFloat() * s
                    drawLine(color, Offset(x1, y1), Offset(x2, y2), strokeWidth = stroke, cap = StrokeCap.Round)
                }
            }
        }
    }
}
