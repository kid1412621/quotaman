package me.nanova.quotaman.data

import me.nanova.quotaman.domain.BrowserCallback
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

internal class LoopbackCallback private constructor(
    private val sockets: List<ServerSocket>,
    val redirectUri: String,
) {
    @Volatile var expectedState: String = ""
    private val closed = AtomicBoolean(false)

    fun await(): BrowserCallback {
        val deadline = System.nanoTime() + WAIT_NANOS
        try {
            while (!closed.get()) {
                if (sockets.all { it.isClosed }) return BrowserCallback.Closed
                val remainingMs = (deadline - System.nanoTime()) / 1_000_000
                if (remainingMs <= 0) return BrowserCallback.TimedOut
                val connection = acceptOne(remainingMs.coerceAtMost(500).toInt()) ?: continue
                connection.use { client ->
                    val callback = readHeader(client)?.let { header ->
                        loopbackCallbackUrl(redirectUri, header)?.takeIf { authorizationCode(it, expectedState) != null }
                    }
                    val response = if (callback != null) SUCCESS else NOT_FOUND
                    try {
                        client.getOutputStream().apply {
                            write(response.toByteArray(Charsets.US_ASCII))
                            flush()
                        }
                    } catch (_: IOException) {
                        // A closed favicon or preconnect socket must not end the sign-in wait.
                    }
                    if (callback != null) return BrowserCallback.Ready(callback)
                }
            }
            return BrowserCallback.Closed
        } catch (_: SocketException) {
            return BrowserCallback.Closed
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        sockets.forEach { socket ->
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun acceptOne(timeoutMs: Int): Socket? {
        for (socket in sockets) {
            if (socket.isClosed) continue
            socket.soTimeout = timeoutMs.coerceAtLeast(1)
            try {
                return socket.accept()
            } catch (_: SocketTimeoutException) {
                continue
            }
        }
        return null
    }

    companion object {
        private const val WAIT_NANOS = 5L * 60 * 1_000_000_000
        private val SUCCESS = run {
            val page = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
                "<meta http-equiv=\"refresh\" content=\"0;url=quotaman://done\"></head>" +
                "<body><p>Signed in. Returning to Quotaman.</p>" +
                "<script>location.replace('quotaman://done')</script></body></html>"
            "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                "Content-Length: ${page.length}\r\nConnection: close\r\n\r\n$page"
        }
        private const val NOT_FOUND = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"

        fun open(callbackPath: String = "/auth/callback"): LoopbackCallback {
            val v4 = ServerSocket()
            v4.reuseAddress = true
            v4.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
            val port = v4.localPort
            val v6 = runCatching {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("::1"), port))
                }
            }.getOrNull()
            return LoopbackCallback(listOfNotNull(v4, v6), "http://localhost:$port$callbackPath")
        }
    }
}

internal fun loopbackCallbackUrl(redirectUri: String, request: String): String? {
    val line = request.lineSequence().firstOrNull()?.trim() ?: return null
    val parts = line.split(' ')
    if (parts.size < 2 || !parts[0].equals("GET", ignoreCase = true)) return null
    val target = parts[1]
    val path = URI(redirectUri).rawPath ?: return null
    val requestPath = target.substringBefore('?')
    if (requestPath != path) return null
    val query = target.substringAfter('?', "")
    if (!queryHas(query, "code") || !queryHas(query, "state")) return null
    val origin = redirectUri.substringBefore(path)
    return origin + target
}

private fun queryHas(query: String, name: String): Boolean = query.split('&').any { part ->
    part.substringBefore('=') == name && part.substringAfter('=', "").isNotEmpty()
}

private fun readHeader(socket: Socket): String? {
    socket.soTimeout = 5_000
    return try {
        val input = socket.getInputStream()
        val bytes = ByteArray(8_192)
        var size = 0
        while (size < bytes.size) {
            val read = input.read(bytes, size, bytes.size - size)
            if (read < 0) break
            size += read
            val header = String(bytes, 0, size, Charsets.ISO_8859_1)
            if (header.contains("\r\n\r\n")) return header
        }
        null
    } catch (_: IOException) {
        null
    }
}
