package ai.muse.gadgeteverywhere

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * One-time LAN page so the SDK token is pasted on a phone, never typed
 * with a TV remote. Security contract:
 *  - 128-bit random secret in the QR path, constant-time compared
 *  - expires after [EXPIRY_MS], stops after first accepted token
 *  - only site-local / loopback clients are served
 *  - header/body size caps, socket timeouts, token never logged
 * The caller validates+saves the token; this class never persists it.
 */
class TokenQrServer(
    private val onToken: (String) -> Boolean,
    private val onDone: (Boolean) -> Unit,
) {
    @Volatile private var running = false
    private var socket: ServerSocket? = null
    private var thread: Thread? = null
    private val secret: String = ByteArray(16).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }
    private val deadline = System.currentTimeMillis() + EXPIRY_MS

    /** URL to encode in the QR, or null when no LAN address exists. */
    fun start(): String? {
        val ip = lanAddress() ?: return null
        val server = ServerSocket(0, 4)
        server.soTimeout = 1000
        socket = server
        running = true
        thread = Thread({ serve(server) }, "token-qr").apply { isDaemon = true; start() }
        return "http://${ip.hostAddress}:${server.localPort}/t/$secret"
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        socket = null
    }

    private fun serve(server: ServerSocket) {
        var accepted = false
        try {
            while (running && System.currentTimeMillis() < deadline) {
                val client = try { server.accept() } catch (_: Exception) { continue }
                try {
                    if (handle(client)) { accepted = true; break }
                } catch (_: Exception) {
                    // Malformed/aborted request: keep waiting until expiry.
                } finally {
                    try { client.close() } catch (_: Exception) {}
                }
            }
        } finally {
            stop()
            onDone(accepted)
        }
    }

    /** Returns true when a token was accepted (server then stops). */
    private fun handle(client: Socket): Boolean {
        val remote = client.inetAddress
        if (remote == null || !(remote.isSiteLocalAddress || remote.isLoopbackAddress)) {
            respond(client, 403, page("Not allowed", "Open this page from your home Wi-Fi."))
            return false
        }
        client.soTimeout = 10_000
        val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
        val requestLine = reader.readLine()?.take(MAX_LINE) ?: return false
        val parts = requestLine.split(" ")
        if (parts.size < 2) return false
        val method = parts[0]
        val path = parts[1].substringBefore('?')
        var contentLength = 0
        var headerBytes = 0
        while (true) {
            val line = reader.readLine() ?: break
            headerBytes += line.length
            if (headerBytes > MAX_HEADERS || line.isEmpty()) break
            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
            }
        }
        if (!secretMatches(path)) {
            respond(client, 404, page("Link expired", "Start the QR code again on your TV."))
            return false
        }
        return when (method) {
            "GET" -> {
                respond(client, 200, formPage(path))
                false
            }
            "POST" -> {
                if (contentLength !in 1..MAX_BODY) {
                    respond(client, 413, page("Too large", "Paste only the SDK token."))
                    return false
                }
                val buf = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = reader.read(buf, read, contentLength - read)
                    if (n < 0) break
                    read += n
                }
                val token = parseToken(String(buf, 0, read))
                if (token != null && onToken(token)) {
                    respond(client, 200, page("Token saved", "You can close this page and finish pairing on your TV."))
                    true
                } else {
                    respond(client, 400, page("That token didn't work", "Copy it again from gadgets.muse.ai, then retry."))
                    false
                }
            }
            else -> {
                respond(client, 405, page("Not allowed", ""))
                false
            }
        }
    }

    private fun secretMatches(path: String): Boolean {
        val given = path.removePrefix("/t/")
        if (given == path) return false
        return MessageDigest.isEqual(
            given.toByteArray(Charsets.UTF_8),
            secret.toByteArray(Charsets.UTF_8),
        )
    }

    private fun respond(client: Socket, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\n" +
            "X-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n"
        client.getOutputStream().apply {
            write(head.toByteArray(Charsets.UTF_8)); write(bytes); flush()
        }
    }

    private fun page(title: String, text: String): String =
        "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'>" +
            "<body style='font-family:system-ui;background:#0b0e14;color:#fff;padding:24px'>" +
            "<h1>$title</h1><p>$text</p></body>"

    private fun formPage(path: String): String =
        "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'>" +
            "<body style='font-family:system-ui;background:#0b0e14;color:#fff;padding:24px'>" +
            "<h1>Paste your SDK token</h1>" +
            "<p>Get it at gadgets.muse.ai &rarr; Settings &rarr; SDK tokens. " +
            "It goes straight to your TV on your home Wi-Fi and this link works once.</p>" +
            "<form method=post action='$path'>" +
            "<textarea name=token rows=3 style='width:100%;font-size:16px' " +
            "placeholder='mgst_…' autocomplete=off autocapitalize=off spellcheck=false></textarea>" +
            "<button style='width:100%;padding:16px;font-size:18px;margin-top:12px'>Send to TV</button>" +
            "</form></body>"

    companion object {
        const val EXPIRY_MS = 5 * 60 * 1000L
        private const val MAX_LINE = 2048
        private const val MAX_HEADERS = 8192
        private const val MAX_BODY = 4096

        /** Extract the token field from a form body; null when absent. */
        fun parseToken(body: String): String? {
            for (pair in body.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                if (pair.substring(0, eq) == "token") {
                    val value = try {
                        URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                    } catch (_: Exception) {
                        return null
                    }.trim()
                    return value.ifEmpty { null }
                }
            }
            return null
        }

        /** First up, non-loopback, site-local IPv4 (Wi-Fi/Ethernet LAN). */
        fun lanAddress(): InetAddress? {
            return try {
                NetworkInterface.getNetworkInterfaces().toList()
                    .filter { it.isUp && !it.isLoopback }
                    .flatMap { it.inetAddresses.toList() }
                    .filterIsInstance<Inet4Address>()
                    .firstOrNull { it.isSiteLocalAddress }
            } catch (_: Exception) {
                null
            }
        }

        /** QR bitmap with quiet zone, black on white for camera contrast. */
        fun qrBitmap(text: String, sizePx: Int): Bitmap {
            val matrix = QRCodeWriter().encode(
                text, BarcodeFormat.QR_CODE, sizePx, sizePx,
                mapOf(EncodeHintType.MARGIN to 2),
            )
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
            for (y in 0 until sizePx) {
                for (x in 0 until sizePx) {
                    bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
                }
            }
            return bitmap
        }
    }
}
