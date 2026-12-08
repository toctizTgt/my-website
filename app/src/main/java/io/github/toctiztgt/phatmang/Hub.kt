package io.github.toctiztgt.phatmang

import android.content.Context
import android.content.SharedPreferences
import android.net.Network
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom

/** Process-wide state shared by the service (writer) and the activity (reader). */
object Hub {
    const val PORT = 8282
    const val GROUP_IP = "192.168.49.1" // Android always uses this address for a Wi-Fi Direct group owner

    @Volatile var cellularNetwork: Network? = null

    val registry = Registry()
    val proxy = ProxyServer(
        registry,
        InetSocketAddress(InetAddress.getByName("0.0.0.0"), PORT),
        isLocal = { it.isLoopbackAddress || it.isSiteLocalAddress },
        resolveHost = { host -> cellularNetwork?.getAllByName(host)?.firstOrNull() ?: InetAddress.getByName(host) },
        bindSocket = { s -> cellularNetwork?.bindSocket(s) },
    )

    @Volatile var serviceOn = false
    @Volatile var running = false
    @Volatile var status = "Đã tắt"
    @Volatile var p2pClients = 0
    @Volatile var actualSsid = ""
    @Volatile var actualPass = ""
    @Volatile var actualIp = GROUP_IP
    @Volatile var limitMb = 3072L

    var name = "PhatMang"
    var wifiPass = ""
    var tag = "AB"
    var band = 0

    private lateinit var prefs: SharedPreferences
    private val rnd = SecureRandom()

    fun ssid() = "DIRECT-$tag-$name"
    fun displaySsid() = actualSsid.ifEmpty { ssid() }
    fun displayPass() = actualPass.ifEmpty { wifiPass }
    fun displayIp() = actualIp.ifEmpty { GROUP_IP }
    fun limitBytes() = if (limitMb > 0) limitMb * 1024L * 1024L else 0L
    fun overLimit() = limitBytes() > 0 && registry.totalBytes() >= limitBytes()

    @Synchronized
    fun init(ctx: Context) {
        if (::prefs.isInitialized) return
        prefs = ctx.applicationContext.getSharedPreferences("state", Context.MODE_PRIVATE)
        load()
    }

    fun random(len: Int, chars: String) = String(CharArray(len) { chars[rnd.nextInt(chars.length)] })

    fun startProxy(): Boolean = try {
        proxy.start(); true
    } catch (e: Exception) {
        status = "Không mở được cổng $PORT: ${e.message}"; false
    }

    @Synchronized
    fun save() {
        if (!::prefs.isInitialized) return
        val arr = JSONArray()
        registry.devices.values.forEach { d ->
            arr.put(
                JSONObject().put("ip", d.ip).put("name", d.name).put("access", d.access.name)
                    .put("up", d.up.get()).put("down", d.down.get()).put("seen", d.lastSeen),
            )
        }
        prefs.edit()
            .putString("devices", arr.toString())
            .putString("name", name).putString("pass", wifiPass).putString("tag", tag).putInt("band", band)
            .putString("code", registry.accessCode).putBoolean("whitelist", registry.whitelistOnly)
            .putLong("limit_mb", limitMb)
            .apply()
    }

    private fun load() {
        name = prefs.getString("name", null) ?: "PhatMang"
        wifiPass = prefs.getString("pass", null) ?: random(10, PASS_CHARS)
        tag = prefs.getString("tag", null) ?: random(2, "ABCDEFGHJKLMNPQRSTUVWXYZ23456789")
        band = prefs.getInt("band", 0)
        registry.accessCode = prefs.getString("code", null) ?: random(6, "0123456789")
        registry.whitelistOnly = prefs.getBoolean("whitelist", true)
        limitMb = prefs.getLong("limit_mb", 3072L)
        val arr = runCatching { JSONArray(prefs.getString("devices", "[]")) }.getOrDefault(JSONArray())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ip = o.optString("ip")
            if (ip.isEmpty()) continue
            registry.devices[ip] = Device(
                ip,
                o.optString("name"),
                runCatching { Access.valueOf(o.optString("access")) }.getOrDefault(Access.NEW),
                o.optLong("up"),
                o.optLong("down"),
                o.optLong("seen"),
            )
        }
        save()
    }

    const val PASS_CHARS = "abcdefghijkmnpqrstuvwxyz23456789"
}
