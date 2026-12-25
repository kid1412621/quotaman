package me.nanova.quotaman.domain

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshCacheTest {
    @Test fun failuresKeepTheLastSampleUntilRecovery() {
        val reading = Reading(listOf(Allowance("session", "Session", "%", remainingPercent = 75.0)), Instant.EPOCH)
        val original = Account(AccountStatus.CONNECTED, reading)
        val failed = original.refreshFailed().refreshFailed().refreshFailed().refreshFailed()
        assertTrue(failed.updatesDelayed)
        assertEquals(reading, failed.reading)
        assertFalse(failed.refreshFailed(AccountStatus.SIGN_IN_EXPIRED).showingCache)
        val next = reading.copy(fetchedAt = Instant.EPOCH.plusSeconds(60))
        val recovered = failed.refreshed(next, java.time.ZoneOffset.UTC)
        assertEquals(next, recovered.reading)
        assertEquals(0, recovered.consecutiveFailures)
        assertFalse(recovered.refreshFailed().updatesDelayed)
    }

    @Test fun networkFailureKeepsAnAccessDenialUntilASuccessfulRefresh() {
        val reading = Reading(listOf(Allowance("session", "Session", "%", remainingPercent = 75.0)), Instant.EPOCH)
        val denied = Account(AccountStatus.SIGN_IN_EXPIRED, reading).refreshFailed()
        assertEquals(AccountStatus.SIGN_IN_EXPIRED, denied.status)
        assertFalse(denied.showingCache)
        val state = MonitorState(false, emptyMap(), mapOf(Provider.GROK to denied), emptySet(), emptyMap())
        assertEquals(QuotaStatus.UNKNOWN, state.quotaStatus(Provider.GROK, Instant.EPOCH))
        val billing = Account(AccountStatus.BILLING_ACCESS_UNAVAILABLE, reading)
            .refreshFailed(AccountStatus.METRICS_UNAVAILABLE)
        assertEquals(AccountStatus.BILLING_ACCESS_UNAVAILABLE, billing.status)
        assertFalse(billing.showingCache)
        val recovered = denied.refreshed(reading.copy(fetchedAt = Instant.EPOCH.plusSeconds(60)), java.time.ZoneOffset.UTC)
        assertEquals(AccountStatus.CONNECTED, recovered.status)
        assertEquals(reading.copy(fetchedAt = Instant.EPOCH.plusSeconds(60)), recovered.reading)
        assertEquals(0, recovered.consecutiveFailures)
        assertTrue(recovered.refreshFailed().showingCache)
    }
}

class GeminiAccountTest {
    private val gemini = WebSignIn(
        startUrl = "https://gemini.google.com/usage",
        cookieUrl = "https://gemini.google.com/usage",
        finishHost = "gemini.google.com",
        requiredCookiePrefix = "__Secure-1PSID",
        acceptedCookiePrefixes = listOf("__Secure-1PSID"),
    )

    @Test fun remembersTheGoogleAccountChosenDuringSignIn() {
        assertEquals("0", gemini.geminiAccountIndex("https://gemini.google.com/app"))
        assertEquals("0", gemini.geminiAccountIndex("https://gemini.google.com/u/0/usage"))
        assertEquals("2", gemini.geminiAccountIndex("https://gemini.google.com/u/2/app"))
        assertNull(gemini.geminiAccountIndex("https://accounts.google.com/"))
    }
}

class ReadingTest {
    private val now = Instant.parse("2026-12-07T04:00:00Z")

    @Test fun quotaAndBurnFollowTheSameAccountOrderEvenWithoutAReading() {
        val sample = Reading(emptyList(), now)
        val order = listOf(Provider.GROK, Provider.GEMINI, Provider.CODEX)
        val state = MonitorState(false, mapOf(Provider.GEMINI to sample), mapOf(
            Provider.CODEX to Account(AccountStatus.CONNECTED, sample),
            Provider.GROK to Account(AccountStatus.REFRESH_FAILED),
        ), emptySet(), emptyMap(), appOrder = order)
        assertEquals(listOf(Provider.GROK, Provider.CODEX), state.monitoredProviders)
        assertEquals(listOf(Provider.GEMINI), state.copy(demo = true).monitoredProviders)
        assertTrue(state.copy(accounts = emptyMap()).monitoredProviders.isEmpty())
    }

    @Test fun hiddenLimitsStillDetermineReadinessAndStaleAccountsAreUnknown() {
        val provider = Provider.CODEX
        val reading = Reading(listOf(
            Allowance("session", "Session", "%", remainingPercent = 75.0),
            Allowance("weekly", "Weekly", "%", remainingPercent = 25.0),
        ), now)
        val account = Account(AccountStatus.CONNECTED, reading)
        val state = MonitorState(false, emptyMap(), mapOf(provider to account), emptySet(), emptyMap(),
            appWindows = mapOf(provider to setOf("session")), settings = AppSettings(lowQuotaThresholdPercent = 30))
        assertEquals(QuotaStatus.AVAILABLE, state.previews(provider).single().quotaStatus)
        assertEquals(QuotaStatus.LOW, state.quotaStatus(provider, now))
        assertEquals(QuotaStatus.UNKNOWN, state.quotaStatus(provider, now.plusSeconds(1800)))
        val expired = state.copy(accounts = mapOf(provider to account.copy(status = AccountStatus.SIGN_IN_EXPIRED)))
        assertEquals(QuotaStatus.UNKNOWN, expired.quotaStatus(provider, now))
        assertFalse(state.allowanceIsStale(provider, now))
        assertTrue(state.allowanceIsStale(provider, now.plusSeconds(1800)))
        assertTrue(expired.allowanceIsStale(provider, now))
        val cached = state.copy(accounts = mapOf(provider to account.refreshFailed()))
        assertEquals(QuotaStatus.LOW, cached.quotaStatus(provider, now))
        assertFalse(cached.allowanceIsStale(provider, now))
        assertEquals(QuotaStatus.UNKNOWN, cached.quotaStatus(provider, now.plusSeconds(1800)))
        assertTrue(cached.allowanceIsStale(provider, now.plusSeconds(1800)))
        assertFalse(state.copy(demo = true).allowanceIsStale(provider, now.plusSeconds(1800)))
    }

    @Test fun lowQuotaRecoveryMatchesEveryWindowKey() {
        val prefix = lowQuotaNotificationPrefix(Provider.CODEX, "session")
        val keys = setOf("${prefix}unknown", "${prefix}1700000000000", "CODEX/low/weekly/1", "CODEX/reset/session/1")
        assertEquals(setOf("${prefix}unknown", "${prefix}1700000000000"), keys.filter { it.startsWith(prefix) }.toSet())
    }

    @Test fun previewDefaultsToFiveHoursAndHonorsSelection() {
        val weekly = Allowance("weekly", "Weekly", "%", remainingPercent = 10.0)
        val short = Allowance("short", "5-hour window", "%", remainingPercent = 80.0)
        val reading = Reading(listOf(weekly, short), now)
        assertEquals(listOf(weekly, short), reading.previews(null))
        assertEquals(listOf(weekly), reading.previews(setOf("weekly")))
        assertEquals(listOf(weekly, short), reading.previews(setOf("weekly", "short")))
        assertEquals(listOf(weekly), reading.previews(setOf("missing")))
        assertEquals(listOf(weekly), Reading(listOf(weekly), now).previews(null))
    }

    @Test fun appAndWidgetSelectionsAreIndependent() {
        val short = Allowance("short", "5-hour window", "%")
        val weekly = Allowance("weekly", "Weekly", "%")
        val state = MonitorState(true, mapOf(Provider.CODEX to Reading(listOf(short, weekly), now)), emptyMap(), emptySet(), emptyMap(),
            appWindows = mapOf(Provider.CODEX to setOf("weekly")), widgetWindows = mapOf(Provider.CODEX to setOf("short", "weekly")))
        assertEquals(listOf(weekly), state.previews(Provider.CODEX))
        assertEquals(listOf(short, weekly), state.previews(Provider.CODEX, widget = true))
    }

    @Test fun restoresProviderOrderAndAppendsMissingProviders() {
        assertEquals(Provider.entries, parseProviderOrder(null))
        assertEquals(
            listOf(Provider.GROK, Provider.COPILOT, Provider.CODEX, Provider.CLAUDE, Provider.GEMINI, Provider.ANTIGRAVITY),
            parseProviderOrder("GROK,unknown,COPILOT,GROK"),
        )
    }

    @Test fun movesProviderOnePositionAndKeepsOrderAtBoundaries() {
        val moved = Provider.entries.moveProvider(Provider.CLAUDE, earlier = true)
        assertEquals(listOf(Provider.CLAUDE, Provider.CODEX), moved.take(2))
        assertEquals(moved, moved.moveProvider(Provider.CLAUDE, earlier = true))
        assertEquals(Provider.entries, moved.moveProvider(Provider.CLAUDE, earlier = false))
    }

    @Test fun selectsTheTightestIncludedWindowAcrossUnits() {
        val weekly = Allowance("weekly", "Weekly", "%", remainingPercent = 84.0)
        val session = Allowance("session", "Session", "credits", used = 90.0, capacity = 100.0)
        val paid = Allowance("paid", "Additional usage", "credits", remaining = 0.0, kind = UsageKind.ADDITIONAL)
        val missing = Allowance("missing", "Model", "%")
        val reading = Reading(listOf(weekly, session, paid, missing), now)

        assertEquals(session, reading.primary)
        assertEquals(QuotaStatus.LOW, session.quotaStatus)
    }

    @Test fun distinguishesExhaustionFromAnUnknownBalance() {
        val reported = Allowance("plan", "Plan", "credits", remaining = 0.0)
        val usageOnly = Allowance("used", "Billed", "credits", used = 0.0, kind = UsageKind.ADDITIONAL)

        assertEquals(QuotaStatus.EXHAUSTED, reported.quotaStatus)
        assertEquals(QuotaStatus.UNKNOWN, usageOnly.quotaStatus)
        assertNull(usageOnly.fractionLeft)
    }

    @Test fun marksReadingsStaleAtResetOrAfterThirtyMinutes() {
        val reading = Reading(listOf(Allowance("session", "Session", "%", resetsAt = now.plusSeconds(60))), now)
        assertFalse(reading.isStale(now.plusSeconds(59)))
        assertTrue(reading.isStale(now.plusSeconds(60)))
        assertTrue(Reading(emptyList(), now).isStale(now.plusSeconds(1800)))
    }

    @Test fun alertsForFreshLowQuotaWithoutAFutureReset() {
        val missing = Allowance("missing", "Session", "%", remainingPercent = 15.0)
        val past = Allowance("past", "Weekly", "%", remainingPercent = 0.0, resetsAt = now.minusSeconds(60))
        val paid = Allowance("paid", "Paid", "%", remainingPercent = 0.0, kind = UsageKind.ADDITIONAL)
        val reading = Reading(listOf(missing, past, paid), now)

        assertEquals(listOf(missing, past), reading.lowQuotaAlertAllowances(now))
        assertTrue(reading.lowQuotaAlertAllowances(now.plusSeconds(1800)).isEmpty())
    }

    @Test fun staleCacheAndPassedResetExpireLowQuotaAlerts() {
        val reset = now.plusSeconds(60)
        val low = Allowance("session", "Session", "%", remainingPercent = 10.0, resetsAt = reset)
        val reading = Reading(listOf(low), now)
        assertEquals(listOf(low), reading.lowQuotaAlertAllowances(now))
        assertTrue(reading.expiredLowQuotaAllowances(now).isEmpty())
        assertTrue(reading.lowQuotaAlertAllowances(reset).isEmpty())
        assertEquals(listOf(low), reading.expiredLowQuotaAllowances(reset))
        assertEquals(listOf(low), reading.expiredLowQuotaAllowances(now.plusSeconds(1800)))
        assertTrue(reading.lowQuotaAlertAllowances(now.plusSeconds(1800)).isEmpty())
    }

    @Test fun offlineExpirationKeepsDedupUntilQuotaRecovers() {
        val reset = now.plusSeconds(3600)
        val low = Allowance("session", "Session", "%", remainingPercent = 10.0, resetsAt = reset)
        val reading = Reading(listOf(low), now)
        assertEquals(30 * 60 * 1000L, reading.lowQuotaTimeoutMillis(now, 30, reset))
        val soon = now.plusSeconds(60)
        assertEquals(60_000L, reading.lowQuotaTimeoutMillis(now, 30, soon))
        assertEquals(30 * 60 * 1000L, reading.lowQuotaTimeoutMillis(now, 30, now.minusSeconds(60)))

        val offline = now.plusSeconds(1800)
        assertFalse(reading.forgetLowQuotaDedup(low, offline))
        val posted = mutableSetOf("session/${reset.toEpochMilli()}")
        fun shouldPost(current: Reading, at: Instant): Boolean {
            val allowance = current.allowances.single()
            if (current.forgetLowQuotaDedup(allowance, at)) posted.clear()
            if (allowance !in current.lowQuotaAlertAllowances(at)) return false
            val key = "session/${allowance.resetsAt?.toEpochMilli()}"
            if (key in posted) return false
            posted += key
            return true
        }
        assertFalse(shouldPost(reading, offline))
        val reconnected = reading.copy(fetchedAt = offline)
        assertFalse(shouldPost(reconnected, offline))
        val recovered = Reading(listOf(low.copy(remainingPercent = 80.0)), offline)
        assertTrue(recovered.forgetLowQuotaDedup(recovered.allowances.single(), offline))
        assertFalse(shouldPost(recovered, offline))
        assertTrue(shouldPost(Reading(listOf(low), offline.plusSeconds(60)), offline.plusSeconds(60)))
    }

    @Test fun aFreshReadingUpdatesAVisibleAlertAndExtendsItsDeadline() {
        val reset = now.plusSeconds(7200)
        val first = Reading(listOf(Allowance("session", "Session", "%", remainingPercent = 10.0, resetsAt = reset)), now)
        val later = now.plusSeconds(20 * 60)
        val fresh = Reading(listOf(Allowance("session", "Session", "%", remainingPercent = 0.0, resetsAt = reset)), later)
        assertEquals(LowQuotaNotice.POST, lowQuotaNotice(recorded = false, visible = false))
        assertEquals(LowQuotaNotice.UPDATE, lowQuotaNotice(recorded = true, visible = true))
        assertEquals(LowQuotaNotice.SUPPRESS, lowQuotaNotice(recorded = true, visible = false))
        assertEquals(LowQuotaNotice.SUPPRESS, lowQuotaNotice(recorded = true, visible = true, renew = false))
        assertEquals(LowQuotaNotice.POST, lowQuotaNotice(recorded = false, visible = false, renew = false))
        assertEquals(listOf("session"), fresh.lowQuotaAlertAllowances(later).map { it.id })
        assertEquals(0.0, fresh.lowQuotaAlertAllowances(later).single().remainingPercent)
        val renewed = fresh.lowQuotaTimeoutMillis(later, 30, reset)
        assertEquals(30 * 60 * 1000L, renewed)
        assertTrue(later.plusMillis(renewed).isAfter(now.plusSeconds(30 * 60)))
        assertEquals(30 * 60 * 1000L, first.lowQuotaTimeoutMillis(now, 30, reset))
    }

    @Test fun doesNotAlertAfterResetUsingAPreResetReading() {
        val reset = now.plusSeconds(60)
        val low = Allowance("session", "Session", "%", remainingPercent = 15.0, resetsAt = reset)
        val reading = Reading(listOf(low), now)

        assertEquals(listOf(low), reading.lowQuotaAlertAllowances(now))
        assertTrue(reading.lowQuotaAlertAllowances(reset).isEmpty())
    }

    @Test fun calculatesUsedFractionOnlyWhenTheAllowanceIsKnown() {
        val percent = Allowance("session", "Session", "%", remainingPercent = 72.0)
        val credits = Allowance("month", "Monthly", "credits", used = 245.0, capacity = 300.0)

        assertEquals(0.28, percent.fractionUsed!!, 0.000001)
        assertEquals(245.0 / 300, credits.fractionUsed!!, 0.000001)
        assertEquals(1.0, percent.copy(remainingPercent = 0.0).fractionUsed!!, 0.0)
        assertEquals(0.0, percent.copy(remainingPercent = 100.0).fractionUsed!!, 0.0)
        assertNull(credits.copy(capacity = null).fractionUsed)
    }

    @Test fun respectsCustomLowQuotaThresholdAndRefreshInterval() {
        val allowance = Allowance("session", "Session", "%", remainingPercent = 25.0)
        assertEquals(QuotaStatus.AVAILABLE, allowance.quotaStatus(lowThresholdPercent = 20))
        assertEquals(QuotaStatus.LOW, allowance.quotaStatus(lowThresholdPercent = 30))

        val reading = Reading(listOf(allowance), now)
        assertFalse(reading.isRefreshOverdue(now.plusSeconds(1800), intervalMinutes = 60))
        assertTrue(reading.isRefreshOverdue(now.plusSeconds(900), intervalMinutes = 15))
        assertEquals(listOf(allowance), reading.lowQuotaAlertAllowances(now, intervalMinutes = 30, lowThresholdPercent = 30))
    }

    @Test fun skipsResetReminderUnlessQuotaMeetsTheLowThreshold() {
        val fine = Allowance("session", "Session", "%", remainingPercent = 40.0)
        val low = Allowance("weekly", "Weekly", "%", remainingPercent = 15.0)
        val exhausted = Allowance("daily", "Daily", "%", remainingPercent = 0.0)
        val unknown = Allowance("mystery", "Mystery", "%")

        assertTrue(fine.qualifiesForResetReminder(20, onlyWhenLow = false))
        assertFalse(fine.qualifiesForResetReminder(20, onlyWhenLow = true))
        assertTrue(low.qualifiesForResetReminder(20, onlyWhenLow = true))
        assertTrue(exhausted.qualifiesForResetReminder(20, onlyWhenLow = true))
        assertFalse(unknown.qualifiesForResetReminder(20, onlyWhenLow = true))
        assertTrue(fine.qualifiesForResetReminder(50, onlyWhenLow = true))
    }

    @Test fun appSettingsDefaultToExpressiveCurlyAndStandardWidget() {
        val defaults = AppSettings()
        assertEquals(ProgressBarStyle.CURLY, defaults.appProgressStyle)
        assertEquals(ProgressBarStyle.CURLY, defaults.widgetProgressStyle)
        assertEquals(WidgetStyle.STANDARD, defaults.widgetStyle)
        assertEquals(ModelBarDirection.HORIZONTAL, defaults.modelBarDirection)
        assertEquals(BatteryWidgetLayout.CIRCLE, defaults.batteryWidgetLayout)
        assertFalse(defaults.resetReminderOnlyWhenLow)
    }

    @Test fun keepsOnlyTheSessionCookiesNeededForRefresh() {
        val signIn = WebSignIn(
            startUrl = "https://chatgpt.com/",
            cookieUrl = "https://chatgpt.com/",
            finishHost = "chatgpt.com",
            requiredCookiePrefix = "__Secure-next-auth.session-token",
            acceptedCookiePrefixes = listOf("__Secure-next-auth.session-token", "cf_clearance"),
        )
        assertEquals(
            "__Secure-next-auth.session-token.0=aaa; cf_clearance=bbb",
            signIn.captureSession("__Secure-next-auth.session-token.0=aaa; theme=dark; cf_clearance=bbb"),
        )
        assertNull(signIn.captureSession("theme=dark"))
        assertTrue(signIn.pageFinished("https://chatgpt.com/settings/usage"))
        assertFalse(signIn.pageFinished("https://auth.openai.com/"))
    }
}
