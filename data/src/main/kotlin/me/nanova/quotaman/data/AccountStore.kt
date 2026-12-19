package me.nanova.quotaman.data

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import me.nanova.quotaman.domain.Account
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.BillingPeriodUsage
import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.ConnectionMethod
import me.nanova.quotaman.domain.DailyReport
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.Reading
import me.nanova.quotaman.domain.TokenReportStatus
import me.nanova.quotaman.domain.UsageKind
import java.security.KeyStore
import java.time.Instant
import java.time.LocalDate
import me.nanova.quotaman.domain.BurnHistory
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

internal class AccountStore(private val preferences: SharedPreferences) {
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun encrypt(provider: Provider, credential: StoredCredential): String? = runCatching {
        val value = JSONObject()
            .put("access_token", credential.accessToken)
            .put("refresh_token", credential.refreshToken)
            .put("expires_at", credential.expiresAt?.toEpochMilli())
            .put("account_id", credential.accountId)
            .put("session_cookie", credential.sessionCookie)
            .put("github_client_id", credential.githubClientId)
            .put("grok_dashboard_key", credential.grokDashboardKey)
            .put("grok_billing_token", credential.grokBillingSession?.access)
            .put("grok_billing_refresh", credential.grokBillingSession?.refresh)
            .toString()
        val alias = keyAlias(provider)
        val key = keyStore().getKey(alias, null) as? SecretKey
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
                generateKey()
            }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }.getOrNull()

    fun credential(provider: Provider): StoredCredential? = runCatching {
        val stored = preferences.getString("credential_${provider.name}", null) ?: return null
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = keyStore().getKey(keyAlias(provider), null) ?: return null
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        val value = cipher.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8)
        if (!value.startsWith("{")) return StoredCredential(value)
        val data = JSONObject(value)
        StoredCredential(
            accessToken = data.optString("access_token"),
            refreshToken = data.optString("refresh_token").takeIf { it.isNotEmpty() },
            expiresAt = data.optLong("expires_at").takeIf { it > 0 }?.let(Instant::ofEpochMilli),
            accountId = data.optString("account_id").takeIf(String::isNotEmpty),
            sessionCookie = data.optString("session_cookie").takeIf(String::isNotEmpty),
            githubClientId = data.optString("github_client_id").takeIf(String::isNotBlank),
            grokDashboardKey = (data.opt("grok_dashboard_key") as? String)?.takeIf(String::isNotBlank),
            grokBillingSession = (data.opt("grok_billing_token") as? String)?.takeIf(String::isNotBlank)?.let {
                GrokBillingSession(it, data.opt("grok_billing_refresh") as? String)
            },
        )
    }.getOrNull()

    fun readAccount(provider: Provider): Account? {
        val stored = preferences.getString("account_${provider.name}", null) ?: return null
        return decodeAccount(provider, stored, credential(provider) != null)
    }

    internal fun decodeAccount(provider: Provider, stored: String, hasCredential: Boolean): Account = try {
        val data = JSONObject(stored)
        val reading = data.optJSONObject("reading")?.let(::decodeReading)
        val methodName = data.optString("connection_method")
        val method = ConnectionMethod.entries.firstOrNull { it.name == methodName }
            ?: if (methodName.isEmpty()) legacyMethod(provider) else null
        Account(AccountStatus.valueOf(data.getString("status")), reading, method, decodeBurn(data.optJSONObject("burn")),
            decodeDailyReports(data.optJSONObject("daily_reports")),
            // The previous events feed could miss entire days. Backfill V2 independently.
            grokHistoryAt = data.optLong("grok_v2_at").takeIf { it > 0 }?.let(Instant::ofEpochMilli),
            grokBillingLinked = data.optBoolean("grok_billing_linked"),
            grokBillingDates = data.optJSONArray("grok_v2_dates")?.let { dates ->
                (0 until dates.length()).map { LocalDate.ofEpochDay(dates.getLong(it)) }.toSet()
            }.orEmpty())
    } catch (_: Exception) {
        Account(if (hasCredential) AccountStatus.METRICS_UNAVAILABLE else AccountStatus.SIGN_IN_EXPIRED)
    }

    private fun legacyMethod(provider: Provider): ConnectionMethod? = when (provider) {
        Provider.CODEX -> ConnectionMethod.DEVICE_CODE
        Provider.COPILOT -> credential(provider)?.let { token ->
            when {
                token.refreshToken != null || token.expiresAt != null || token.accessToken.startsWith("ghu_") ->
                    ConnectionMethod.DEVICE_CODE
                token.accessToken.startsWith("github_pat_") || token.accessToken.startsWith("ghp_") ->
                    ConnectionMethod.PERSONAL_ACCESS_TOKEN
                else -> null
            }
        }
        else -> null
    }

    fun writeAccount(provider: Provider, account: Account, encryptedToken: String? = null): Boolean {
        val json = JSONObject().put("status", account.status.name)
            .put("reading", account.reading?.let(::encodeReading))
            .put("connection_method", account.connectionMethod?.name)
            .put("burn", encodeBurn(account.burn))
            .put("daily_reports", encodeDailyReports(account.dailyReports))
            .put("grok_v2_at", account.grokHistoryAt?.toEpochMilli())
            .put("grok_billing_linked", account.grokBillingLinked)
            .put("grok_v2_dates", JSONArray(account.grokBillingDates.map(LocalDate::toEpochDay)))
        val accountKey = "account_${provider.name}"
        if (encryptedToken == null) {
            val previousAccount = preferences.getString(accountKey, null)
            val saved = preferences.edit().putString(accountKey, json.toString()).commit()
            if (!saved) preferences.edit().putString(accountKey, previousAccount).commit()
            return saved
        }

        val credentialKey = "credential_${provider.name}"
        val previousAccount = preferences.getString(accountKey, null)
        val previousCredential = preferences.getString(credentialKey, null)
        val saved = preferences.edit()
            .putString(accountKey, json.toString())
            .putString(credentialKey, encryptedToken)
            .commit()
        if (!saved) {
            // SharedPreferences updates its in-memory values even when the disk write fails.
            preferences.edit()
                .putString(accountKey, previousAccount)
                .putString(credentialKey, previousCredential)
                .commit()
        }
        return saved
    }

    fun delete(provider: Provider): Boolean {
        val removed = preferences.edit()
            .remove("credential_${provider.name}")
            .remove("account_${provider.name}")
            .remove("low_${provider.name}")
            .remove("reset_${provider.name}")
            .commit()
        if (removed) runCatching { keyStore().deleteEntry(keyAlias(provider)) }
        return removed
    }

    private fun keyAlias(provider: Provider) = "quota.connection.${provider.name}"
}

internal fun encodeReading(reading: Reading) = JSONObject()
    .put("fetched", reading.fetchedAt.toEpochMilli())
    .put("subscription_plan", reading.subscriptionPlan)
    .put("token_report_status", reading.tokenReportStatus?.name)
    .put("billing_history", JSONArray().apply {
        for (period in reading.billingHistory) {
            put(JSONObject()
                .put("start", period.start.toString())
                .put("end", period.endExclusive.toString())
                .put("included_cents", period.includedCents)
                .put("on_demand_cents", period.onDemandCents)
                .put("total_cents", period.totalCents)
                .put("observed_on", period.observedOn?.toString())
                .put("credit_usage_percent", period.creditUsagePercent))
        }
    })
    .put("allowances", JSONArray().apply {
        reading.allowances.forEach { allowance ->
            put(JSONObject()
                .put("id", allowance.id)
                .put("label", allowance.label)
                .put("unit", allowance.unit)
                .put("used", allowance.used)
                .put("remaining", allowance.remaining)
                .put("capacity", allowance.capacity)
                .put("percent", allowance.remainingPercent)
                .put("reset", allowance.resetsAt?.toEpochMilli())
                .put("window_seconds", allowance.windowSeconds)
                .put("kind", allowance.kind.name))
        }
    })

internal fun decodeReading(data: JSONObject): Reading {
    val rows = data.getJSONArray("allowances")
    val allowances = (0 until rows.length()).map { index ->
        val row = rows.getJSONObject(index)
        Allowance(
            id = row.getString("id"),
            label = row.getString("label"),
            unit = row.getString("unit"),
            used = row.optDouble("used").takeIf(Double::isFinite),
            remaining = row.optDouble("remaining").takeIf(Double::isFinite),
            capacity = row.optDouble("capacity").takeIf(Double::isFinite),
            remainingPercent = row.optDouble("percent").takeIf(Double::isFinite),
            resetsAt = row.optLong("reset", Long.MIN_VALUE)
                .takeUnless { it == Long.MIN_VALUE }?.let(Instant::ofEpochMilli),
            kind = UsageKind.valueOf(row.getString("kind")),
            windowSeconds = row.optLong("window_seconds").takeIf { it > 0 },
        )
    }
    return Reading(
        allowances,
        Instant.ofEpochMilli(data.getLong("fetched")),
        (data.opt("subscription_plan") as? String)?.takeIf(String::isNotBlank),
        billingHistory = decodeBillingHistory(data.optJSONArray("billing_history")),
        tokenReportStatus = TokenReportStatus.entries.firstOrNull { it.name == data.optString("token_report_status") },
    )
}

private fun decodeBillingHistory(rows: JSONArray?): List<BillingPeriodUsage> = buildList {
    if (rows == null) return@buildList
    for (index in 0 until rows.length()) {
        val row = rows.optJSONObject(index) ?: continue
        val start = runCatching { LocalDate.parse(row.optString("start")) }.getOrNull() ?: continue
        val end = runCatching { LocalDate.parse(row.optString("end")) }.getOrNull() ?: continue
        if (end <= start) continue
        add(BillingPeriodUsage(
            start, end,
            row.optLong("included_cents", -1).takeIf { it >= 0 },
            row.optLong("on_demand_cents", -1).takeIf { it >= 0 },
            row.optLong("total_cents", -1).takeIf { it >= 0 },
            row.optDouble("credit_usage_percent").takeIf { it.isFinite() && it >= 0 },
            (row.opt("observed_on") as? String)?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
        ))
    }
}

internal fun encodeBurn(history: BurnHistory) = JSONObject().apply {
    history.forEach { (date, totals) -> put(date.toString(), JSONObject(totals)) }
}

internal fun encodeDailyReports(reports: Map<LocalDate, DailyReport>) = JSONObject().apply {
    reports.forEach { (date, report) ->
        put(date.toString(), JSONObject().put("checked", report.checkedAt.toEpochMilli()).put("fallbacks", true)
            .put("values", JSONObject(report.values)))
    }
}

internal fun decodeDailyReports(json: JSONObject?): Map<LocalDate, DailyReport> = buildMap {
    if (json == null) return@buildMap
    for (key in json.keys()) {
        val date = runCatching { LocalDate.parse(key) }.getOrNull() ?: continue
        val row = json.optJSONObject(key) ?: continue
        val checked = row.optLong("checked").takeIf { it > 0 } ?: continue
        val values = row.optJSONObject("values") ?: continue
        // Revisit empty dates cached before summary and premium reports were supported.
        if (values.length() == 0 && !row.optBoolean("fallbacks")) continue
        put(date, DailyReport(Instant.ofEpochMilli(checked), decodeCounters(values)))
    }
}

private fun decodeCounters(row: JSONObject): Map<String, Double> = buildMap {
    for (id in row.keys()) {
        val amount = row.optDouble(id)
        if (amount.isFinite() && amount >= 0) put(id, amount)
    }
}

internal fun decodeBurn(json: JSONObject?): BurnHistory = buildMap {
    if (json == null) return@buildMap
    for (key in json.keys()) {
        val date = runCatching { LocalDate.parse(key) }.getOrNull() ?: continue
        val row = json.optJSONObject(key) ?: continue
        put(date, decodeCounters(row))
    }
}
