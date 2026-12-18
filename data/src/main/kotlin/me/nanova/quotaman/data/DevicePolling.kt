package me.nanova.quotaman.data

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.delay
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.BrowserConnectResult
import me.nanova.quotaman.domain.DeviceSignInProgress

internal suspend fun DeviceAuth.connectDevice(
    onProgress: (DeviceSignInProgress) -> Unit,
    validateAndSave: suspend (StoredCredential) -> AccountStatus,
): BrowserConnectResult = when (val result = authorize(onProgress)) {
    is DeviceAuthorization.Rejected -> result.reason
    is DeviceAuthorization.Authorized -> {
        onProgress(DeviceSignInProgress.CheckingQuota)
        BrowserConnectResult.Completed(validateAndSave(result.credential))
    }
}

internal class TransientHttpException(val code: Int) : IOException("HTTP $code")

internal fun Response.failIfTransient(): Response {
    if (status == 429 || status >= 500) throw TransientHttpException(status)
    return this
}

// The caller's approval deadline covers the initial wait and all retries.
internal suspend fun <T> pollDeviceCode(
    intervalSeconds: Long,
    wait: suspend (Long) -> Unit = { delay(it) },
    request: () -> T,
): T {
    var waitMillis = intervalSeconds * 1000
    var retries = 0
    while (true) {
        wait(waitMillis)
        try {
            return request()
        } catch (error: IOException) {
            val transient = error is SocketTimeoutException || error is ConnectException ||
                error is UnknownHostException || error is TransientHttpException
            if (!transient || retries >= 2) throw error
            retries++
            waitMillis *= 2
        }
    }
}
