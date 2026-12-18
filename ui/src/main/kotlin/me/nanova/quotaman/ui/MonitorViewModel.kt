package me.nanova.quotaman.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.AlertPreferences
import me.nanova.quotaman.domain.AppSettings
import me.nanova.quotaman.domain.DeviceSignInProgress
import me.nanova.quotaman.domain.BrowserCallback
import me.nanova.quotaman.domain.BrowserConnectResult
import me.nanova.quotaman.domain.BrowserSignIn
import me.nanova.quotaman.domain.ConnectionMethod
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.GrokImportResult
import me.nanova.quotaman.domain.ProviderOrderTarget
import me.nanova.quotaman.domain.QuotaRepository
import me.nanova.quotaman.domain.RefreshQuotas
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class MonitorViewModel(
    private val repository: QuotaRepository,
    private val refreshQuotas: RefreshQuotas,
    private val onDataChanged: suspend () -> Unit,
    private val onDisconnected: suspend (Provider) -> Unit,
    private val onRefreshIntervalChanged: (Int) -> Unit = {},
) : ViewModel() {
    val state = repository.state
    val access = repository.access
    private val mutableRefreshing = MutableStateFlow(false)
    val refreshing = mutableRefreshing.asStateFlow()
    private val mutableConnecting = MutableStateFlow(false)
    val connecting = mutableConnecting.asStateFlow()
    private val mutableConnectionError = MutableStateFlow<String?>(null)
    val connectionError = mutableConnectionError.asStateFlow()
    private val mutableDeviceProgress = MutableStateFlow<DeviceSignInProgress?>(null)
    val deviceProgress = mutableDeviceProgress.asStateFlow()
    private val mutableBrowserSignIn = MutableStateFlow<BrowserSignIn?>(null)
    val browserSignIn = mutableBrowserSignIn.asStateFlow()
    private val mutableConnectedProvider = MutableStateFlow<Provider?>(null)
    val connectedProvider = mutableConnectedProvider.asStateFlow()
    private var connectionJob: Job? = null
    private val mutableMessage = MutableStateFlow<String?>(null)
    val message = mutableMessage.asStateFlow()

    fun refresh(force: Boolean = false) {
        if (!mutableRefreshing.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                refreshQuotas(force)
                onDataChanged()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableMessage.value = "Couldn’t refresh. Try again."
            } finally {
                mutableRefreshing.value = false
            }
        }
    }

    fun setDemo(enabled: Boolean) = change { repository.setDemo(enabled) }

    private val mutableGrokReview = MutableStateFlow<GrokImportResult.Review?>(null)
    val grokReview = mutableGrokReview.asStateFlow()

    fun dismissGrokReview() { mutableGrokReview.value = null }

    fun importGrokHistory(uri: String, onImported: (LocalDate) -> Unit) {
        dismissGrokReview()
        handleGrokImport(onImported) { repository.importGrokHistory(uri) }
    }

    fun confirmGrokImport(rememberLink: Boolean, onImported: (LocalDate) -> Unit) {
        val review = mutableGrokReview.value ?: return
        if (mutableGrokReview.compareAndSet(review, null)) handleGrokImport(onImported) { review.confirm(rememberLink) }
    }

    fun forgetGrokCsvLink() {
        dismissGrokReview()
        change {
            repository.forgetGrokCsvLink()
            mutableMessage.value = "Forgot the CSV account link. Saved usage is unchanged."
        }
    }

    private fun handleGrokImport(onImported: (LocalDate) -> Unit, action: suspend () -> GrokImportResult) {
        viewModelScope.launch {
            try {
                mutableMessage.value = when (val result = action()) {
                    is GrokImportResult.Review -> {
                        mutableGrokReview.value = result
                        return@launch
                    }
                    is GrokImportResult.Imported -> {
                        onImported(result.latest)
                        val changed = result.days - result.unchanged
                        if (changed > 0) onDataChanged()
                        when {
                            changed == 0 -> "Already imported. All daily token totals match."
                            result.unchanged > 0 -> "Updated ${changed} ${if (changed == 1) "day" else "days"}. ${result.unchanged} unchanged."
                            else -> "Imported Grok Build and Cursor tokens for ${result.days} ${if (result.days == 1) "day" else "days"}."
                        }
                    }
                    GrokImportResult.AccountMismatch -> "Couldn’t identify one matching user. Choose a personal Grok CSV."
                    GrokImportResult.NoMatchingRows -> "No Grok Build or Cursor tokens in this account’s last 91 days."
                    GrokImportResult.InvalidFile -> "Couldn’t read the file. Choose an xAI usage CSV."
                    GrokImportResult.AccountUnavailable -> "Check your personal Grok connection in Accounts and try again."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableMessage.value = "Couldn’t save Grok usage. Try importing again."
            }
        }
    }

    fun connect(provider: Provider, credential: String) = connectUsing(provider) {
        BrowserConnectResult.Completed(repository.connect(provider, credential))
    }

    fun connectWithDeviceCode(provider: Provider) = connectUsing(provider) {
        repository.connectWithDeviceCode(provider) { mutableDeviceProgress.value = it }
    }

    fun connectWithWebSession(provider: Provider, sessionCookie: String, pageUrl: String) = connectUsing(provider) {
        BrowserConnectResult.Completed(repository.connectWithWebSession(provider, sessionCookie, pageUrl))
    }

    fun startBrowserSignIn(
        provider: Provider,
        method: ConnectionMethod = ConnectionMethod.BROWSER_OAUTH,
    ) {
        if (!mutableConnecting.compareAndSet(false, true)) return
        clearConnectionFeedback()
        connectionJob = viewModelScope.launch {
            val started = try {
                repository.startBrowserSignIn(provider)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableConnectionError.value = "Couldn’t start browser sign-in. Try again."
                null
            } finally {
                mutableConnecting.value = false
            }
            if (!isActive || started == null) {
                if (isActive && started == null && mutableConnectionError.value == null) {
                    mutableConnectionError.value = "This sign-in method is unavailable."
                }
                return@launch
            }
            mutableBrowserSignIn.value = started
            when (val callback = repository.awaitBrowserCallback(provider)) {
                is BrowserCallback.Ready -> finishBrowserSignIn(provider, callback.callback, method)
                BrowserCallback.TimedOut ->
                    mutableConnectionError.value = "That sign-in code expired. Start again to get a new one."
                BrowserCallback.Closed -> if (isActive) {
                    mutableConnectionError.value = "The browser sign-in closed before it finished. Try again."
                }
            }
        }
    }

    fun finishBrowserSignIn(
        provider: Provider,
        callback: String,
        method: ConnectionMethod = ConnectionMethod.BROWSER_OAUTH,
    ) = connectUsing(provider) {
        repository.finishBrowserSignIn(provider, callback, method)
    }

    private fun connectUsing(provider: Provider, authorize: suspend () -> BrowserConnectResult) {
        if (!mutableConnecting.compareAndSet(false, true)) return
        clearConnectionFeedback()
        connectionJob = viewModelScope.launch {
            try {
                val result = authorize()
                if (result == BrowserConnectResult.Completed(AccountStatus.CONNECTED)) {
                    repository.setDemo(false)
                    mutableBrowserSignIn.value = null
                    mutableConnectedProvider.value = provider
                    onDataChanged()
                } else {
                    val reason = when (result) {
                        BrowserConnectResult.Failure.DECLINED -> "Sign-in was not accepted. Try again."
                        BrowserConnectResult.Failure.EXPIRED -> "That sign-in code expired. Start again to get a new one."
                        BrowserConnectResult.Failure.UNAVAILABLE -> "This sign-in method is unavailable."
                        BrowserConnectResult.Failure.NETWORK -> "Could not reach the provider. Check your connection and try again."
                        is BrowserConnectResult.Completed -> when (result.status) {
                            AccountStatus.SIGN_IN_EXPIRED -> "${provider.label} did not accept the credential."
                            AccountStatus.BILLING_ACCESS_UNAVAILABLE ->
                                "GitHub could not provide the personal billing report. Check Account permissions → Plan → Read-only and confirm you pay for Copilot personally."
                            AccountStatus.METRICS_UNAVAILABLE -> if (provider == Provider.COPILOT)
                                "Could not read Copilot usage from GitHub’s response. Check your personal billing report on GitHub."
                            else
                                "${provider.label} returned no usage metrics. Check your account and the granted permissions."
                            else -> "Could not finish connecting. Try again."
                        }
                    }
                    mutableConnectionError.value = when (mutableDeviceProgress.value) {
                        DeviceSignInProgress.CheckingQuota -> "Device approved. $reason"
                        null -> reason
                        else -> "No credential received. $reason"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableConnectionError.value = "Couldn’t finish connecting. Try again."
            } finally {
                mutableDeviceProgress.value = null
                mutableConnecting.value = false
            }
        }
    }

    fun disconnect(provider: Provider) = change {
        repository.disconnect(provider)
        onDisconnected(provider)
    }

    fun setWidgetProvider(provider: Provider, visible: Boolean) = change {
        repository.setWidgetProvider(provider, visible)
    }

    fun setPreviewWindows(provider: Provider, widget: Boolean, windowIds: Set<String>) = change {
        repository.setPreviewWindows(provider, widget, windowIds)
    }

    fun moveProvider(target: ProviderOrderTarget, provider: Provider, earlier: Boolean) = change {
        repository.moveProvider(target, provider, earlier)
    }

    fun setProviderOrder(target: ProviderOrderTarget, order: List<Provider>) = change {
        repository.setProviderOrder(target, order)
    }

    fun setAlerts(provider: Provider, alerts: AlertPreferences) = change {
        repository.setAlerts(provider, alerts)
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) = change {
        val previous = state.value.settings
        val settings = transform(previous)
        repository.updateSettings(settings)
        if (settings.refreshIntervalMinutes != previous.refreshIntervalMinutes) {
            onRefreshIntervalChanged(settings.refreshIntervalMinutes)
        }
    }

    fun clearMessage() { mutableMessage.value = null }

    fun clearConnectionFeedback() {
        mutableConnectionError.value = null
        mutableConnectedProvider.value = null
    }

    fun cancelConnection() {
        val fence = repository.invalidateBrowserSignIns()
        connectionJob?.cancel()
        mutableBrowserSignIn.value = null
        clearConnectionFeedback()
        viewModelScope.launch { repository.cancelBrowserSignIn(fence) }
    }

    private fun change(action: suspend () -> Unit) = viewModelScope.launch {
        try {
            action()
            onDataChanged()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            mutableMessage.value = "Could not save the change. Try again."
        }
    }
}
