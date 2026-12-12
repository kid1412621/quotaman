package me.nanova.quotaman.domain

import java.time.Clock
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

class RefreshQuotas(private val repository: QuotaRepository, private val clock: Clock) {
    suspend operator fun invoke(force: Boolean = false, includeDemo: Boolean = true) {
        val state = repository.state.value
        if (state.demo && includeDemo && force) repository.refreshDemo()
        supervisorScope {
            state.accounts.forEach { (provider, account) ->
                if (account.status != AccountStatus.SIGN_IN_EXPIRED &&
                    (force || account.reading?.isStale(clock.instant(), state.settings.refreshIntervalMinutes) != false ||
                        account.status != AccountStatus.CONNECTED)
                ) {
                    launch { repository.refresh(provider) }
                }
            }
        }
    }
}
