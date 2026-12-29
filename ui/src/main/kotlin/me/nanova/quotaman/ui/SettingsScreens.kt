package me.nanova.quotaman.ui

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.nanova.quotaman.domain.AlertPreferences
import me.nanova.quotaman.domain.BatteryWidgetLayout
import me.nanova.quotaman.domain.ConnectionMethod
import me.nanova.quotaman.domain.BrowserApproval
import me.nanova.quotaman.domain.DeviceSignInProgress
import me.nanova.quotaman.domain.MonitorState
import me.nanova.quotaman.domain.ProgressBarStyle
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.ProviderAccess
import me.nanova.quotaman.domain.ProviderOrderTarget
import me.nanova.quotaman.domain.QuotaDateFormat
import me.nanova.quotaman.domain.QuotaStatus
import me.nanova.quotaman.domain.QuotaTextSize
import me.nanova.quotaman.domain.QuotaValueMode
import me.nanova.quotaman.domain.ThemeMode
import me.nanova.quotaman.domain.AppSettings
import me.nanova.quotaman.domain.ModelBarDirection
import me.nanova.quotaman.domain.WidgetStyle
import me.nanova.quotaman.ui.theme.MdSpacing
import java.time.Instant
import kotlinx.coroutines.launch

@Composable
internal fun SettingsList(content: LazyListScope.() -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(MdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun GrokBillingDialog(
    model: MonitorViewModel,
    openApprovalUrl: (String) -> Unit,
    linked: Boolean,
    canLink: Boolean,
    dismiss: () -> Unit,
) {
    val connecting by model.connecting.collectAsStateWithLifecycle()
    val progress by model.deviceProgress.collectAsStateWithLifecycle()
    val error by model.connectionError.collectAsStateWithLifecycle()
    val connected by model.connectedProvider.collectAsStateWithLifecycle()
    val approval = progress as? BrowserApproval
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(approval?.verificationUrl) {
        if (approval != null && !opened) {
            opened = true
            openApprovalUrl(approval.verificationUrl)
        }
    }
    LaunchedEffect(connected) {
        if (connected == Provider.GROK) {
            model.clearConnectionFeedback()
            dismiss()
        }
    }
    val close = {
        model.cancelConnection()
        dismiss()
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Grok Billing V2") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    progress == DeviceSignInProgress.CheckingQuota -> Text("Checking your account and billing access…")
                    connecting -> Text("Approve sign-in in your browser, then return here.")
                    else -> {
                        Text("Sign in through Cursor with the same personal Grok account. Quotaman checks that the accounts match and syncs up to 91 days of daily tokens.")
                        Text("Quotaman encrypts this session on your device and renews it automatically when possible. Your quota sign-in stays connected.")
                        if (linked) TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                            model.unlinkGrokBilling()
                            dismiss()
                        }) { Text("Remove billing session") }
                        if (linked && !canLink) {
                            Text("Refresh Grok before linking billing again. You can still remove the saved session.")
                        }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        },
        confirmButton = {
            if (approval != null) {
                Button(shapes = ButtonDefaults.shapes(), onClick = { openApprovalUrl(approval.verificationUrl) }) { Text("Open browser") }
            } else if (!connecting && canLink) {
                Button(shapes = ButtonDefaults.shapes(), onClick = {
                    opened = false
                    model.linkGrokBilling()
                }) { Text(if (linked) "Link again" else "Sign in") }
            }
        },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = close) { Text(if (connecting) "Cancel" else "Close") } },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AccountsScreen(
    state: MonitorState, access: Map<Provider, ProviderAccess>, connecting: Boolean,
    model: MonitorViewModel, openUrl: (String) -> Unit, openApprovalUrl: (String) -> Unit,
    requestNotifications: (AlertChannel) -> Unit,
) {
    val connectionError by model.connectionError.collectAsStateWithLifecycle()
    val deviceProgress by model.deviceProgress.collectAsStateWithLifecycle()
    val browserSignIn by model.browserSignIn.collectAsStateWithLifecycle()
    val connectedProvider by model.connectedProvider.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var appBlocked by remember { mutableStateOf(false) }
    var blockedChannels by remember { mutableStateOf(emptyList<AlertChannel>()) }
    LifecycleResumeEffect(context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        appBlocked = !manager.areNotificationsEnabled()
        blockedChannels = AlertChannel.entries.filter { it.isBlocked(manager) }
        onPauseOrDispose { }
    }
    var connectProvider by rememberSaveable { mutableStateOf<Provider?>(null) }
    var webProvider by rememberSaveable { mutableStateOf<Provider?>(null) }
    var managingConnection by rememberSaveable { mutableStateOf(false) }
    var connectionMethod by rememberSaveable { mutableStateOf<ConnectionMethod?>(null) }
    var openedBrowser by rememberSaveable { mutableStateOf(false) }
    var disconnectProvider by remember { mutableStateOf<Provider?>(null) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(connectedProvider) {
        if (connectedProvider != null && (connectedProvider == connectProvider || connectedProvider == webProvider)) {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            connectProvider = null
            webProvider = null
            model.clearConnectionFeedback()
        }
    }
    LaunchedEffect(connectionError) {
        if (connectionError != null && (connectProvider != null || webProvider != null)) {
            haptics.performHapticFeedback(HapticFeedbackType.Reject)
        }
    }
    SettingsList {
        if (state.demo) {
            item {
                Text(
                    "Quota and Burn show demo data. Providers shows your real connections. Connecting a provider turns off demo mode.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val (saved, available) = state.appOrder.partition { it in state.accounts }
        val renderProvider: @Composable (Provider) -> Unit = { provider ->
            val account = state.accounts[provider]
            val providerAccess = access.getValue(provider)
            SettingsCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProviderMark(provider)
                    ProviderName(provider, Modifier.weight(1f, fill = false))
                    account?.reading?.subscriptionPlan?.let { SubscriptionPlanBadge(it) }
                }
                Text(
                    account?.connectionText() ?: if (providerAccess.canConnect) "Disconnected" else "Live connection unavailable",
                    style = MaterialTheme.typography.labelLarge,
                )
                account?.connectionMethod?.let { method ->
                    Text("Via ${method.title.lowercase()}", style = MaterialTheme.typography.bodyMedium)
                }
                if (account == null) Text(providerAccess.note, style = MaterialTheme.typography.bodyMedium)
                if (account != null || providerAccess.canConnect) {
                    FilledTonalButton(shapes = ButtonDefaults.shapes(), enabled = !connecting, onClick = {
                        model.clearConnectionFeedback()
                        managingConnection = account != null
                        connectionMethod = null
                        connectProvider = provider
                    }) { Text(if (account == null) "Connect" else "Manage connection") }
                } else {
                    OutlinedButton(shapes = ButtonDefaults.shapes(), onClick = { openUrl(providerAccess.url) }) {
                        Text(providerAccess.linkLabel)
                    }
                }
                if (account != null) {
                    val alerts = state.alerts[provider] ?: AlertPreferences()
                    Text("Notifications", style = MaterialTheme.typography.titleMedium)
                    for (channel in AlertChannel.entries) {
                        val checked = channel.enabledFor(alerts)
                        val description = when (channel) {
                            AlertChannel.QUOTA -> "At ${state.settings.lowQuotaThresholdPercent}% remaining or less when a balance is available."
                            AlertChannel.RESET -> if (state.settings.resetReminderOnlyWhenLow) {
                                "Notify at the estimated reset time only when this window is at ${state.settings.lowQuotaThresholdPercent}% remaining or less."
                            } else {
                                "Notify me at the estimated reset time for this provider’s quota windows."
                            }
                        }
                        Toggle(channel.label, description, checked) { enabled ->
                            model.setAlerts(provider, channel.setEnabled(alerts, enabled))
                            if (enabled) requestNotifications(channel)
                        }
                        if (checked && (appBlocked || channel in blockedChannels)) {
                            TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                                val intent = if (appBlocked) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                else Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_CHANNEL_ID, channel.id)
                                try {
                                    context.startActivity(intent.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                                } catch (_: ActivityNotFoundException) {
                                    android.widget.Toast.makeText(
                                        context, "Android settings are unavailable", android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }) {
                                Text(if (appBlocked) "Notifications blocked · Open Android settings"
                                    else "${channel.label} blocked · Open Android settings")
                            }
                        }
                    }
                }
            }
        }
        items(saved.size, key = { saved[it].name }) { renderProvider(saved[it]) }
        if (saved.isNotEmpty() && available.isNotEmpty()) {
            item(key = "add-provider-header") {
                Text(
                    "Add a provider",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(top = MdSpacing.xs).semantics { heading() },
                )
            }
        }
        items(available.size, key = { available[it].name }) { renderProvider(available[it]) }
    }
    connectProvider?.takeIf { connectionMethod == null }?.let { provider ->
        val providerAccess = access.getValue(provider)
        ConnectionSheet(
            provider = provider,
            access = providerAccess,
            account = state.accounts[provider],
            managing = managingConnection,
            connecting = connecting,
            dateFormat = state.settings.quotaDateFormat,
            onClose = { connectProvider = null },
            onChoose = { method ->
                if (method == ConnectionMethod.WEB_SESSION) {
                    connectProvider = null
                    webProvider = provider
                } else {
                    connectionMethod = method
                    openedBrowser = false
                    if (method == ConnectionMethod.DEVICE_CODE) model.connectWithDeviceCode(provider)
                }
            },
            onSwitch = { managingConnection = false },
            onOpenUsage = { openUrl(providerAccess.url) },
            onDisconnect = {
                connectProvider = null
                disconnectProvider = provider
            },
        )
    }
    connectProvider?.takeIf { connectionMethod != null }?.let { provider ->
        val providerAccess = access.getValue(provider)
        val manualEntry = connectionMethod == ConnectionMethod.PERSONAL_ACCESS_TOKEN
        val dashboard = connectionMethod == ConnectionMethod.GROK_DASHBOARD
        val code = deviceProgress as? BrowserApproval
        val userCode = code?.code
        val browserSignInMethod = connectionMethod == ConnectionMethod.BROWSER_OAUTH
        val browserCode = rememberSaveable(provider) { mutableStateOf("") }
        LaunchedEffect(provider, browserSignInMethod) {
            if (browserSignInMethod && browserSignIn == null) model.startBrowserSignIn(provider)
        }
        val approvalUrl = if (dashboard) code?.verificationUrl else browserSignIn?.authorizationUrl
        LaunchedEffect(approvalUrl) {
            val url = approvalUrl ?: return@LaunchedEffect
            if (!openedBrowser) {
                openedBrowser = true
                openApprovalUrl(url)
            }
        }
        val prompt = providerAccess.credential
        val credential = remember(provider) { TextFieldState() }
        val close = {
            model.cancelConnection()
            connectProvider = null
        }
        val action = if (provider in state.accounts) "Reconnect" else "Connect"
        AlertDialog(
            onDismissRequest = close,
            title = { Text("$action ${provider.label}") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (dashboard) {
                        when {
                            deviceProgress == DeviceSignInProgress.CheckingQuota -> Text("Checking Grok dashboard access…")
                            connecting -> Text("Approve sign-in in the browser. Return here if the page stays open.")
                            else -> {
                                Text("Sign in with Grok Build through Cursor to sync personal token totals and model limits.")
                                Text("Approval creates a 90-day Quotaman user API key. It can run paid agents. Quotaman uses it only to read usage and stores it encrypted on this device.")
                                Text("Disconnecting removes the local copy. Revoke keys in the Grok dashboard, including after a failed or cancelled setup.")
                                if (state.accounts[provider]?.connectionMethod == ConnectionMethod.DEVICE_CODE) {
                                    Text("Switching replaces your xAI connection and its local history after quota access is verified.")
                                }
                            }
                        }
                    } else if (manualEntry && prompt != null) {
                        Text(prompt.instructions)
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = { openUrl(prompt.setupUrl) }) { Text(prompt.setupLabel) }
                        OutlinedSecureTextField(
                            state = credential,
                            label = { Text(prompt.label) },
                            trailingIcon = {
                                PasteButton(!connecting) { credential.setTextAndPlaceCursorAtEnd(it) }
                            },
                            modifier = Modifier.fillMaxWidth().semantics {
                                // Keep the accessibility text masked as well as the rendered field.
                                editableText = AnnotatedString("•".repeat(credential.text.length))
                            },
                            enabled = !connecting,
                            shape = MaterialTheme.shapes.large,
                            textObfuscationMode = TextObfuscationMode.Hidden,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        )
                    } else if (browserSignInMethod) {
                        Text(browserSignIn?.instructions ?: "Waiting for the provider to return to this app.")
                        OutlinedTextField(
                            value = browserCode.value,
                            onValueChange = { browserCode.value = it },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !connecting,
                            label = { Text("Sign-in code") },
                            trailingIcon = { PasteButton(!connecting) { browserCode.value = it } },
                            shape = MaterialTheme.shapes.large,
                            singleLine = true,
                        )
                        TextButton(
                            shapes = ButtonDefaults.shapes(),
                            enabled = !connecting && (browserSignIn != null || connectionError != null),
                            onClick = {
                                if (connectionError != null) {
                                    openedBrowser = false
                                    model.startBrowserSignIn(provider)
                                } else {
                                    browserSignIn?.let { openApprovalUrl(it.authorizationUrl) }
                                }
                            },
                        ) { Text(if (connectionError != null) "Start sign-in again" else "Open the sign-in page again") }
                    } else {
                        when {
                            code != null && userCode != null -> {
                                Text("Enter or confirm this code on ${code.siteName} and approve access. If the page stays open after approval, close it to return here.")
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    shape = MaterialTheme.shapes.large,
                                ) {
                                    Text(
                                        userCode,
                                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                        style = MaterialTheme.typography.headlineSmall,
                                    )
                                }
                            }
                            deviceProgress == DeviceSignInProgress.CheckingQuota ->
                                Text("Device approved. Checking quota access…")
                            connecting -> Text("Requesting a sign-in code…")
                        }
                    }
                    connectionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (providerAccess.methods.size > 1) {
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                            model.cancelConnection()
                            managingConnection = false
                            connectionMethod = null
                        }) { Text("Choose another method") }
                    }
                    if (connecting) LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
                }
            },
            confirmButton = {
                when {
                    manualEntry -> Button(
                        shapes = ButtonDefaults.shapes(),
                        enabled = credential.text.isNotBlank() && !connecting,
                        onClick = { model.connect(provider, credential.text.toString()) },
                    ) { Text(action) }
                    browserSignInMethod -> Button(
                        shapes = ButtonDefaults.shapes(),
                        enabled = browserCode.value.isNotBlank() && !connecting,
                        onClick = { model.finishBrowserSignIn(provider, browserCode.value) },
                    ) { Text(action) }
                    dashboard && code != null -> Button(shapes = ButtonDefaults.shapes(), onClick = {
                        openApprovalUrl(code.verificationUrl)
                    }) { Text("Reopen browser") }
                    dashboard -> Button(shapes = ButtonDefaults.shapes(), enabled = !connecting, onClick = {
                        openedBrowser = false
                        model.connectGrokDashboard()
                    }) { Text("Sign in and create key") }
                    code != null && userCode != null -> Button(shapes = ButtonDefaults.shapes(), onClick = {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("${code.siteName} approval code", userCode)))
                            if (model.deviceProgress.value == code) openApprovalUrl(code.verificationUrl)
                        }
                    }) { Text("Copy code and open ${code.siteName}") }
                    !connecting -> Button(shapes = ButtonDefaults.shapes(), onClick = { model.connectWithDeviceCode(provider) }) { Text("Get a sign-in code") }
                }
            },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = close) { Text("Cancel") } },
        )
    }
    disconnectProvider?.let { provider ->
        AlertDialog(
            onDismissRequest = { disconnectProvider = null },
            title = { Text("Disconnect ${provider.label}?") },
            text = {
                val revoke = if (state.accounts[provider]?.connectionMethod == ConnectionMethod.GROK_DASHBOARD)
                    " Revoke the Quotaman API key separately in the Grok dashboard." else ""
                Text("This removes the saved sign-in, readings and daily burn history, and cancels this provider’s alerts.$revoke")
            },
            confirmButton = {
                Button(
                    shapes = ButtonDefaults.shapes(),
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        model.disconnect(provider)
                        disconnectProvider = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text("Disconnect") }
            },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { disconnectProvider = null }) { Text("Cancel") } },
        )
    }
    webProvider?.let { provider ->
        val signIn = access.getValue(provider).webSignIn
        val cancelWeb = {
            model.cancelConnection()
            webProvider = null
        }
        LaunchedEffect(provider) {
            if (signIn == null && browserSignIn == null) {
                model.startBrowserSignIn(provider, ConnectionMethod.WEB_SESSION)
            }
        }
        if (signIn != null) {
            SessionSignIn(
                provider = provider,
                signIn = signIn,
                connecting = connecting,
                error = connectionError,
                onCaptured = { cookie, pageUrl -> model.connectWithWebSession(provider, cookie, pageUrl) },
                onCancel = cancelWeb,
            )
        } else {
            OAuthWebSignIn(
                provider = provider,
                authorizationUrl = browserSignIn?.authorizationUrl,
                connecting = connecting,
                error = connectionError,
                onCancel = cancelWeb,
                onRetry = { model.startBrowserSignIn(provider, ConnectionMethod.WEB_SESSION) },
            )
        }
    }
}

private enum class WidgetTab(val label: String) {
    QUOTA("Quota"), DAILY("Daily burn"), MODELS("Models"),
}

@Composable
internal fun WidgetSettings(
    state: MonitorState, now: Instant, refreshing: Boolean, model: MonitorViewModel, pinWidget: (() -> Unit)?,
    pinBatteryWidget: (() -> Unit)?,
    pinBurnWidget: (() -> Unit)?,
    pinModelBurnWidget: (() -> Unit)? = null,
) {
    var reorder by rememberSaveable { mutableStateOf(false) }
    val settings = state.settings
    var tab by rememberSaveable { mutableStateOf(WidgetTab.QUOTA) }
    val battery = settings.widgetStyle == WidgetStyle.BATTERY
    val pin = when (tab) {
        WidgetTab.QUOTA -> if (battery) pinBatteryWidget else pinWidget
        WidgetTab.DAILY -> pinBurnWidget
        WidgetTab.MODELS -> pinModelBurnWidget
    }
    val name = when (tab) {
        WidgetTab.QUOTA -> if (battery) "Battery" else "Quota"
        WidgetTab.DAILY -> "Daily burn"
        WidgetTab.MODELS -> "Model burn"
    }
    SettingsList {
        item {
            ConnectedChoices(WidgetTab.entries, tab, WidgetTab::label) { tab = it }
        }
        item {
            SettingsCard {
                Text(name, style = MaterialTheme.typography.titleLarge)
                when (tab) {
                    WidgetTab.DAILY -> Text("Tap the provider or metric on the widget to cycle through available choices. Tap the chart to open Burn.")
                    WidgetTab.MODELS -> {
                        Text("Tokens by model over the last 91 days. Colors identify providers. ≈ marks estimates.")
                        Text("Bar direction", style = MaterialTheme.typography.titleSmall)
                        ConnectedChoices(ModelBarDirection.entries, settings.modelBarDirection, ModelBarDirection::label) { direction ->
                            model.updateSettings { it.copy(modelBarDirection = direction) }
                        }
                        ModelWidgetPreview(state)
                    }
                    WidgetTab.QUOTA -> QuotaWidgetOptions(settings, model)
                }
                if (pin != null) {
                    Button(onClick = pin, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                        Text("Add $name widget")
                    }
                } else {
                    val app = stringResource(R.string.app_name)
                    val entry = if (name == "Quota") app else "$app ($name)"
                    Text("Choose $entry in your launcher’s widget picker.")
                }
            }
        }
        if (tab == WidgetTab.QUOTA) item {
            SettingsCard {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(if (state.demo) "Demo preview" else "Widget preview", style = MaterialTheme.typography.titleLarge)
                    if (settings.widgetStyle != WidgetStyle.STANDARD && state.widgetOrder.any { it in state.widgetProviders }) {
                        QuotaRefreshButton(refreshing) { model.refresh(force = true) }
                    }
                }
                val selected = state.widgetOrder.filter { it in state.widgetProviders }.mapNotNull { provider ->
                    state.reading(provider)?.let { provider to it }
                }
                if (settings.widgetStyle == WidgetStyle.BATTERY && settings.batteryWidgetLayout == BatteryWidgetLayout.BAR) {
                    BatteryBarsWidgetPreview(state)
                } else if (selected.isEmpty()) Text("No readings to show")
                else if (settings.widgetStyle == WidgetStyle.BATTERY) {
                    BatteryWidgetPreview(selected, state, now)
                } else {
                    selected.forEachIndexed { index, (provider, reading) ->
                        val allowances = state.previews(provider, widget = true)
                        val colors = MaterialTheme.colorScheme
                        Surface(
                            color = colors.surface,
                            shape = MaterialTheme.shapes.large,
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ProviderMark(provider)
                                    ProviderName(provider, Modifier.weight(1f))
                                    reading.subscriptionPlan?.let { SubscriptionPlanBadge(it) }
                                    if (index == 0) {
                                        QuotaRefreshButton(refreshing) { model.refresh(force = true) }
                                    }
                                }
                                allowances.forEach { allowance ->
                                    val usageColor = when (allowance.quotaStatus(state.settings.lowQuotaThresholdPercent)) {
                                        QuotaStatus.LOW, QuotaStatus.EXHAUSTED -> colors.error
                                        else -> colors.primary
                                    }
                                    val fraction = allowance.displayedFraction(settings.quotaValueMode)?.toFloat()
                                    if (settings.widgetProgressStyle == ProgressBarStyle.CIRCLE && fraction != null) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            QuotaCircularProgress(
                                                progress = fraction,
                                                color = usageColor,
                                                trackColor = colors.surfaceContainerHighest,
                                                size = 44.dp * settings.quotaTextSize.scale.coerceAtMost(1.25f),
                                                strokeWidth = 4.dp,
                                                labelStyle = MaterialTheme.typography.labelSmall.scaleQuotaText(settings),
                                            )
                                            Column(Modifier.weight(1f)) {
                                                Text(allowance.displayLabel(), style = MaterialTheme.typography.titleSmall.scaleQuotaText(settings))
                                                Text(allowance.widgetSummary(now, settings), style = MaterialTheme.typography.bodySmall.scaleQuotaText(settings))
                                            }
                                        }
                                    } else {
                                        Text(allowance.displayLabel(), style = MaterialTheme.typography.titleSmall.scaleQuotaText(settings))
                                        fraction?.let {
                                            QuotaLinearProgress(
                                                progress = it,
                                                style = settings.widgetProgressStyle,
                                                color = usageColor,
                                                trackColor = colors.surfaceContainerHighest,
                                                height = 12.dp * settings.quotaTextSize.scale,
                                            )
                                        }
                                        Text(allowance.widgetSummary(now, settings), style = MaterialTheme.typography.bodySmall.scaleQuotaText(settings))
                                    }
                                }
                                Text(
                                    reading.updatedText(now, state.settings.refreshIntervalMinutes),
                                    color = colors.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle("Providers for all widgets")
                Text("Provider selection and order are shared. Window choices apply only to Quota.")
                OutlinedButton(shapes = ButtonDefaults.shapes(), onClick = { reorder = true }) { Text("Reorder providers") }
            }
        }
        items(state.widgetOrder.size, key = { state.widgetOrder[it].name }) { index ->
            val provider = state.widgetOrder[index]
            SettingsCard {
                Toggle(
                    provider.label, null, provider in state.widgetProviders,
                    leadingContent = { ProviderMark(provider) },
                ) { model.setWidgetProvider(provider, it) }
                if (tab == WidgetTab.QUOTA && provider in state.widgetProviders && !state.reading(provider)?.allowances.isNullOrEmpty()) {
                    PreviewWindowToggles(state, model, provider, widget = true)
                }
            }
        }
    }
    if (reorder) {
        ProviderOrderDialog("Widget provider order", state.widgetOrder, { reorder = false }) { order ->
            model.setProviderOrder(ProviderOrderTarget.WIDGET, order)
        }
    }
}

@Composable
private fun QuotaWidgetOptions(settings: AppSettings, model: MonitorViewModel) {
    Text(
        "Widget style",
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ConnectedChoices(WidgetStyle.entries, settings.widgetStyle, WidgetStyle::label) { style ->
        model.updateSettings { it.copy(widgetStyle = style) }
    }
    if (settings.widgetStyle == WidgetStyle.STANDARD) {
        Spacer(Modifier.height(MdSpacing.xxs))
        Text(
            "Widget progress bar",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ConnectedChoices(ProgressBarStyle.entries, settings.widgetProgressStyle, ProgressBarStyle::label) { style ->
            model.updateSettings { it.copy(widgetProgressStyle = style) }
        }
    } else {
        Spacer(Modifier.height(MdSpacing.xxs))
        Text(
            "Battery layout",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ConnectedChoices(
            BatteryWidgetLayout.entries, settings.batteryWidgetLayout, BatteryWidgetLayout::label,
        ) { layout ->
            model.updateSettings { it.copy(batteryWidgetLayout = layout) }
        }
    }
}

@Composable
internal fun PreferencesScreen(state: MonitorState, model: MonitorViewModel, appVersion: String) {
    val settings = state.settings
    val context = LocalContext.current
    var showLicenses by rememberSaveable { mutableStateOf(false) }

    SettingsList {
        item {
            SettingsCard {
                Text("Appearance", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Theme",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ConnectedChoices(ThemeMode.entries, settings.themeMode, ThemeMode::label) { mode ->
                    model.updateSettings { it.copy(themeMode = mode) }
                }
                if (Build.VERSION.SDK_INT >= 31) {
                    Spacer(Modifier.height(MdSpacing.xxs))
                    Toggle(
                        label = "Dynamic color",
                        description = "Adapt surface and accent colors to your wallpaper.",
                        checked = settings.dynamicColor,
                    ) { enabled -> model.updateSettings { it.copy(dynamicColor = enabled) } }
                }
            }
        }
        item {
            SettingsCard {
                Text("Quota display", style = MaterialTheme.typography.titleLarge)
                Text("Applies to the app and home screen widget.", style = MaterialTheme.typography.bodyMedium)
                DisplayChoice("App progress bar", settings.appProgressStyle, ProgressBarStyle.entries, ProgressBarStyle::label) { style ->
                    model.updateSettings { it.copy(appProgressStyle = style) }
                }
                DisplayChoice("Text size", settings.quotaTextSize, QuotaTextSize.entries, QuotaTextSize::label) { size ->
                    model.updateSettings { it.copy(quotaTextSize = size) }
                }
                DisplayChoice("Date format", settings.quotaDateFormat, QuotaDateFormat.entries, QuotaDateFormat::label) { format ->
                    model.updateSettings { it.copy(quotaDateFormat = format) }
                }
                DisplayChoice("Show quota as", settings.quotaValueMode, QuotaValueMode.entries, QuotaValueMode::label) { mode ->
                    model.updateSettings { it.copy(quotaValueMode = mode) }
                }
            }
        }
        item {
            SettingsCard {
                Text("Monitoring & alerts", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Background refresh interval",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ConnectedChoices(
                    choices = listOf(15, 30, 60), selected = settings.refreshIntervalMinutes,
                    label = { if (it == 60) "1 hour" else "$it min" },
                ) { minutes ->
                    model.updateSettings { it.copy(refreshIntervalMinutes = minutes) }
                }
                Spacer(Modifier.height(MdSpacing.xxs))
                Text(
                    "Low-quota threshold",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ConnectedChoices(listOf(10, 20, 30), settings.lowQuotaThresholdPercent, { "$it%" }) { percent ->
                    model.updateSettings { it.copy(lowQuotaThresholdPercent = percent) }
                }
                Toggle(
                    label = "Reset reminder only when low",
                    description = "Notify at the estimated reset time only when remaining quota is at or below the low-quota threshold.",
                    checked = settings.resetReminderOnlyWhenLow,
                ) { enabled -> model.updateSettings { it.copy(resetReminderOnlyWhenLow = enabled) } }
            }
        }
        item {
            SettingsCard {
                Text("Demo", style = MaterialTheme.typography.titleLarge)
                Toggle(
                    label = "Demo mode",
                    description = "Preview sample readings in the app and widget.",
                    checked = state.demo,
                ) { model.setDemo(it) }
            }
        }
        item {
            SettingsCard {
                Text("About", style = MaterialTheme.typography.titleLarge)
                Text(
                    "${stringResource(R.string.app_name)} · v$appVersion",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(shapes = ButtonDefaults.shapes(), onClick = { showLicenses = true }) {
                    Text("Icon licenses")
                }
            }
        }
    }

    if (showLicenses) {
        val licenseText = remember(context) {
            runCatching {
                context.assets.open("licenses/lobe-icons.txt").bufferedReader().use { it.readText() }
            }.getOrElse { "Lobe Icons — MIT License" }
        }
        AlertDialog(
            onDismissRequest = { showLicenses = false },
            title = { Text("Third-party icon licenses") },
            text = {
                Text(
                    licenseText,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { showLicenses = false }) { Text("Close") } },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun <T> ConnectedChoices(
    choices: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        choices.forEachIndexed { index, choice ->
            val checked = choice == selected
            FilledTonalToggleButton(
                checked = checked,
                onCheckedChange = {
                    if (!checked) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onSelect(choice)
                    }
                },
                modifier = Modifier.weight(1f).semantics {
                    this.selected = checked
                    role = Role.RadioButton
                },
                shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    choices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                contentPadding = PaddingValues(horizontal = MdSpacing.xs, vertical = MdSpacing.xxs),
            ) { Text(label(choice), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun <T> DisplayChoice(title: String, selected: T, choices: List<T>, label: (T) -> String, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "Choice expand",
    )
    Box {
        ListItem(
            onClick = { expanded = true },
            shapes = ListItemDefaults.shapes(shape = MaterialTheme.shapes.medium),
            modifier = Modifier.fillMaxWidth().semantics {
                stateDescription = if (expanded) "Expanded" else "Collapsed"
            },
            supportingContent = { Text(label(selected)) },
            trailingContent = { Chevron(Modifier.graphicsLayer { rotationZ = rotation }) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) { Text(title) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            choices.forEachIndexed { index, choice ->
                SelectableDropdownMenuItem(
                    selected = choice == selected,
                    text = { Text(label(choice)) },
                    shapes = MenuDefaults.itemShape(index, choices.size),
                    onClick = {
                        expanded = false
                        if (choice != selected) {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            onSelect(choice)
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun PreviewWindowToggles(state: MonitorState, model: MonitorViewModel, provider: Provider, widget: Boolean) {
    val allowances = state.reading(provider)?.allowances.orEmpty()
    val selected = state.previews(provider, widget).map { it.id }.toSet()
    Text(if (widget) "Widget windows" else "Show on Quota", style = MaterialTheme.typography.titleMedium)
    Text(
        if (widget) "Choose at least one window." else "Choose at least one window. Hiding a limit won’t change provider status.",
        style = MaterialTheme.typography.bodySmall,
    )
    allowances.forEach { allowance ->
        val checked = allowance.id in selected
        Toggle(allowance.displayLabel(), null, checked, enabled = !checked || selected.size > 1) { enabled ->
            val updated = if (enabled) selected + allowance.id else selected - allowance.id
            if (updated.isNotEmpty()) model.setPreviewWindows(provider, widget, updated)
        }
    }
}

@Composable
internal fun ProviderOrderDialog(
    title: String,
    order: List<Provider>,
    onClose: () -> Unit,
    onSave: (List<Provider>) -> Unit,
) {
    var current by remember { mutableStateOf(order) }
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    val view = LocalView.current
    val rowSpacing = MdSpacing.xxs
    fun move(provider: Provider, to: Int) {
        val from = current.indexOf(provider)
        if (from < 0 || to !in current.indices || from == to) return
        current = current.toMutableList().apply { add(to, removeAt(from)) }
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(rowSpacing)) {
                Text("Drag a handle to reorder providers.", style = MaterialTheme.typography.bodyMedium)
                val density = androidx.compose.ui.platform.LocalDensity.current
                val rowHeight = 56.dp * density.fontScale.coerceAtLeast(1f)
                val step = with(density) { (rowHeight + rowSpacing).toPx() }
                current.forEachIndexed { index, provider ->
                    key(provider) {
                        var dragging by remember { mutableStateOf(false) }
                        var dragOffset by remember { mutableFloatStateOf(0f) }
                        val target = index * step
                        val position by animateFloatAsState(
                            target + dragOffset,
                            if (dragging) snap() else MaterialTheme.motionScheme.defaultSpatialSpec(),
                            label = "Provider position",
                        )
                        val lift by animateFloatAsState(
                            if (dragging) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "Lift",
                        )
                        val surface = MaterialTheme.colorScheme.secondaryContainer
                        Row(
                            Modifier.fillMaxWidth().height(rowHeight).zIndex(lift)
                                .graphicsLayer {
                                    translationY = if (dragging) dragOffset else position - target
                                    scaleX = 1f + lift * .025f
                                    scaleY = scaleX
                                }
                                .background(surface.copy(alpha = lift.coerceIn(0f, 1f)), MaterialTheme.shapes.medium),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(48.dp).semantics { contentDescription = "Drag ${provider.label} to reorder" }
                                    .pointerInput(provider, view, step) {
                                        var beforeDrag = emptyList<Provider>()
                                        detectDragGestures(
                                            onDragStart = {
                                                dragOffset = 0f
                                                beforeDrag = current
                                                dragging = true
                                                ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.DRAG_START)
                                            },
                                            onDragEnd = {
                                                dragging = false
                                                dragOffset = 0f
                                                haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                            },
                                            onDragCancel = {
                                                dragging = false
                                                dragOffset = 0f
                                                current = beforeDrag
                                            },
                                        ) { change, amount ->
                                            change.consume()
                                            val slot = current.indexOf(provider)
                                            dragOffset = (dragOffset + amount.y).coerceIn(-slot * step, (current.lastIndex - slot) * step)
                                            while (kotlin.math.abs(dragOffset) > step / 2) {
                                                val direction = if (dragOffset > 0) 1 else -1
                                                val from = current.indexOf(provider)
                                                if (from + direction !in current.indices) { dragOffset = 0f; break }
                                                move(provider, from + direction)
                                                dragOffset -= direction * step
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                val color = if (dragging) MaterialTheme.colorScheme.primary else LocalContentColor.current
                                Canvas(Modifier.size(20.dp)) {
                                    for (line in 1..3) {
                                        val y = size.height * line / 4
                                        drawLine(color, Offset(size.width * .2f, y), Offset(size.width * .8f, y), 2.dp.toPx(), StrokeCap.Round)
                                    }
                                }
                            }
                            ProviderName(provider, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            OrderButton(provider, earlier = true, enabled = index > 0) { move(provider, index - 1) }
                            OrderButton(provider, earlier = false, enabled = index < current.lastIndex) { move(provider, index + 1) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { onSave(current); onClose() }) { Text("Done") } },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = onClose) { Text("Cancel") } },
    )
}

@Composable
private fun OrderButton(provider: Provider, earlier: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val direction = if (earlier) "up" else "down"
    IconButton(
        shapes = IconButtonDefaults.shapes(),
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.semantics { contentDescription = "Move ${provider.label} $direction" },
    ) {
        Chevron(Modifier.graphicsLayer { rotationZ = if (earlier) 180f else 0f })
    }
}

@Composable
private fun Chevron(modifier: Modifier = Modifier) {
    val color = LocalContentColor.current
    Canvas(modifier.size(20.dp)) {
        val path = Path().apply {
            moveTo(size.width * .18f, size.height * .33f)
            lineTo(size.width / 2f, size.height * .67f)
            lineTo(size.width * .82f, size.height * .33f)
        }
        drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SettingsCard(
    containerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surfaceContainerLow,
    shape: androidx.compose.ui.graphics.Shape = MaterialTheme.shapes.extraLarge,
    header: (@Composable () -> Unit)? = null,
    showContent: Boolean = true,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val effectsSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val sizeSpec = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.unit.IntSize>()
    Surface(color = containerColor, shape = shape) {
        Column(Modifier.fillMaxWidth()) {
            header?.invoke()
            AnimatedVisibility(
                visible = header == null || showContent,
                enter = fadeIn(effectsSpec) + expandVertically(sizeSpec),
                exit = fadeOut(effectsSpec) + shrinkVertically(sizeSpec),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = if (header == null) 16.dp else 4.dp,
                        bottom = 16.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun Toggle(
    label: String,
    description: String?,
    checked: Boolean,
    leadingContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    ListItem(
        checked = checked,
        onCheckedChange = { value ->
            haptics.performHapticFeedback(if (value) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
            onChange(value)
        },
        shapes = ListItemDefaults.shapes(shape = MaterialTheme.shapes.medium),
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).semantics { role = Role.Switch },
        enabled = enabled,
        leadingContent = leadingContent,
        supportingContent = description?.let { { Text(it) } },
        trailingContent = { Switch(checked, onCheckedChange = null, enabled = enabled) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) { Text(label) }
}

@Composable
private fun BatteryBarsWidgetPreview(state: MonitorState) {
    val settings = state.settings
    val colors = MaterialTheme.colorScheme
    val providers = state.widgetOrder.filter {
        it in state.widgetProviders && (state.demo || it in state.accounts)
    }
    if (providers.isEmpty()) {
        Text("No provider readings")
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        providers.forEachIndexed { index, provider ->
            val allowance = state.previews(provider, widget = true).firstOrNull()
            val progress = allowance?.displayedFraction(settings.quotaValueMode)?.toFloat() ?: 0f
            val (track, accent, contentColor) = when (allowance?.quotaStatus(settings.lowQuotaThresholdPercent)) {
                QuotaStatus.LOW, QuotaStatus.EXHAUSTED -> Triple(colors.errorContainer, colors.error, colors.onErrorContainer)
                else -> if (index == 0) {
                    Triple(colors.primaryContainer, colors.primary, colors.onPrimaryContainer)
                } else {
                    Triple(colors.secondaryContainer, colors.secondary, colors.onSecondaryContainer)
                }
            }
            val fill = lerp(track, accent, 0.35f)
            Surface(color = track, contentColor = contentColor, shape = MaterialTheme.shapes.medium) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).drawBehind {
                        val filledWidth = size.width * progress.coerceIn(0f, 1f)
                        val start = if (layoutDirection == LayoutDirection.Rtl) size.width - filledWidth else 0f
                        val radius = 16.dp.toPx()
                        if (filledWidth > 0f) {
                            drawRoundRect(
                                color = fill,
                                topLeft = Offset(start, 0f),
                                size = Size(filledWidth, size.height),
                                cornerRadius = CornerRadius(radius.coerceAtMost(filledWidth / 2f), radius),
                            )
                        }
                    }.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(painterResource(provider.iconRes), null, Modifier.size(20.dp))
                    Text(
                        provider.label, Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        allowance?.valueText(settings.quotaValueMode) ?: "—",
                        style = MaterialTheme.typography.titleMedium.scaleQuotaText(settings)
                            .copy(fontFeatureSettings = "tnum"),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun BatteryWidgetPreview(
    selected: List<Pair<Provider, me.nanova.quotaman.domain.Reading>>,
    state: MonitorState,
    now: Instant,
) {
    val settings = state.settings
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        selected.chunked(2).forEach { rowItems ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { (provider, _) ->
                    val allowance = state.previews(provider, widget = true).firstOrNull()
                    val fraction = allowance?.displayedFraction(settings.quotaValueMode)?.toFloat()
                    val status = allowance?.quotaStatus(settings.lowQuotaThresholdPercent)
                    val accent = colorResource(provider.accentRes)
                    val ringColor = when (status) {
                        QuotaStatus.LOW, QuotaStatus.EXHAUSTED -> colors.error
                        else -> accent
                    }
                    Surface(
                        modifier = Modifier.weight(1f),
                        color = colors.surface,
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            QuotaCircularProgress(
                                progress = fraction ?: 0f,
                                color = ringColor,
                                trackColor = colors.surfaceContainerHighest,
                                size = 54.dp,
                                strokeWidth = 5.dp,
                                showPercent = false,
                                centerContent = {
                                    Icon(
                                        painter = painterResource(provider.iconRes),
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(22.dp),
                                    )
                                },
                            )
                            Text(
                                allowance?.valueText(settings.quotaValueMode) ?: "—",
                                style = MaterialTheme.typography.titleMedium.scaleQuotaText(settings)
                                    .copy(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                provider.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                            allowance?.let {
                                Text(
                                    it.resetText(now, settings.quotaDateFormat),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
                if (rowItems.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PasteButton(enabled: Boolean, onPaste: (String) -> Unit) {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    TextButton(shapes = ButtonDefaults.shapes(), enabled = enabled, onClick = {
        scope.launch {
            val clip = clipboard.getClipEntry()?.clipData
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()?.trim()
            if (text.isNullOrEmpty() || text.any { it == '\n' || it == '\r' }) {
                android.widget.Toast.makeText(context, "Copy a single line of text first", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                onPaste(text)
            }
        }
    }) { Text("Paste") }
}
