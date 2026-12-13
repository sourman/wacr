package app.wacr.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

class ResilientServerSocketTest {
    /** A listening socket whose accept() always fails at once, like the spin in the field. */
    private class Broken : ServerSocket() {
        override fun accept(): Socket = throw IOException("boom")
    }

    @Test fun backoffDoublesAndCaps() {
        val got = (1..8).map { ResilientServerSocket.backoffMs(it) }
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L, 30000L), got)
        assertEquals(1000L, ResilientServerSocket.backoffMs(0))
    }

    @Test fun failedAcceptSleepsInsteadOfSpinning() {
        val sleeps = ArrayList<Long>()
        var errors = 0
        val s = ResilientServerSocket(factory = { Broken() }, sleep = { sleeps.add(it) }, onError = { _, _, _ -> errors++ })
        s.bind(InetSocketAddress("127.0.0.1", 0))
        repeat(5) { try { s.accept() } catch (_: IOException) { } }
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L), sleeps)
        assertEquals(5, errors)
        s.close()
    }

    @Test fun rebindsAfterRepeatedFailuresAndSkipsWaitOnClose() {
        var made = 0
        var rebinds = 0
        val s = ResilientServerSocket(
            factory = { made++; Broken() },
            sleep = { },
            onRebind = { ok, _ -> if (ok) rebinds++ },
        )
        s.bind(InetSocketAddress("127.0.0.1", 0))
        repeat(3) { try { s.accept() } catch (_: IOException) { } }
        assertEquals(1, rebinds)
        assertEquals(2, made)
        assertFalse(s.isClosed)
        var slept = false
        val t = ResilientServerSocket(factory = { Broken() }, sleep = { slept = true })
        t.bind(InetSocketAddress("127.0.0.1", 0))
        t.close()
        assertTrue(t.isClosed)
        try { t.accept() } catch (_: IOException) { }
        assertFalse(slept)
        s.close()
    }

    @Test fun acceptsRealConnections() {
        val s = ResilientServerSocket()
        s.bind(InetSocketAddress("127.0.0.1", 0))
        val port = s.localPort
        Socket("127.0.0.1", port).use { _ ->
            val c = s.accept()
            c.close()
        }
        assertTrue(s.isBound)
        s.close()
    }

    @Test fun listenAddressWidensSpecificIpv4Only() {
        assertEquals("0.0.0.0", BindHosts.listenAddress("100.83.74.89"))
        assertEquals("0.0.0.0", BindHosts.listenAddress("192.168.1.8"))
        assertEquals("127.0.0.1", BindHosts.listenAddress("127.0.0.1"))
        assertEquals("localhost", BindHosts.listenAddress("localhost"))
        assertEquals("0.0.0.0", BindHosts.listenAddress("0.0.0.0"))
        assertEquals("::1", BindHosts.listenAddress("::1"))
    }
}
