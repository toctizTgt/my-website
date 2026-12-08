package io.github.toctiztgt.phatmang

import java.io.Closeable
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class Access { NEW, ALLOWED, BLOCKED }

class Device(
    val ip: String,
    name: String = "",
    access: Access = Access.NEW,
    up: Long = 0,
    down: Long = 0,
    lastSeen: Long = 0,
) {
    @Volatile var name = name
    @Volatile var access = access
    @Volatile var lastSeen = lastSeen
    val up = AtomicLong(up)
    val down = AtomicLong(down)
    val open: MutableSet<Closeable> = ConcurrentHashMap.newKeySet()

    @Volatile internal var failures = 0
    @Volatile internal var lockedUntil = 0L

    val total get() = up.get() + down.get()
    val active get() = open.isNotEmpty()
    val label get() = name.ifEmpty { "Thiết bị .${ip.substringAfterLast('.')}" }

    fun kick() = open.toList().forEach { runCatching { it.close() } }
}

// shortcut: devices are keyed by IP because Android hides client MACs from non-root apps;
// a client that gets a new DHCP lease must log in again.
class Registry {
    val devices = ConcurrentHashMap<String, Device>()
    @Volatile var accessCode = ""
    @Volatile var whitelistOnly = true
        set(value) {
            field = value
            devices.values.filter { !allowed(it) }.forEach { it.kick() }
        }

    fun touch(ip: String): Device =
        devices.computeIfAbsent(ip) { Device(it) }.also { it.lastSeen = System.currentTimeMillis() }

    fun allowed(d: Device) = when (d.access) {
        Access.ALLOWED -> true
        Access.BLOCKED -> false
        Access.NEW -> !whitelistOnly
    }

    fun set(ip: String, access: Access) {
        val d = devices[ip] ?: return
        d.access = access
        if (!allowed(d)) d.kick()
    }

    fun remove(ip: String) {
        devices.remove(ip)?.kick()
    }

    fun ranked() = devices.values.sortedWith(compareByDescending<Device> { it.total }.thenBy { it.ip })

    fun resetStats() = devices.values.forEach { it.up.set(0); it.down.set(0) }

    fun totalBytes() = devices.values.sumOf { it.total }

    /** Returns null on success, otherwise a message for the portal. Changing [accessCode] never affects ALLOWED devices. */
    fun login(ip: String, code: String, name: String): String? {
        val d = touch(ip)
        val now = System.currentTimeMillis()
        return when {
            d.access == Access.BLOCKED -> "Thiết bị này đã bị chặn."
            d.access == Access.ALLOWED -> null
            accessCode.isEmpty() -> "Chủ máy đã tắt vào bằng mã. Hãy nhờ chủ máy duyệt."
            now < d.lockedUntil -> "Sai quá nhiều lần. Thử lại sau ${(d.lockedUntil - now) / 1000 + 1} giây."
            code.trim() != accessCode -> {
                if (++d.failures >= MAX_FAILURES) {
                    d.failures = 0
                    d.lockedUntil = now + LOCK_MS
                }
                "Sai mã truy cập."
            }
            else -> {
                d.failures = 0
                d.access = Access.ALLOWED
                name.trim().take(32).takeIf { it.isNotEmpty() }?.let { d.name = it }
                null
            }
        }
    }

    companion object {
        const val MAX_FAILURES = 5
        const val LOCK_MS = 60_000L
    }
}

fun fmtBytes(n: Long): String = when {
    n < 1024 -> "$n B"
    n < 1024L * 1024 -> String.format(Locale.ROOT, "%.1f KB", n / 1024.0)
    n < 1024L * 1024 * 1024 -> String.format(Locale.ROOT, "%.1f MB", n / 1048576.0)
    else -> String.format(Locale.ROOT, "%.2f GB", n / 1073741824.0)
}

fun fmtSpeed(bytesPerSec: Long): String = "${fmtBytes(bytesPerSec.coerceAtLeast(0))}/s"
