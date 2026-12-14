package me.nanova.quotaman

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import kotlinx.coroutines.runBlocking
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.providerBurn
import java.time.LocalDate

// Opt in with -PliveGrokTest and pass -e liveGrok true to am instrument.
// Uses the app's existing connection. Report counts only, never user data.
class GrokLiveTest : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        if (arguments?.getString("liveGrok") == "true") start()
        else finish(Activity.RESULT_CANCELED, Bundle())
    }

    override fun onStart() {
        val report = Bundle()
        try {
            val app = targetContext.applicationContext as QuotaApplication
            val repository = app.repository
            val provider = Provider.GROK
            val initial = repository.state.value
            check(!initial.demo && provider in initial.accounts) { "A live Grok connection is required" }
            val previous = initial.reading(provider)?.fetchedAt
            runBlocking { repository.refresh(provider) }
            val state = repository.state.value
            val account = state.accounts.getValue(provider)
            report.putString("status", account.status.name)
            check(!state.demo && account.status == AccountStatus.CONNECTED)
            val reading = requireNotNull(state.reading(provider))
            check(previous == null || reading.fetchedAt > previous)
            report.putInt("savedPeriods", reading.billingHistory.size)
            report.putInt("observedPeriods", reading.billingHistory.count { it.observedOn != null })
            report.putInt("pastReports", reading.billingHistory.count { it.observedOn == null })
            check(reading.billingHistory.distinctBy { it.start to it.endExclusive }.size == reading.billingHistory.size)
            val today = LocalDate.now()
            val charts = state.providerBurn(provider, today.minusDays(90), today)
            for (chart in charts) {
                report.putInt(if (chart.unit == "%") "quotaDays" else "tokenDays", chart.values.count { it != null })
            }
            report.putBoolean("dashboard", repository.access.getValue(provider).url == "https://grok.com/dashboard/usage")
            check(report.getBoolean("dashboard"))
            check(charts.any { it.values.any { value -> value != null } } || reading.billingHistory.isNotEmpty())
            finish(Activity.RESULT_OK, report)
        } catch (failure: Exception) {
            report.putString("failure", failure.javaClass.simpleName)
            finish(Activity.RESULT_CANCELED, report)
        }
    }
}
