package me.nanova.quotaman.domain

import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

class RefreshQuotas(private val repository: QuotaRepository, private val clock: Clock) {
    suspend operator fun invoke(force: Boolean = false, includeDemo: Boolean = true) {
        val state = repository.state.value
        if (state.demo && includeDemo && force) repository.refreshDemo()
        supervisorScope {
            state.accounts.forEach { (provider, account) ->
                // A manual refresh can retry a false sign-in expiry. Periodic refresh leaves it alone.
                val due = (force || account.status != AccountStatus.SIGN_IN_EXPIRED) &&
                    (force || account.reading?.isStale(clock.instant(), state.settings.refreshIntervalMinutes) != false ||
                        account.status != AccountStatus.CONNECTED)
                if (due) {
                    launch {
                        try {
                            repository.refresh(provider)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // One provider must not cancel the others or skip publishing.
                            // Cancellation still propagates; any other failure is recorded.
                            try {
                                repository.markRefreshFailed(provider)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            }
        }
    }
}
