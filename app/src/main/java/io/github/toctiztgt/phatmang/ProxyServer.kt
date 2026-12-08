package io.github.toctiztgt.phatmang

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * HTTP proxy (plain HTTP + CONNECT) with a built-in access portal.
 * Every byte is counted per client IP, which is what makes per-device usage possible without root.
 */
class ProxyServer(
    private val registry: Registry,
    private val bind: InetSocketAddress,
    /** Accept only connections that arrived on these local addresses (the Wi-Fi Direct interface). */
    private val isLocal: (InetAddress) -> Boolean,
    /** Upstream policy: by default clients may not reach the host phone's own loopback services. */
    private val allowTarget: (InetAddress) -> Boolean = { !it.isLoopbackAddress && !it.isAnyLocalAddress },
    /** Optional DNS resolver and socket binder (used on Android to force traffic over Mobile Data). */
    private val resolveHost: (String) -> InetAddress = { InetAddress.getByName(it) },
    private val bindSocket: (Socket) -> Unit = {},
) {
    @Volatile private var server: ServerSocket? = null
    private val pool = ThreadPoolExecutor(0, MAX_THREADS, 30, TimeUnit.SECONDS, SynchronousQueue()) { r ->
        Thread(null, r, "proxy", 256 * 1024).apply { isDaemon = true }
    }

    val port get() = server?.localPort ?: -1
    val alive get() = server?.isClosed == false

    @Synchronized
    fun start() {
        if (alive) return
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(bind, 128)
        server = s
        Thread({ acceptLoop(s) }, "proxy-accept").apply { isDaemon = true }.start()
    }

    @Synchronized
    fun stop() {
        server?.closeQuietly()
        server = null
        registry.devices.values.forEach { it.kick() }
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val c = try { s.accept() } catch (e: IOException) { break }
            if (!isLocal(c.localAddress)) { c.closeQuietly(); continue }
            try { pool.execute { handle(c) } } catch (e: RejectedExecutionException) { c.closeQuietly() }
        }
    }

    private fun handle(c: Socket) {
        try {
            val dev = registry.touch(c.inetAddress.hostAddress ?: return c.closeQuietly())
            c.soTimeout = HEAD_TIMEOUT_MS
            c.tcpNoDelay = true
            val inp = BufferedInputStream(c.getInputStream(), 16 * 1024)
            val lines = readHead(inp)?.split("\r\n") ?: return c.closeQuietly()
            val parts = lines[0].split(' ')
            if (parts.size != 3) return respond(c, 400, "Bad Request", text("Yêu cầu không hợp lệ."))
            val (method, target, version) = parts
            when {
                method == "CONNECT" -> connect(c, inp, dev, target)
                target.startsWith("/") -> portal(c, inp, dev, method, target, lines)
                target.startsWith("http://", ignoreCase = true) -> forward(c, inp, dev, method, target, version, lines)
                else -> respond(c, 400, "Bad Request", text("Chỉ hỗ trợ http:// và CONNECT."))
            }
        } catch (e: Exception) {
            // Never let a malformed request escape: an uncaught exception on any thread kills the Android app.
            c.closeQuietly()
        }
    }

    private fun connect(c: Socket, inp: InputStream, dev: Device, target: String) {
        if (!registry.allowed(dev)) return respond(c, 403, "Forbidden", text(denied(dev, c)))
        val (host, port) = splitHostPort(target, 443) ?: return respond(c, 400, "Bad Request", text("Sai địa chỉ."))
        val up = dial(host, port) ?: return respond(c, 502, "Bad Gateway", text("Không kết nối được tới $host."))
        c.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(ISO_8859_1))
        tunnel(c, inp, up, dev)
    }

    private fun forward(c: Socket, inp: InputStream, dev: Device, method: String, target: String, version: String, lines: List<String>) {
        val rest = target.substring("http://".length)
        val authority = rest.substringBefore('/')
        val path = "/" + rest.substringAfter('/', "")
        val (host, port) = splitHostPort(authority, 80) ?: return respond(c, 400, "Bad Request", text("Sai địa chỉ."))
        if (port == this.port && (host == c.localAddress.hostAddress || host == "localhost")) {
            return portal(c, inp, dev, method, path, lines)
        }
        if (!registry.allowed(dev)) {
            return if (method == "GET") redirect(c, "http://${c.localAddress.hostAddress}:${this.port}/")
            else respond(c, 403, "Forbidden", text(denied(dev, c)))
        }
        val up = dial(host, port) ?: return respond(c, 502, "Bad Gateway", text("Không kết nối được tới $host."))
        val head = StringBuilder("$method $path $version\r\n")
        var hasHost = false
        for (h in lines.drop(1)) {
            if (h.isEmpty()) continue
            val name = h.substringBefore(':').trim().lowercase()
            if (name in HOP_HEADERS) continue
            if (name == "host") hasHost = true
            head.append(h).append("\r\n")
        }
        if (!hasHost) head.append("Host: ").append(authority).append("\r\n")
        // shortcut: one request per upstream connection (no keep-alive reuse); fine for browsing, upgrade if pipelining matters.
        head.append("Connection: close\r\n\r\n")
        val bytes = head.toString().toByteArray(ISO_8859_1)
        try {
            up.getOutputStream().write(bytes)
        } catch (e: IOException) {
            up.closeQuietly(); throw e
        }
        dev.up.addAndGet(bytes.size.toLong())
        tunnel(c, inp, up, dev)
    }

    private fun tunnel(c: Socket, cin: InputStream, up: Socket, dev: Device) {
        val t = Tunnel(c, up)
        dev.open.add(t)
        if (!registry.allowed(dev)) return t.close(dev) // kicked while we were dialing
        c.soTimeout = READ_TIMEOUT_MS
        up.soTimeout = READ_TIMEOUT_MS
        try {
            pool.execute {
                try { pump(up.getInputStream(), c.getOutputStream(), t, dev, dev.down) } catch (e: Exception) { t.close(dev) }
            }
        } catch (e: RejectedExecutionException) {
            return t.close(dev)
        }
        pump(cin, up.getOutputStream(), t, dev, dev.up)
    }

    private fun pump(src: InputStream, dst: OutputStream, t: Tunnel, dev: Device, counter: AtomicLong) {
        val buf = ByteArray(32 * 1024)
        try {
            while (true) {
                val n = try {
                    src.read(buf)
                } catch (e: SocketTimeoutException) {
                    // Long-lived connections (push, chat) may be quiet; only drop them when both directions are idle.
                    if (System.currentTimeMillis() - t.lastActive > IDLE_MS) break else continue
                }
                if (n < 0) break
                dst.write(buf, 0, n)
                t.lastActive = System.currentTimeMillis()
                counter.addAndGet(n.toLong())
            }
        } catch (e: Exception) {
        } finally {
            t.close(dev)
        }
    }

    private fun dial(host: String, port: Int): Socket? {
        val s = Socket()
        return try {
            val addr = resolveHost(host)
            if (!allowTarget(addr)) throw IOException("blocked target")
            bindSocket(s)
            s.tcpNoDelay = true
            s.keepAlive = true
            s.connect(InetSocketAddress(addr, port), CONNECT_TIMEOUT_MS)
            s
        } catch (e: IOException) {
            s.closeQuietly(); null
        }
    }

    // ---- portal ----

    private fun portal(c: Socket, inp: InputStream, dev: Device, method: String, path: String, lines: List<String>) {
        val local = c.localAddress.hostAddress ?: "192.168.49.1"
        val route = path.substringBefore('?')
        when {
            route == "/proxy.pac" -> respond(
                c, 200, "OK",
                "function FindProxyForURL(url, host) {\n  if (isPlainHostName(host) || host == \"$local\") return \"DIRECT\";\n  return \"PROXY $local:$port\";\n}\n"
                    .toByteArray(UTF_8),
                "application/x-ns-proxy-autoconfig",
            )
            route == "/login" && method == "POST" -> {
                val len = lines.firstOrNull { it.startsWith("content-length:", ignoreCase = true) }
                    ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
                if (len !in 0..MAX_FORM) return respond(c, 413, "Payload Too Large", text("Dữ liệu quá lớn."))
                val form = parseForm(String(readN(inp, len), UTF_8))
                val error = registry.login(dev.ip, form["code"].orEmpty(), form["name"].orEmpty())
                respond(c, 200, "OK", page(dev, local, error ?: "Đã vào mạng. Giờ bạn có thể dùng Internet."))
            }
            route == "/" || route == "/login" -> {
                val query = path.substringAfter('?', "")
                val code = if (query.isNotEmpty()) parseForm(query)["code"] else null
                val msg = if (!code.isNullOrEmpty() && !registry.allowed(dev)) {
                    registry.login(dev.ip, code, "") ?: "Đã vào mạng. Giờ bạn có thể dùng Internet."
                } else {
                    null
                }
                respond(c, 200, "OK", page(dev, local, msg))
            }
            else -> respond(c, 404, "Not Found", text("Không tìm thấy."))
        }
    }

    private fun denied(dev: Device, c: Socket) = if (dev.access == Access.BLOCKED) "Thiết bị đã bị chặn."
    else "Chưa được phép. Mở http://${c.localAddress.hostAddress}:$port để nhập mã truy cập."

    private fun page(dev: Device, local: String, msg: String?): ByteArray {
        val allowed = registry.allowed(dev)
        val b = StringBuilder()
        b.append("<!doctype html><html lang=vi><head><meta charset=utf-8>")
            .append("<meta name=viewport content=\"width=device-width,initial-scale=1\"><title>Phát mạng</title><style>")
            .append("body{font:16px/1.5 system-ui,sans-serif;margin:0 auto;padding:28px 20px;max-width:420px;color:#161616;background:#f6f5f1}")
            .append("h1{font-size:20px;margin:0}p{margin:10px 0}.m{color:#6e6b64;font-size:14px}.e{color:#b42318}.ok{color:#1e6b45;font-weight:600}")
            .append("label{font-size:14px;color:#6e6b64}input{font:inherit;width:100%;box-sizing:border-box;padding:10px;border:1px solid #cfcbc2;border-radius:6px;margin:4px 0 14px;background:#fff}")
            .append("button{font:inherit;width:100%;padding:11px;border:0;border-radius:6px;background:#161616;color:#fff}")
            .append("hr{border:0;border-top:1px solid #e2dfd8;margin:22px 0}code{font:14px ui-monospace,monospace}</style></head><body>")
            .append("<h1>Phát mạng</h1><p class=m>").append(esc(dev.ip))
        if (dev.name.isNotEmpty()) b.append(" · ").append(esc(dev.name))
        b.append("</p>")
        if (msg != null) b.append("<p class=").append(if (allowed) "ok" else "e").append('>').append(esc(msg)).append("</p>")
        when {
            dev.access == Access.BLOCKED -> b.append("<p>Thiết bị này đã bị chủ máy chặn.</p>")
            allowed -> {
                if (msg == null) b.append("<p class=ok>Thiết bị đã được phép dùng Internet.</p>")
                b.append("<p class=m>Đã dùng: ↓ ").append(fmtBytes(dev.down.get())).append(" · ↑ ").append(fmtBytes(dev.up.get())).append("</p>")
            }
            registry.accessCode.isEmpty() -> b.append("<p>Đang chờ chủ máy duyệt thiết bị này.</p>")
            else -> b.append("<form method=post action=/login>")
                .append("<label>Mã truy cập</label><input name=code inputmode=numeric autocomplete=off required autofocus>")
                .append("<label>Tên thiết bị (tuỳ chọn)</label><input name=name maxlength=32 placeholder=\"Ví dụ: Laptop Nam\">")
                .append("<button>Vào mạng</button></form>")
        }
        b.append("<hr><p class=m>Proxy thủ công: <code>").append(local).append("</code> cổng <code>").append(port)
            .append("</code><br>Proxy tự động: <code>http://").append(local).append(':').append(port).append("/proxy.pac</code></p></body></html>")
        return b.toString().toByteArray(UTF_8)
    }

    private class Tunnel(val a: Socket, val b: Socket) : Closeable {
        @Volatile var lastActive = System.currentTimeMillis()
        override fun close() { a.closeQuietly(); b.closeQuietly() }
        fun close(dev: Device) { close(); dev.open.remove(this) }
    }

    companion object {
        const val MAX_THREADS = 600
        const val HEAD_TIMEOUT_MS = 30_000
        const val READ_TIMEOUT_MS = 60_000
        const val CONNECT_TIMEOUT_MS = 15_000
        const val IDLE_MS = 10 * 60_000L
        const val MAX_HEAD = 64 * 1024
        const val MAX_FORM = 4096
        private val HOP_HEADERS = setOf("proxy-connection", "proxy-authorization", "connection", "keep-alive")

        private fun readHead(inp: InputStream): String? {
            val out = ByteArrayOutputStream(1024)
            var match = 0
            while (out.size() < MAX_HEAD) {
                val b = inp.read()
                if (b < 0) return null
                out.write(b)
                match = when {
                    b == '\r'.code && (match == 0 || match == 2) -> match + 1
                    b == '\n'.code && (match == 1 || match == 3) -> match + 1
                    b == '\r'.code -> 1
                    else -> 0
                }
                if (match == 4) return out.toString("ISO-8859-1").removeSuffix("\r\n\r\n")
            }
            return null
        }

        private fun readN(inp: InputStream, n: Int): ByteArray {
            val buf = ByteArray(n)
            var off = 0
            while (off < n) {
                val r = inp.read(buf, off, n - off)
                if (r < 0) break
                off += r
            }
            return buf.copyOf(off)
        }

        internal fun splitHostPort(s: String, defaultPort: Int): Pair<String, Int>? {
            val host: String
            val portStr: String?
            if (s.startsWith("[")) {
                host = s.substringAfter('[').substringBefore(']')
                portStr = s.substringAfter("]:", "").ifEmpty { null }
            } else {
                host = s.substringBefore(':')
                portStr = if (':' in s) s.substringAfter(':') else null
            }
            val port = portStr?.toIntOrNull() ?: if (portStr == null) defaultPort else return null
            return if (host.isEmpty() || port !in 1..65535) null else host to port
        }

        private fun parseForm(body: String) = body.split('&').filter { '=' in it }.associate {
            val (k, v) = it.split('=', limit = 2)
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }

        private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        private fun text(s: String) = s.toByteArray(UTF_8)

        private fun respond(c: Socket, code: Int, reason: String, body: ByteArray, type: String? = null) {
            val ctype = type ?: if (body.firstOrNull() == '<'.code.toByte()) "text/html; charset=utf-8" else "text/plain; charset=utf-8"
            try {
                c.getOutputStream().apply {
                    write("HTTP/1.1 $code $reason\r\nContent-Type: $ctype\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray(ISO_8859_1))
                    write(body)
                    flush()
                }
            } catch (e: IOException) {
            } finally {
                c.closeQuietly()
            }
        }

        private fun redirect(c: Socket, location: String) {
            try {
                c.getOutputStream().write("HTTP/1.1 302 Found\r\nLocation: $location\r\nContent-Length: 0\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray(ISO_8859_1))
            } catch (e: IOException) {
            } finally {
                c.closeQuietly()
            }
        }
    }
}

fun Closeable.closeQuietly() {
    try { close() } catch (e: Exception) {}
}
