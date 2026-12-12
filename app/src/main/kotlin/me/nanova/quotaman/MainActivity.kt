package me.nanova.quotaman

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.ThemeMode
import me.nanova.quotaman.ui.MonitorScreen
import me.nanova.quotaman.ui.MonitorViewModel
import me.nanova.quotaman.ui.theme.QuotaTheme
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

internal const val PROVIDER_EXTRA = "me.nanova.quotaman.provider"
private const val CUSTOM_TAB_SESSION = "android.support.customtabs.extra.SESSION"

class MainActivity : ComponentActivity() {
    private val providerRequests = Channel<Provider>(Channel.CONFLATED)
    private val openProvider = providerRequests.receiveAsFlow()
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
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
        enableEdgeToEdge()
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
                    openProvider = openProvider,
                    requestNotifications = ::requestNotifications,
                    pinWidget = pinWidget,
                    pinBurnWidget = if (widgetManager.isRequestPinAppWidgetSupported) {
                        { widgetManager.requestPinAppWidget(ComponentName(this, BurnWidgetReceiver::class.java), null, null) }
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
        Provider.entries.firstOrNull { it.name == name }?.let { providerRequests.trySend(it) }
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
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
        openLink(intent)
    }

    private fun openLink(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            android.widget.Toast.makeText(this, "No browser available", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}
