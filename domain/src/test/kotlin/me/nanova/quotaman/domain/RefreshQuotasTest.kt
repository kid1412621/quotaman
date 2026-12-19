package me.nanova.quotaman.domain

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshQuotasTest {
    private val now = Instant.parse("2026-12-17T00:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    @Test fun oneProviderFailureDoesNotStopTheOthers() = runBlocking {
        val refreshed = mutableListOf<Provider>()
        val repository = repository(mapOf(
            Provider.GROK to Account(AccountStatus.CONNECTED),
            Provider.CODEX to Account(AccountStatus.REFRESH_FAILED),
        )) { provider ->
            if (provider == Provider.GROK) error("refresh crashed")
            refreshed += provider
        }
        RefreshQuotas(repository, clock).invoke(force = true)
        assertEquals(listOf(Provider.CODEX), refreshed)
        assertEquals(AccountStatus.REFRESH_FAILED, repository.state.value.accounts.getValue(Provider.GROK).status)
        assertTrue(repository.state.value.allowanceIsStale(Provider.GROK, now))
    }

    @Test fun cancellationIsNotStoredAsRefreshFailure() = runBlocking {
        val repository = repository(mapOf(
            Provider.GROK to Account(AccountStatus.CONNECTED, Reading(emptyList(), now)),
        )) { throw CancellationException("stopped") }
        RefreshQuotas(repository, clock).invoke(force = true)
        assertEquals(AccountStatus.CONNECTED, repository.state.value.accounts.getValue(Provider.GROK).status)
    }

    @Test fun automaticRefreshSkipsExpiredSignIn() = runBlocking {
        val refreshed = mutableListOf<Provider>()
        val repository = repository(mapOf(
            Provider.CODEX to Account(AccountStatus.SIGN_IN_EXPIRED, Reading(emptyList(), now.minusSeconds(7200))),
            Provider.GROK to Account(AccountStatus.REFRESH_FAILED),
        )) { refreshed += it }
        RefreshQuotas(repository, clock).invoke(force = false)
        assertEquals(listOf(Provider.GROK), refreshed)
    }

    @Test fun manualRefreshRetriesExpiredSignIn() = runBlocking {
        val refreshed = mutableListOf<Provider>()
        val repository = repository(mapOf(
            Provider.CODEX to Account(AccountStatus.SIGN_IN_EXPIRED, Reading(emptyList(), now)),
        )) { refreshed += it }
        RefreshQuotas(repository, clock).invoke(force = false)
        assertTrue(refreshed.isEmpty())
        RefreshQuotas(repository, clock).invoke(force = true)
        assertEquals(listOf(Provider.CODEX), refreshed)
        assertFalse(refreshed.isEmpty())
    }

    private fun repository(
        accounts: Map<Provider, Account>,
        onRefresh: suspend (Provider) -> Unit,
    ) = object : QuotaRepository {
        override val state = MutableStateFlow(MonitorState(false, emptyMap(), accounts, emptySet(), emptyMap()))
        override val access = emptyMap<Provider, ProviderAccess>()
        override suspend fun setDemo(enabled: Boolean) = Unit
        override suspend fun refreshDemo() = Unit
        override suspend fun connect(provider: Provider, credential: String) = AccountStatus.CONNECTED
        override suspend fun connectWithDeviceCode(
            provider: Provider, onProgress: (DeviceSignInProgress) -> Unit,
        ) = BrowserConnectResult.Failure.UNAVAILABLE
        override suspend fun connectWithWebSession(provider: Provider, sessionCookie: String, pageUrl: String) =
            AccountStatus.CONNECTED
        override fun invalidateBrowserSignIns() = 0L
        override suspend fun startBrowserSignIn(provider: Provider): BrowserSignIn? = null
        override suspend fun awaitBrowserCallback(provider: Provider) = BrowserCallback.Closed
        override suspend fun finishBrowserSignIn(provider: Provider, callback: String, method: ConnectionMethod) =
            BrowserConnectResult.Failure.UNAVAILABLE
        override suspend fun cancelBrowserSignIn(startedBefore: Long) = Unit
        override suspend fun refresh(provider: Provider) = onRefresh(provider)
        override suspend fun markRefreshFailed(provider: Provider) {
            val current = state.value
            val account = current.accounts[provider] ?: return
            state.value = current.copy(
                accounts = current.accounts + (provider to account.copy(status = AccountStatus.REFRESH_FAILED)),
            )
        }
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
}
