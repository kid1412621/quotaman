package me.nanova.ai_quota.data

import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

internal class Response(val status: Int, private val body: String) {
    val json: JSONObject get() = JSONObject(body)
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
                if (body.length + count > 256 * 1024) throw IOException("JSON response too large")
                body.append(buffer, 0, count)
            }
            body.toString()
        }.orEmpty()
        Response(status, body)
    } finally {
        connection.disconnect()
    }
}
