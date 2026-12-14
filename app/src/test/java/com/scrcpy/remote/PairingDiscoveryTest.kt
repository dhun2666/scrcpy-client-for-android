package com.scrcpy.remote

import com.scrcpy.remote.adb.AdbServiceBrowser
import com.scrcpy.remote.adb.DiscoveredAdbService
import com.scrcpy.remote.adb.PairingDiscovery
import com.scrcpy.remote.adb.PairingDiscoveryResult
import com.scrcpy.remote.adb.QrPairingCredentials
import com.scrcpy.remote.adb.ResolvedPairingEndpoint
import com.scrcpy.remote.ui.QrCode
import java.io.Closeable
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingDiscoveryTest {
    @Test fun qrCredentialsUseAndroidWirelessDebuggingFormatAndRedactPasswordInLogs() {
        val creds = QrPairingCredentials.generate()
        assertTrue(creds.serviceName.startsWith("studio-"))
        assertEquals("WIFI:T:ADB;S:${creds.serviceName};P:${creds.password};;", creds.qrPayload)
        assertFalse(creds.toString().contains(creds.password))
        val matrix = QrCode.encode(creds.qrPayload)
        assertEquals(33, matrix.size)
    }

    @Test fun prefersRoutableIpv4OverIpv6AndRejectsLoopbackOrUnspecifiedHosts() {
        assertEquals(
            "192.168.1.44",
            PairingDiscovery.selectPreferredHost(listOf("fe80::1", "/192.168.1.44", "2001:db8::9")),
        )
        assertEquals(
            "2001:db8::9",
            PairingDiscovery.selectPreferredHost(listOf("127.0.0.1", "::1", "0.0.0.0", "2001:db8::9")),
        )
        assertNull(PairingDiscovery.selectPreferredHost(listOf("127.0.0.1", "::1", "0.0.0.0", "::")))
    }

    @Test fun resolvesMatchingPairingEndpointAndClosesBrowser() = runBlocking {
        var closed = false
        var requestedService = ""
        val discovery = PairingDiscovery(
            browserFactory = { expected ->
                requestedService = expected
                AdbServiceBrowser { listener ->
                    listener.onFound("k1")
                    listener.onResolved("k1", DiscoveredAdbService(listOf("fe80::2", "192.0.2.51"), 39123))
                    Closeable { closed = true }
                }
            },
            deadlineMillis = 1_000L,
        )
        val result = discovery.awaitEndpoint("studio-Ab3x9Kp2Qm")
        assertEquals("studio-Ab3x9Kp2Qm", requestedService)
        assertEquals(PairingDiscoveryResult.Found(ResolvedPairingEndpoint("192.0.2.51", 39123)), result)
        assertTrue(closed)
    }

    @Test fun returnsTimedOutWhenNoDeviceScansBeforeDeadline() = runBlocking {
        var closed = false
        val discovery = PairingDiscovery(
            browserFactory = {
                AdbServiceBrowser {
                    Closeable { closed = true }
                }
            },
            deadlineMillis = 30L,
        )
        assertEquals(PairingDiscoveryResult.TimedOut, discovery.awaitEndpoint("studio-timeout"))
        assertTrue(closed)
    }
}
