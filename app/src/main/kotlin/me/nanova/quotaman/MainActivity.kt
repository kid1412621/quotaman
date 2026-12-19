package me.nanova.quotaman

import android.Manifest
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import me.nanova.quotaman.domain.BrowserApproval
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.ThemeMode
import me.nanova.quotaman.ui.AlertChannel
import me.nanova.quotaman.ui.MonitorScreen
import me.nanova.quotaman.ui.MonitorLink
import me.nanova.quotaman.ui.MonitorViewModel
import me.nanova.quotaman.ui.theme.QuotaTheme
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

internal const val PROVIDER_EXTRA = "me.nanova.quotaman.provider"
internal const val BURN_METRIC_EXTRA = "me.nanova.quotaman.burnMetric"
internal const val OVERALL_BURN = "overall"
private const val CUSTOM_TAB_SESSION = "android.support.customtabs.extra.SESSION"
private const val CUSTOM_TAB_HEIGHT = "androidx.browser.customtabs.extra.INITIAL_ACTIVITY_HEIGHT_PX"
private const val DEVICE_APPROVAL_REQUEST = 1042

class MainActivity : ComponentActivity() {
    private val linkRequests = Channel<MonitorLink>(Channel.CONFLATED)
    private val links = linkRequests.receiveAsFlow()
    private var pendingChannel: AlertChannel? = null
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val channel = pendingChannel
        pendingChannel = null
        if (granted && channel != null) {
            checkChannel(channel)
            lifecycleScope.launch { (application as QuotaApplication).alerts.update() }
        }
    }
    private val model by viewModels<MonitorViewModel> {
        val app = application as QuotaApplication
        viewModelFactory {
            initializer {
                MonitorViewModel(
                    app.repository,
                    app.refreshQuotas,
                    app::publish,
                    app.alerts::disconnect,
                    app::schedulePeriodicRefresh,
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingChannel = AlertChannel.entries.find { it.id == savedInstanceState?.getString("pendingChannel") }
        enableEdgeToEdge()
        // Keep observing while the browser covers this activity. Only the provider's
        // token response can complete sign-in, never an activity result or a URL.
        lifecycleScope.launch {
            model.deviceProgress.collect { progress ->
                if (progress !is BrowserApproval) finishActivity(DEVICE_APPROVAL_REQUEST)
            }
        }
        if (savedInstanceState == null) processLink(intent)
        val widgetManager = AppWidgetManager.getInstance(this)
        val pinWidget: (() -> Unit)? = if (widgetManager.isRequestPinAppWidgetSupported) {
            { widgetManager.requestPinAppWidget(ComponentName(this, QuotaWidgetReceiver::class.java), null, null) }
        } else null
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            val darkTheme = when (state.settings.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            QuotaTheme(darkTheme = darkTheme, dynamicColor = state.settings.dynamicColor) {
                MonitorScreen(
                    viewModel = model,
                    links = links,
                    requestNotifications = ::requestNotifications,
                    pinWidget = pinWidget,
                    pinBurnWidget = if (widgetManager.isRequestPinAppWidgetSupported) {
                        { widgetManager.requestPinAppWidget(ComponentName(this, BurnWidgetReceiver::class.java), null, null) }
                    } else null,
                    pinModelBurnWidget = if (widgetManager.isRequestPinAppWidgetSupported) {
                        { widgetManager.requestPinAppWidget(ComponentName(this, ModelBurnWidgetReceiver::class.java), null, null) }
                    } else null,
                    openUrl = ::openUrl,
                    appVersion = BuildConfig.VERSION_NAME,
                    openApprovalUrl = ::openApprovalUrl,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        processLink(intent)
    }

    private fun processLink(intent: Intent) {
        val name = intent.getStringExtra(PROVIDER_EXTRA) ?: return
        val metric = intent.getStringExtra(BURN_METRIC_EXTRA)
        val provider = Provider.entries.firstOrNull { it.name == name }
        val link = when {
            name == OVERALL_BURN -> MonitorLink.Burn(null, metric)
            provider == null -> return
            metric != null -> MonitorLink.Burn(provider, metric)
            else -> MonitorLink.Quota(provider)
        }
        linkRequests.trySend(link)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pendingChannel", pendingChannel?.id)
        super.onSaveInstanceState(outState)
    }

    private fun requestNotifications(channel: AlertChannel) {
        (application as QuotaApplication).alerts.ensureChannel(channel)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingChannel = channel
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            checkChannel(channel)
        }
    }

    private fun checkChannel(channel: AlertChannel) {
        val manager = getSystemService(NotificationManager::class.java)
        val action = when {
            !manager.areNotificationsEnabled() -> Settings.ACTION_APP_NOTIFICATION_SETTINGS
            channel.isBlocked(manager) -> Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
            else -> return
        }
        try {
            startActivity(Intent(action)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, channel.id))
        } catch (_: ActivityNotFoundException) {
            android.widget.Toast.makeText(this, "Android settings are unavailable", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun openUrl(url: String) {
        openLink(Intent(Intent.ACTION_VIEW, url.toUri()))
    }

    private fun openApprovalUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        // A null session requests a browser-owned Custom Tab without binding to the browser.
        // Browsers without Custom Tabs handle the same web link normally.
        intent.putExtras(Bundle().apply { putBinder(CUSTOM_TAB_SESSION, null) })
        val approval = model.deviceProgress.value as? BrowserApproval
        if (approval?.verificationUrl == url) {
            // Keep Quotaman visible on browsers that support partial Custom Tabs.
            intent.putExtra(CUSTOM_TAB_HEIGHT, window.decorView.height * 4 / 5)
            openLink(intent, forDeviceApproval = true)
        } else {
            openLink(intent)
        }
    }

    @Suppress("DEPRECATION") // finishActivity needs the same explicit request code.
    private fun openLink(intent: Intent, forDeviceApproval: Boolean = false) {
        try {
            if (forDeviceApproval) startActivityForResult(intent, DEVICE_APPROVAL_REQUEST)
            else startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            android.widget.Toast.makeText(this, "No browser available", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}
