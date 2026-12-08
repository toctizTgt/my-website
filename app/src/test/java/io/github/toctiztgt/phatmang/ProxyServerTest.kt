package io.github.toctiztgt.phatmang

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets.UTF_8

class ProxyServerTest {
    @Test
    fun portalLoginProxiesTrafficAndCountsBytesAcrossCodeChange() {
        val upstream = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val upThread = Thread {
            while (!upstream.isClosed) {
                val s = try { upstream.accept() } catch (_: Exception) { break }
                s.use {
                    val buf = ByteArray(1024)
                    it.getInputStream().read(buf)
                    val body = "hello-world".toByteArray(UTF_8)
                    it.getOutputStream().write(
                        ("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(UTF_8) + body,
                    )
                }
            }
        }.apply { isDaemon = true; start() }

        val reg = Registry().apply { accessCode = "246810" }
        val proxy = ProxyServer(
            reg,
            InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0),
            isLocal = { true },
            allowTarget = { true }, // allow loopback mock upstream in test
        )
        proxy.start()
        try {
            // 1. Unauthenticated HTTP request redirects to portal
            val unauth = raw("127.0.0.1", proxy.port, "GET http://127.0.0.1:${upstream.localPort}/ping HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            assertTrue(unauth.startsWith("HTTP/1.1 302 Found"))

            // 2. Unauthenticated CONNECT returns 403
            val unauthConnect = raw("127.0.0.1", proxy.port, "CONNECT 127.0.0.1:${upstream.localPort} HTTP/1.1\r\n\r\n")
            assertTrue(unauthConnect.startsWith("HTTP/1.1 403 Forbidden"))

            // 3. Login via portal POST /login
            val form = "code=246810&name=MayTinh"
            val loginResp = raw(
                "127.0.0.1",
                proxy.port,
                "POST /login HTTP/1.1\r\nHost: 127.0.0.1:${proxy.port}\r\nContent-Length: ${form.length}\r\n\r\n$form",
            )
            assertTrue(loginResp.contains("Đã vào mạng"))

            // 4. Change access code -> already-whitelisted device still works
            reg.accessCode = "999999"
            val okResp = raw("127.0.0.1", proxy.port, "GET http://127.0.0.1:${upstream.localPort}/ping HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            assertTrue(okResp.contains("hello-world"))

            val dev = reg.devices["127.0.0.1"]!!
            assertEquals("MayTinh", dev.name)
            assertTrue(dev.up.get() > 0)
            assertTrue(dev.down.get() >= "hello-world".length)
        } finally {
            proxy.stop()
            upstream.closeQuietly()
            upThread.join(500)
        }
    }

    @Test
    fun qrGetCodeLogsInDevice() {
        val reg = Registry().apply { accessCode = "778899" }
        val proxy = ProxyServer(reg, InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), isLocal = { true })
        proxy.start()
        try {
            val resp = raw("127.0.0.1", proxy.port, "GET /?code=778899 HTTP/1.1\r\nHost: 127.0.0.1:${proxy.port}\r\n\r\n")
            assertTrue(resp.contains("Đã vào mạng"))
            assertEquals(Access.ALLOWED, reg.devices["127.0.0.1"]?.access)
        } finally {
            proxy.stop()
        }
    }

    private fun raw(host: String, port: Int, req: String): String = Socket(host, port).use { s ->
        s.soTimeout = 3000
        s.getOutputStream().write(req.toByteArray(UTF_8))
        s.getInputStream().readBytes().toString(UTF_8)
    }
}
