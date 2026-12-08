package io.github.toctiztgt.phatmang

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

class RegistryTest {
    @Test
    fun loginAndPasswordChangeKeepsWhitelistedDevices() {
        val reg = Registry().apply { accessCode = "123456" }

        assertNotNull(reg.login("192.168.49.10", "000000", "Laptop"))
        assertFalse(reg.allowed(reg.devices["192.168.49.10"]!!))

        assertNull(reg.login("192.168.49.10", "123456", "Laptop"))
        val laptop = reg.devices["192.168.49.10"]!!
        assertEquals(Access.ALLOWED, laptop.access)
        assertEquals("Laptop", laptop.name)
        assertTrue(reg.allowed(laptop))

        // Changing the access code must not disconnect or block already-whitelisted devices
        reg.accessCode = "999999"
        assertTrue(reg.allowed(laptop))

        // New device must use the new code
        val phone = reg.touch("192.168.49.11")
        assertFalse(reg.allowed(phone))
        assertNotNull(reg.login("192.168.49.11", "123456", "Phone"))
        assertNull(reg.login("192.168.49.11", "999999", "Phone"))
        assertTrue(reg.allowed(phone))
    }

    @Test
    fun bruteForceLocksAfterMaxFailures() {
        val reg = Registry().apply { accessCode = "123456" }
        repeat(Registry.MAX_FAILURES) {
            assertNotNull(reg.login("192.168.49.20", "wrong", ""))
        }
        val lockedMsg = reg.login("192.168.49.20", "123456", "")
        assertNotNull(lockedMsg)
        assertTrue(lockedMsg!!.contains("giây"))
    }

    @Test
    fun rankedOrdersByTotalBytesDescending() {
        val reg = Registry()
        reg.touch("192.168.49.2").apply { up.set(100); down.set(200) }
        reg.touch("192.168.49.3").apply { up.set(500); down.set(1000) }
        reg.touch("192.168.49.4").apply { up.set(400); down.set(400) }

        assertEquals(
            listOf("192.168.49.3", "192.168.49.4", "192.168.49.2"),
            reg.ranked().map { it.ip },
        )
    }

    @Test
    fun blockingKicksOpenSockets() {
        val reg = Registry()
        val dev = reg.touch("192.168.49.50")
        reg.set(dev.ip, Access.ALLOWED)
        val closed = AtomicBoolean(false)
        dev.open.add(Closeable { closed.set(true) })

        reg.set(dev.ip, Access.BLOCKED)
        assertTrue(closed.get())
        assertFalse(reg.allowed(dev))
    }
}
