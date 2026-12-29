package me.nanova.quotaman.ui

import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import java.time.ZoneId
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.colorResource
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
import me.nanova.quotaman.domain.Account
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.AppSettings
import me.nanova.quotaman.domain.MonitorState
import me.nanova.quotaman.domain.ProgressBarStyle
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.ProviderOrderTarget
import me.nanova.quotaman.domain.QuotaDateFormat
import me.nanova.quotaman.domain.QuotaStatus
import me.nanova.quotaman.domain.Reading
import me.nanova.quotaman.domain.UsageKind
import me.nanova.quotaman.ui.theme.MdSpacing
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private val NAV_DESTINATIONS = listOf("Quota", "Burn", "Providers", "Widget", "Settings")

sealed interface MonitorLink {
    data class Quota(val provider: Provider) : MonitorLink
    data class Burn(val provider: Provider?, val metric: String? = null) : MonitorLink {
        val models get() = metric == "models"
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MonitorScreen(
    viewModel: MonitorViewModel,
    links: Flow<MonitorLink>,
    requestNotifications: (AlertChannel) -> Unit,
    pinWidget: (() -> Unit)?,
    openUrl: (String) -> Unit,
    appVersion: String = "0.1.0",
    openApprovalUrl: (String) -> Unit = openUrl,
    pinBurnWidget: (() -> Unit)? = null,
    pinBatteryWidget: (() -> Unit)? = null,
    pinModelBurnWidget: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val connecting by viewModel.connecting.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var tab by rememberSaveable { mutableStateOf("Quota") }
    LaunchedEffect(tab) {
        if (tab == "Accounts") tab = "Providers"
    }
    var billingDialog by rememberSaveable { mutableStateOf(false) }
    if (billingDialog) {
        val grok = state.accounts[Provider.GROK]
        GrokBillingDialog(
            viewModel,
            openApprovalUrl,
            linked = grok?.grokBillingLinked == true,
            canLink = grok?.let(::canLinkGrokBilling) == true,
        ) {
            billingDialog = false
        }
    }
    var detail by rememberSaveable { mutableStateOf<Provider?>(null) }
    val quotaGrid = rememberLazyGridState()
    val burnState = rememberSaveableStateHolder()
    var burnRequest by remember { mutableStateOf<MonitorLink.Burn?>(null) }
    var returnToQuota by rememberSaveable { mutableStateOf<Provider?>(null) }
    var now by remember { mutableStateOf(Instant.now()) }
    fun openBurn(request: MonitorLink.Burn) {
        burnRequest = request
        detail = null
        tab = "Burn"
    }
    LaunchedEffect(links) {
        links.collect { link ->
            returnToQuota = null
            when (link) {
                is MonitorLink.Burn -> openBurn(link)
                is MonitorLink.Quota -> {
                    tab = "Quota"
                    detail = link.provider
                }
            }
        }
    }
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
    val selectedProvider = detail
    val currentRoute = selectedProvider?.name ?: tab
    val backTargetRoute = when {
        detail != null -> "Quota"
        tab == "Burn" && returnToQuota != null -> returnToQuota?.name
        else -> null
    }
    val backEventState = rememberNavigationEventState(NavigationEventInfo.None)
    val transitionState = remember { SeekableTransitionState(currentRoute) }
    var backSwipeEdge by remember { mutableIntStateOf(NavigationEvent.EDGE_LEFT) }
    val backTargetState = rememberUpdatedState(backTargetRoute)
    val spatialSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val effectsSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val intSpatialSpec = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val gestureInProgress = backEventState.transitionState is NavigationEventTransitionState.InProgress
    val chromeRoute = if (gestureInProgress) currentRoute else transitionState.targetState
    val chromeProvider = Provider.entries.firstOrNull { it.name == chromeRoute }
    val chromeTab = if (chromeProvider != null) tab else chromeRoute
    LaunchedEffect(transitionState) {
        snapshotFlow { backEventState.transitionState }.collectLatest { gesture ->
            val backTarget = backTargetState.value
            if (gesture is NavigationEventTransitionState.InProgress && backTarget != null) {
                backSwipeEdge = gesture.latestEvent.swipeEdge
                transitionState.seekTo(
                    fraction = gesture.latestEvent.progress.coerceIn(0f, 1f),
                    targetState = backTarget,
                )
            }
        }
    }
    LaunchedEffect(currentRoute, gestureInProgress) {
        if (!gestureInProgress &&
            (transitionState.targetState != currentRoute || transitionState.currentState != currentRoute)
        ) {
            transitionState.animateTo(currentRoute, animationSpec = spatialSpec)
        }
    }
    NavigationBackHandler(
        state = backEventState,
        isBackEnabled = backTargetRoute != null,
        onBackCompleted = {
            when {
                detail != null -> detail = null
                tab == "Burn" && returnToQuota != null -> {
                    tab = "Quota"
                    detail = returnToQuota
                    returnToQuota = null
                }
            }
        },
    )
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val railState = rememberWideNavigationRailState()
    fun navigate(destination: String) {
        if (destination == "Burn") burnRequest = MonitorLink.Burn(null)
        if (destination != tab) {
            returnToQuota = null
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            tab = destination
        }
    }
    val scrollBehavior = key(chromeTab, chromeProvider) { TopAppBarDefaults.exitUntilCollapsedScrollBehavior() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        Row(Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = useRail && chromeProvider == null,
                enter = fadeIn(effectsSpec) + slideInHorizontally(intSpatialSpec) { -it / 4 },
                exit = fadeOut(effectsSpec) + slideOutHorizontally(intSpatialSpec) { -it / 4 },
            ) {
                val railExpanded = railState.targetValue == WideNavigationRailValue.Expanded
                WideNavigationRail(
                    state = railState,
                    colors = WideNavigationRailDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    header = {
                        Column(
                            horizontalAlignment = if (railExpanded) Alignment.Start else Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(MdSpacing.xs),
                            modifier = Modifier.padding(horizontal = MdSpacing.xs, vertical = MdSpacing.xs),
                        ) {
                            IconButton(
                                onClick = { scope.launch { railState.toggle() } },
                                shapes = IconButtonDefaults.shapes(),
                                modifier = Modifier.semantics {
                                    contentDescription = if (railExpanded) "Collapse navigation" else "Expand navigation"
                                },
                            ) {
                                QuotaIcon(if (railExpanded) "Back" else "Menu")
                            }
                            QuotamanLogo(Modifier.size(44.dp))
                        }
                    },
                ) {
                    NAV_DESTINATIONS.forEach { destination ->
                        val selected = destination == tab
                        WideNavigationRailItem(
                            selected = selected,
                            railExpanded = railExpanded,
                            onClick = { navigate(destination) },
                            icon = {
                                if (destination == "Quota") QuotaSymbol() else QuotaIcon(destination, filled = selected)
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
                            val title = chromeProvider?.label ?: when (chromeTab) {
                                "Burn" -> "Burn history"
                                "Providers" -> "Providers"
                                "Widget" -> "Widget"
                                "Settings" -> "Settings"
                                else -> stringResource(R.string.app_name)
                            }
                            Text(
                                title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        navigationIcon = {
                            if (chromeProvider != null) {
                                IconButton(onClick = { detail = null }, shapes = IconButtonDefaults.shapes()) {
                                    QuotaIcon("Back", describe = true)
                                }
                            } else if (!useRail) {
                                QuotamanLogo(Modifier.padding(start = MdSpacing.sm, end = MdSpacing.xs).size(40.dp))
                            }
                        },
                        actions = {
                            if (chromeTab == "Quota" || chromeTab == "Burn" || chromeProvider != null) {
                                QuotaRefreshButton(refreshing) { viewModel.refresh(force = true) }
                            }
                        },
                    )
                },
                bottomBar = {
                    AnimatedVisibility(
                        visible = !useRail && chromeProvider == null,
                        enter = fadeIn(effectsSpec) + slideInVertically(intSpatialSpec) { it },
                        exit = fadeOut(effectsSpec) + slideOutVertically(intSpatialSpec) { it },
                    ) {
                        ShortNavigationBar {
                            NAV_DESTINATIONS.forEach { destination ->
                                val selected = destination == tab
                                ShortNavigationBarItem(
                                    selected = selected,
                                    onClick = { navigate(destination) },
                                    icon = {
                                        if (destination == "Quota") QuotaSymbol() else QuotaIcon(destination, filled = selected)
                                    },
                                    label = { Text(destination) },
                                )
                            }
                        }
                    }
                },
            ) { padding ->
                val navTransition = rememberTransition(transitionState, label = "Monitor navigation")
                val backGesture = backEventState.transitionState
                val activeBackProgress = if (
                    backTargetRoute != null && backGesture is NavigationEventTransitionState.InProgress
                ) {
                    backGesture.latestEvent.progress.coerceIn(0f, 1f)
                } else 0f
                val surfaceColor = MaterialTheme.colorScheme.background
                val cornerShape = MaterialTheme.shapes.extraLarge
                val isSlidingBack = transitionState.targetState != transitionState.currentState && (
                    (transitionState.currentState == "Burn" && NAV_DESTINATIONS.indexOf(transitionState.targetState) < 0) ||
                        (NAV_DESTINATIONS.indexOf(transitionState.currentState) < 0 && transitionState.targetState == "Quota")
                    )
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                    navTransition.AnimatedContent(
                        modifier = Modifier.widthIn(max = 976.dp).fillMaxSize(),
                        transitionSpec = {
                            val from = NAV_DESTINATIONS.indexOf(initialState)
                            val to = NAV_DESTINATIONS.indexOf(targetState)
                            val isBack = (initialState == "Burn" && to < 0) || (from < 0 && targetState == "Quota")
                            if (isBack) {
                                val edgeDirection = if (backSwipeEdge == NavigationEvent.EDGE_RIGHT) -1 else 1
                                ((fadeIn(effectsSpec) + scaleIn(spatialSpec, initialScale = 0.94f) +
                                    slideInHorizontally(intSpatialSpec) { -edgeDirection * it / 12 }) togetherWith
                                    (fadeOut(effectsSpec) + scaleOut(spatialSpec, targetScale = 0.90f) +
                                        slideOutHorizontally(intSpatialSpec) { edgeDirection * it / 3 }))
                                    .apply { targetContentZIndex = -1f }
                            } else if (from >= 0 && to < 0) {
                                ((fadeIn(effectsSpec) + slideInHorizontally(intSpatialSpec) { it / 3 }) togetherWith
                                    (fadeOut(effectsSpec) + slideOutHorizontally(intSpatialSpec) { -it / 6 }))
                                    .apply { targetContentZIndex = 1f }
                            } else {
                                val direction = if (to < 0 || (from >= 0 && to > from)) 1 else -1
                                ((fadeIn(effectsSpec) + slideInHorizontally(intSpatialSpec) { direction * it / 8 }) togetherWith
                                    (fadeOut(effectsSpec) + slideOutHorizontally(intSpatialSpec) { -direction * it / 8 }))
                                    .apply { targetContentZIndex = 1f }
                            }
                        },
                    ) { route ->
                        val provider = Provider.entries.firstOrNull { it.name == route }
                        val peeling = activeBackProgress > 0f && isSlidingBack && route == currentRoute
                        val routeModifier = if (peeling) {
                            Modifier.fillMaxSize()
                                .shadow(elevation = (activeBackProgress * 12f).dp, shape = cornerShape)
                                .background(surfaceColor, cornerShape)
                                .clip(cornerShape)
                        } else {
                            Modifier.fillMaxSize()
                        }
                        Box(routeModifier) {
                        when {
                            route == "Providers" -> AccountsScreen(
                                state, viewModel.access, connecting, viewModel,
                                openUrl, openApprovalUrl, requestNotifications,
                            )
                            route == "Widget" -> WidgetSettings(state, now, refreshing, viewModel, pinWidget, pinBatteryWidget, pinBurnWidget, pinModelBurnWidget)
                            route == "Settings" -> PreferencesScreen(state, viewModel, appVersion)
                            else -> {
                                val pullState = rememberPullToRefreshState()
                                PullToRefreshBox(
                                    modifier = Modifier.fillMaxSize(),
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
                                    when {
                                        provider != null -> ProviderDetail(provider, state, now, viewModel, openUrl) {
                                            returnToQuota = provider
                                            openBurn(MonitorLink.Burn(provider))
                                        }
                                        route == "Burn" -> burnState.SaveableStateProvider("Burn") {
                                            BurnScreen(
                                                state, now.atZone(ZoneId.systemDefault()).toLocalDate(),
                                                request = burnRequest, onHandled = { burnRequest = null },
                                                onAccounts = { navigate("Providers") },
                                                onGrokBilling = {
                                                    viewModel.clearConnectionFeedback()
                                                    billingDialog = true
                                                },
                                                onGrokUsage = { openUrl(viewModel.access.getValue(Provider.GROK).url) },
                                            )
                                        }
                                        else -> Dashboard(state, now, quotaGrid, viewModel, onDetail = { detail = it }, onAccounts = { navigate("Providers") })
                                    }
                                }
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
    grid: LazyGridState,
    model: MonitorViewModel,
    onDetail: (Provider) -> Unit,
    onAccounts: () -> Unit,
) {
    val providers = state.monitoredProviders
    if (providers.isEmpty()) {
        EmptyAccounts(onAccounts)
        return
    }
    val statuses = providers.associateWith { state.quotaStatus(it, now) }
    var reorder by rememberSaveable { mutableStateOf(false) }
    if (reorder) {
        ProviderOrderDialog("Quota and Burn order", providers, { reorder = false }) { order ->
            val reordered = order.iterator()
            val appOrder = state.appOrder.map { if (it in providers) reordered.next() else it }
            model.setProviderOrder(ProviderOrderTarget.APP, appOrder)
        }
    }
    LazyVerticalGrid(
        state = grid,
        columns = GridCells.Adaptive(324.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = MdSpacing.sm, end = MdSpacing.sm, top = MdSpacing.xs, bottom = MdSpacing.md),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Overview(statuses.values, state.demo)
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SectionTitle("Provider limits")
                if (providers.size > 1) {
                    TextButton(shapes = ButtonDefaults.shapes(), onClick = { reorder = true }) { Text("Reorder") }
                }
            }
        }
        items(providers, key = { it.name }) { provider ->
            ProviderCard(
                provider = provider,
                reading = state.reading(provider),
                previews = state.previews(provider),
                status = statuses.getValue(provider),
                now = now,
                account = state.accounts[provider].takeUnless { state.demo },
                settings = state.settings,
                onClick = { onDetail(provider) },
            )
        }
    }
}

@Composable
internal fun EmptyAccounts(onAccounts: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(MdSpacing.md),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle("Start tracking")
        Text("Connect a provider to see its limits and daily burn, or turn on demo mode in Settings.")
        Button(onClick = onAccounts, shapes = ButtonDefaults.shapes()) { Text("Manage providers") }
    }
}

@Composable
private fun Overview(statuses: Collection<QuotaStatus>, demo: Boolean) {
    val total = statuses.size
    val ready = statuses.count { it == QuotaStatus.AVAILABLE }
    val low = statuses.count { it == QuotaStatus.LOW }
    val exhausted = statuses.count { it == QuotaStatus.EXHAUSTED }
    val unknown = total - ready - low - exhausted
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
                    label = if (demo) "Demo data" else "Live providers",
                    background = colors.surface,
                    foreground = colors.onSurface,
                )
                Text(
                    "$ready ready to use",
                    style = MaterialTheme.typography.headlineLargeEmphasized,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    if (unknown == 0) "Based on each provider’s tightest limit" else "$unknown with stale or unknown limits",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (low > 0 || exhausted > 0) {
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
            if (LocalDensity.current.fontScale <= 1.3f) {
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
    status: QuotaStatus,
    now: Instant,
    account: Account?,
    settings: AppSettings,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isWarning = status == QuotaStatus.LOW || status == QuotaStatus.EXHAUSTED
    Card(
        onClick = onClick,
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
        border = if (isWarning) {
            val outline = if (status == QuotaStatus.LOW) colors.tertiary else colors.error
            BorderStroke(1.dp, outline)
        } else null,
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
                val limiting = reading?.primary
                if (isWarning && limiting != null && limiting !in previews) {
                    Text("${limiting.displayLabel()} · ${status.label}", style = MaterialTheme.typography.titleSmall)
                }
                val closed = account != null &&
                    account.status != AccountStatus.CONNECTED && !account.showingCache
                val stale = closed || reading?.isStale(now, settings.refreshIntervalMinutes) == true
                previews.forEach { AllowanceSummary(it, now, settings, stale = stale) }
            } else if (provider == Provider.COPILOT && reading != null) {
                Text("No usage reported this month", style = MaterialTheme.typography.titleLarge)
            } else {
                Text("Usage unavailable", style = MaterialTheme.typography.titleLarge)
            }
            Text(
                account?.refreshSummary(now, settings.refreshIntervalMinutes)
                    ?: reading?.updatedText(now, settings.refreshIntervalMinutes) ?: "No successful refresh",
                style = MaterialTheme.typography.bodySmall,
                color = if (account?.updatesDelayed == true) colors.tertiary else colors.onSurfaceVariant,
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
    showBreakdown: Boolean = false,
    stale: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val mode = settings.quotaValueMode
    val valueLabel = allowance.valueLabel(mode)
    val status = allowance.quotaStatus(settings.lowQuotaThresholdPercent)
    val progressColor = when {
        stale -> colors.onSurfaceVariant
        status == QuotaStatus.LOW -> colors.tertiary
        status == QuotaStatus.EXHAUSTED -> colors.error
        else -> colors.primary
    }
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
                val baseNumberStyle = if (highlight) MaterialTheme.typography.displayMediumEmphasized else MaterialTheme.typography.headlineMediumEmphasized
                Text(
                    allowance.valueText(mode),
                    style = baseNumberStyle.scaleQuotaText(settings).copy(fontFeatureSettings = "tnum"),
                )
                if (valueLabel.isNotEmpty()) {
                    Text(valueLabel, style = MaterialTheme.typography.bodySmall.scaleQuotaText(settings))
                }
            }
            when (val tag = allowanceStatusTag(status, stale)) {
                null -> Unit
                "Stale" -> StatusTag(tag, colors.surfaceContainerHighest, colors.onSurfaceVariant, dotColor = colors.outline)
                else -> when (status) {
                    QuotaStatus.EXHAUSTED ->
                        StatusTag(tag, colors.errorContainer, colors.onErrorContainer, dotColor = colors.error)
                    QuotaStatus.LOW ->
                        StatusTag(tag, colors.tertiaryContainer, colors.onTertiaryContainer, dotColor = colors.tertiary)
                    else ->
                        StatusTag(tag, colors.secondaryContainer, colors.onSecondaryContainer, dotColor = colors.primary)
                }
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
        if (showBreakdown) {
            allowance.quotaBreakdown()?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium.scaleQuotaText(settings))
            }
        }
        if (allowance.kind == UsageKind.INCLUDED && valueLabel == "used" && allowance.left == null && allowance.fractionLeft == null) {
            Text("Remaining unavailable", style = MaterialTheme.typography.bodySmall.scaleQuotaText(settings), color = colors.onSurfaceVariant)
        }
        if (allowance.kind in setOf(UsageKind.INCLUDED, UsageKind.TOTAL) || allowance.resetsAt != null) {
            Text(allowance.resetText(now, settings.quotaDateFormat), style = MaterialTheme.typography.bodyMedium.scaleQuotaText(settings))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ProviderDetail(
    provider: Provider,
    state: MonitorState,
    now: Instant,
    model: MonitorViewModel,
    openUrl: (String) -> Unit,
    onBurn: () -> Unit,
) {
    val reading = state.reading(provider)
    val account = state.accounts[provider]
    val stale = state.allowanceIsStale(provider, now)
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
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MdSpacing.xs),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProviderMark(provider)
                        StatusTag(
                            if (state.demo) "Demo data" else account?.connectionText() ?: "Disconnected",
                            colors.surface, colors.onSurface,
                        )
                        reading?.subscriptionPlan?.let { SubscriptionPlanBadge(it) }
                    }
                    when {
                        provider == Provider.COPILOT && reading?.allowances?.isEmpty() == true -> {
                            Text("No personal usage available", style = MaterialTheme.typography.headlineMedium)
                            Text("GitHub didn’t report personal AI credits or premium requests this month. Usage paid by an organization is excluded.")
                        }
                        reading?.primary == null -> Text("Usage unavailable", style = MaterialTheme.typography.headlineMedium)
                        reading.primary?.kind == UsageKind.INCLUDED ->
                            Text("Most constrained", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                        else -> Text("Reported usage", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                    }
                    reading?.primary?.let {
                        AllowanceSummary(it, now, state.settings, highlight = true, showBreakdown = provider == Provider.COPILOT, stale = stale)
                    }
                    if (provider == Provider.COPILOT && !state.demo && reading?.primary?.fractionLeft == null) {
                        Text("GitHub didn’t provide a remaining quota. Check Billing and licensing → AI usage on GitHub.")
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = { openUrl(model.access.getValue(provider).url) }) { Text("Open GitHub billing") }
                    }
                    reading?.let {
                        if (!state.demo && account?.updatesDelayed == true) {
                            Text("We couldn’t refresh usage several times. Showing the last saved values. Pull down to retry.",
                                style = MaterialTheme.typography.bodyMedium, color = colors.tertiary)
                        }
                        Text(it.updatedText(now, interval), style = MaterialTheme.typography.bodyMedium)
                        if (dateFormat != QuotaDateFormat.RELATIVE) {
                            Text("Last successful refresh · ${localTime(it.fetchedAt, dateFormat)}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (provider in state.monitoredProviders) {
                        FilledTonalButton(shapes = ButtonDefaults.shapes(), onClick = onBurn) {
                            QuotaIcon("Burn")
                            Spacer(Modifier.width(MdSpacing.xs))
                            Text("View burn history")
                        }
                    }
                }
            }
        }
        if (reading != null) {
            val others = reading.allowances - listOfNotNull(reading.primary)
            if (others.isNotEmpty()) {
                item { SectionTitle("Other windows and usage") }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                        others.forEachIndexed { index, allowance ->
                            ListItem(
                                shapes = ListItemDefaults.shapes(shape = ListItemDefaults.segmentedShapes(index, others.size).shape),
                                colors = ListItemDefaults.colors(containerColor = colors.surfaceContainerLow),
                            ) {
                                AllowanceSummary(allowance, now, state.settings, showBreakdown = provider == Provider.COPILOT, stale = stale)
                            }
                        }
                    }
                }
            }
            if (provider == Provider.COPILOT && !state.demo && reading.primary?.fractionLeft != null) {
                val missing = buildList {
                    if (reading.allowances.none { it.unit == "AI credits" }) add("AI credit usage")
                    if (reading.allowances.none { it.unit == "tokens" }) add("token totals")
                }
                if (missing.isNotEmpty()) item {
                    SettingsCard {
                        Text("This refresh didn’t include ${missing.joinToString(" or ")}.")
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = { openUrl(model.access.getValue(provider).url) }) { Text("Open GitHub billing") }
                    }
                }
            }
            if (reading.allowances.size > 1) item {
                SettingsCard {
                    PreviewWindowToggles(state, model, provider, widget = false)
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SectionTitle(title: String) {
    Text(title, style = MaterialTheme.typography.headlineSmallEmphasized, modifier = Modifier.semantics { heading() })
}

@Composable
internal fun StatusTag(
    label: String,
    background: Color,
    foreground: Color,
    dotColor: Color? = null,
) {
    Surface(shape = CircleShape, color = background, contentColor = foreground) {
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
private fun QuotamanLogo(modifier: Modifier) {
    Image(
        painterResource(R.drawable.ic_quota_symbol),
        contentDescription = null,
        modifier = modifier.background(colorResource(R.color.quotaman_porcelain), CircleShape),
    )
}

@Composable
private fun QuotaSymbol() {
    Icon(painterResource(R.drawable.ic_quota_symbol), contentDescription = null)
}


@Composable
internal fun QuotaIcon(
    icon: String,
    modifier: Modifier = Modifier,
    describe: Boolean = false,
    filled: Boolean = false,
) {
    val color = LocalContentColor.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val accessibility = if (describe) Modifier.semantics { contentDescription = icon } else Modifier
    val offscreen = if (filled && icon == "Settings") {
        Modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    } else Modifier
    Canvas(modifier.size(24.dp).then(offscreen).then(accessibility)) {
        val s = size.width / 24f
        val stroke = 1.9f * s
        val lineStyle = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val mirror = rtl && (icon == "Back" || icon == "Next")
        withTransform({
            if (mirror) scale(scaleX = -1f, scaleY = 1f)
        }) {
            fun line(vararg points: Pair<Int, Int>) {
                val path = Path().apply {
                    moveTo(points.first().first * s, points.first().second * s)
                    points.drop(1).forEach { (x, y) -> lineTo(x * s, y * s) }
                }
                drawPath(path, color, style = lineStyle)
            }
            when (icon) {
                "Menu" -> {
                    line(4 to 7, 20 to 7)
                    line(4 to 12, 20 to 12)
                    line(4 to 17, 20 to 17)
                }
                "Back" -> { line(12 to 5, 5 to 12, 12 to 19); line(5 to 12, 20 to 12) }
                "Next" -> line(9 to 6, 15 to 12, 9 to 18)
                "Expand" -> line(6 to 9, 12 to 15, 18 to 9)
                "Refresh" -> {
                    drawArc(color, 5f, 312f, false, Offset(5 * s, 5 * s), Size(14 * s, 14 * s), style = lineStyle)
                    line(19 to 5, 19 to 10, 14 to 10)
                }
                "Burn" -> {
                    for (row in 0..2) for (column in 0..2) {
                        val alpha = when {
                            filled && row + column == 1 -> .55f
                            filled -> 1f
                            row + column == 1 -> .4f
                            else -> 1f
                        }
                        drawRoundRect(
                            color.copy(alpha = alpha),
                            Offset((3 + column * 6.5f) * s, (3 + row * 6.5f) * s),
                            Size(5 * s, 5 * s), androidx.compose.ui.geometry.CornerRadius(s),
                            style = if (filled || (row + column) % 2 == 0) androidx.compose.ui.graphics.drawscope.Fill else Stroke(1.2f * s),
                        )
                    }
                }
                "Providers" -> {
                    if (filled) {
                        drawCircle(color, 3.6f * s, Offset(12 * s, 8 * s))
                        drawArc(color, 180f, 180f, true, Offset(5 * s, 13 * s), Size(14 * s, 10 * s))
                    } else {
                        drawCircle(color, 3.2f * s, Offset(12 * s, 8 * s), style = lineStyle)
                        drawArc(color, 180f, 180f, false, Offset(5 * s, 13 * s), Size(14 * s, 10 * s), style = lineStyle)
                    }
                }
                "Widget" -> {
                    if (filled) {
                        drawRoundRect(color, Offset(4 * s, 4 * s), Size(16 * s, 5.2f * s), androidx.compose.ui.geometry.CornerRadius(1.5f * s))
                        drawRoundRect(color, Offset(4 * s, 10.8f * s), Size(6.4f * s, 9.2f * s), androidx.compose.ui.geometry.CornerRadius(1.5f * s))
                        drawRoundRect(color, Offset(12.2f * s, 10.8f * s), Size(7.8f * s, 9.2f * s), androidx.compose.ui.geometry.CornerRadius(1.5f * s))
                    } else {
                        line(4 to 4, 20 to 4, 20 to 20, 4 to 20, 4 to 4)
                        line(4 to 10, 20 to 10)
                        line(11 to 10, 11 to 20)
                    }
                }
                "Settings" -> {
                    if (filled) {
                        drawCircle(color, 7.6f * s, Offset(12 * s, 12 * s))
                        for (angle in 0 until 360 step 45) {
                            val rad = Math.toRadians(angle.toDouble())
                            val x1 = (12 + 6.5 * kotlin.math.cos(rad)).toFloat() * s
                            val y1 = (12 + 6.5 * kotlin.math.sin(rad)).toFloat() * s
                            val x2 = (12 + 9.4 * kotlin.math.cos(rad)).toFloat() * s
                            val y2 = (12 + 9.4 * kotlin.math.sin(rad)).toFloat() * s
                            drawLine(color, Offset(x1, y1), Offset(x2, y2), strokeWidth = 2.6f * s, cap = StrokeCap.Round)
                        }
                        drawCircle(color, 3.1f * s, Offset(12 * s, 12 * s), blendMode = BlendMode.Clear)
                    } else {
                        drawCircle(color, 3.1f * s, Offset(12 * s, 12 * s), style = lineStyle)
                        drawCircle(color, 7.2f * s, Offset(12 * s, 12 * s), style = lineStyle)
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
    }
}
