package me.nanova.quotaman.data

import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.SESSION_USER_AGENT
import org.json.JSONObject

internal class Response(
    val status: Int,
    val text: String,
    val headers: Map<String, List<String>> = emptyMap(),
) {
    val json: JSONObject get() = JSONObject(text)

    fun header(name: String): List<String> =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value.orEmpty()
}

internal fun requestJson(
    url: String,
    headers: Map<String, String>,
    payload: String? = null,
    type: String? = null,
    readErrorBody: Boolean = false,
): Response {
    val connection = URL(url).openConnection() as HttpsURLConnection
    return try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.setRequestProperty("Accept", "application/json")
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        if (payload != null) {
            connection.requestMethod = "POST"
            connection.setRequestProperty("Content-Type", type)
            val bytes = payload.toByteArray(Charsets.UTF_8)
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
        }
        val status = connection.responseCode
        val stream = when {
            status in 200..299 -> connection.inputStream
            readErrorBody -> connection.errorStream
            else -> null
        }
        val body = stream?.bufferedReader()?.use { reader ->
            val body = StringBuilder()
            val buffer = CharArray(4096)
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                if (body.length + count > 512 * 1024) throw IOException("JSON response too large")
                body.append(buffer, 0, count)
            }
            body.toString()
        }.orEmpty()
        val headers = buildMap {
            connection.headerFields.forEach { (name, values) ->
                if (name != null) put(name, values)
            }
        }
        Response(status, body, headers)
    } finally {
        connection.disconnect()
    }
}

internal fun requestSession(url: String, cookie: String, origin: String, referer: String): Response = requestJson(
    url,
    mapOf(
        "Cookie" to cookie,
        "Origin" to origin,
        "Referer" to referer,
        "User-Agent" to SESSION_USER_AGENT,
    ),
)

internal fun sessionFailure(response: Response): AccountStatus? = when {
    response.status == 200 && response.text.trimStart().startsWith("<") -> AccountStatus.REFRESH_FAILED
    response.status == 200 -> null
    response.status == 401 -> AccountStatus.SIGN_IN_EXPIRED
    response.status == 403 || response.status in 300..399 ->
        if (redirectsToSignIn(response)) AccountStatus.SIGN_IN_EXPIRED else AccountStatus.REFRESH_FAILED
    else -> AccountStatus.REFRESH_FAILED
}

internal fun redirectsToSignIn(response: Response): Boolean {
    val location = response.header("Location").joinToString(" ").lowercase()
    if (location.isBlank()) return false
    return location.contains("/login") ||
        location.contains("/signin") ||
        location.contains("sign-in") ||
        location.contains("accounts.google.com") ||
        location.contains("auth.openai.com") ||
        location.contains("/oauth")
}
