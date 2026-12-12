package me.nanova.ai_quota.data

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import me.nanova.ai_quota.domain.Account
import me.nanova.ai_quota.domain.AccountStatus
import me.nanova.ai_quota.domain.Allowance
import me.nanova.ai_quota.domain.ConnectionMethod
import me.nanova.ai_quota.domain.Provider
import me.nanova.ai_quota.domain.Reading
import me.nanova.ai_quota.domain.UsageKind
import java.security.KeyStore
import java.time.Instant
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
        )
    }.getOrNull()

    fun readAccount(provider: Provider): Account? = runCatching {
        val stored = preferences.getString("account_${provider.name}", null) ?: return null
        val data = JSONObject(stored)
        val reading = data.optJSONObject("reading")?.let(::decodeReading)
        val methodName = data.optString("connection_method")
        val method = ConnectionMethod.entries.firstOrNull { it.name == methodName }
            ?: if (methodName.isEmpty()) legacyMethod(provider) else null
        Account(AccountStatus.valueOf(data.getString("status")), reading, method)
    }.getOrNull()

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
        val accountKey = "account_${provider.name}"
        if (encryptedToken == null) return preferences.edit().putString(accountKey, json.toString()).commit()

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

private fun encodeReading(reading: Reading) = JSONObject()
    .put("fetched", reading.fetchedAt.toEpochMilli())
    .put("subscription_plan", reading.subscriptionPlan)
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
                .put("kind", allowance.kind.name))
        }
    })

private fun decodeReading(data: JSONObject): Reading {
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
        )
    }
    return Reading(
        allowances,
        Instant.ofEpochMilli(data.getLong("fetched")),
        (data.opt("subscription_plan") as? String)?.takeIf(String::isNotBlank),
    )
}
