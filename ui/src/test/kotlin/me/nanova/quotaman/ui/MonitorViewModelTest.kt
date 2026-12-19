package me.nanova.quotaman.ui

import java.io.IOException
import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.AlertPreferences
import me.nanova.quotaman.domain.AppSettings
import me.nanova.quotaman.domain.BrowserCallback
import me.nanova.quotaman.domain.BrowserConnectResult
import me.nanova.quotaman.domain.BrowserSignIn
import me.nanova.quotaman.domain.ConnectionMethod
import me.nanova.quotaman.domain.DeviceSignInProgress
import me.nanova.quotaman.domain.GrokBillingResult
import me.nanova.quotaman.domain.MonitorState
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.ProviderAccess
import me.nanova.quotaman.domain.ProviderOrderTarget
import me.nanova.quotaman.domain.QuotaRepository
import me.nanova.quotaman.domain.RefreshQuotas
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MonitorViewModelTest {
    @Before fun setMainDispatcher() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun resetMainDispatcher() { Dispatchers.resetMain() }

    @Test fun refreshFailureSurfacesAMessageAndStopsTheSpinner() {
        val model = model(onDataChanged = { throw IOException("publish") })
        model.refresh(force = true)
        assertEquals("Couldn’t refresh. Try again.", model.message.value)
        assertFalse(model.refreshing.value)
    }

    @Test fun browserStartupFailureSurfacesAConnectionError() {
        val model = model(startBrowser = { throw IOException("bind") })
        model.startBrowserSignIn(Provider.CLAUDE)
        assertEquals("Couldn’t start browser sign-in. Try again.", model.connectionError.value)
        assertFalse(model.connecting.value)
    }

    @Test fun unavailableBrowserSignInExplainsThatTheMethodIsUnavailable() {
        val model = model(startBrowser = { null })
        model.startBrowserSignIn(Provider.CLAUDE)
        assertEquals("This sign-in method is unavailable.", model.connectionError.value)
    }

    @Test fun cancellingBrowserStartupDoesNotReportAnError() {
        val model = model(startBrowser = { throw CancellationException() })
        model.startBrowserSignIn(Provider.CLAUDE)
        assertNull(model.connectionError.value)
        assertFalse(model.connecting.value)
    }

    @Test fun connectFailureSurfacesAConnectionError() {
        val model = model(connect = { _, _ -> throw IOException("down") })
        model.connect(Provider.CODEX, "token")
        assertEquals("Couldn’t finish connecting. Try again.", model.connectionError.value)
        assertFalse(model.connecting.value)
    }

    private fun model(
        onDataChanged: suspend () -> Unit = {},
        startBrowser: suspend (Provider) -> BrowserSignIn? = { null },
        connect: suspend (Provider, String) -> AccountStatus = { _, _ -> AccountStatus.CONNECTED },
    ): MonitorViewModel {
        val repository = object : QuotaRepository {
            override val state = MutableStateFlow(MonitorState(false, emptyMap(), emptyMap(), emptySet(), emptyMap()))
            override val access = emptyMap<Provider, ProviderAccess>()
            override suspend fun setDemo(enabled: Boolean) = Unit
            override suspend fun refreshDemo() = Unit
            override suspend fun connect(provider: Provider, credential: String) = connect(provider, credential)
            override suspend fun connectWithDeviceCode(provider: Provider, onProgress: (DeviceSignInProgress) -> Unit) =
                BrowserConnectResult.Failure.UNAVAILABLE
            override suspend fun connectWithWebSession(provider: Provider, sessionCookie: String, pageUrl: String) =
                AccountStatus.CONNECTED
            override fun invalidateBrowserSignIns() = 0L
            override suspend fun startBrowserSignIn(provider: Provider) = startBrowser(provider)
            override suspend fun awaitBrowserCallback(provider: Provider) = BrowserCallback.Closed
            override suspend fun finishBrowserSignIn(provider: Provider, callback: String, method: ConnectionMethod) =
                BrowserConnectResult.Failure.UNAVAILABLE
            override suspend fun cancelBrowserSignIn(startedBefore: Long) = Unit
            override suspend fun refresh(provider: Provider) = Unit
            override suspend fun markRefreshFailed(provider: Provider) = Unit
            override suspend fun connectGrokDashboard(onProgress: (DeviceSignInProgress) -> Unit) =
                BrowserConnectResult.Failure.UNAVAILABLE
            override suspend fun linkGrokBilling(onProgress: (DeviceSignInProgress) -> Unit) = GrokBillingResult.UNAVAILABLE
            override suspend fun unlinkGrokBilling() = Unit
            override suspend fun disconnect(provider: Provider) = Unit
            override suspend fun setWidgetProvider(provider: Provider, visible: Boolean) = Unit
            override suspend fun setPreviewWindows(provider: Provider, widget: Boolean, windowIds: Set<String>) = Unit
            override suspend fun moveProvider(target: ProviderOrderTarget, provider: Provider, earlier: Boolean) = Unit
            override suspend fun setProviderOrder(target: ProviderOrderTarget, order: List<Provider>) = Unit
            override suspend fun setAlerts(provider: Provider, alerts: AlertPreferences) = Unit
            override suspend fun updateSettings(settings: AppSettings) = Unit
        }
        return MonitorViewModel(repository, RefreshQuotas(repository, Clock.systemUTC()), onDataChanged, {})
    }
}
