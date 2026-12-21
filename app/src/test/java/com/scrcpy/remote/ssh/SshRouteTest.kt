package com.scrcpy.remote.ssh

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class SshRouteTest {
    private val endpoint = SshEndpoint("mini.local", 22, "user")
    private val device = UsbDevice("usb1", "", "DEVICE", 3)

    @Test fun hostPinsArePerAddressAndPortAcrossUsers() {
        assertEquals(endpoint.pinKey, SshEndpoint("MINI.local.", 22, "another").pinKey)
        assertNotEquals(endpoint.pinKey, endpoint.copy(port = 2222).pinKey)
        assertThrows(IllegalArgumentException::class.java) { endpoint.copy(host = "user@mini.local") }
        assertThrows(IllegalArgumentException::class.java) { endpoint.copy(user = "a\nb") }
    }

    @Test fun onlyOneMirrorCanClaimTheSameRoute() {
        val auth = SshCredentials(byteArrayOf(1), null)
        val route = SshRoute(endpoint, "pin", auth, device)
        val token = SshHandoff.offer(route)
        assertSame(route, SshHandoff.take(token, endpoint.host, endpoint.port))
        assertNull(SshHandoff.take(token, endpoint.host, endpoint.port))
        SshHandoff.discard(token)
        auth.copy().close()
        route.close()
        assertEquals(SshProblem.EXPIRED, assertThrows(SshFailure::class.java) { auth.copy() }.problem)
    }

    @Test fun mismatchedOrAbandonedRouteClearsOwnedSecretsAndCannotBeReplayed() {
        for (discard in listOf(false, true)) {
            val secret = byteArrayOf(2, 3)
            val key = byteArrayOf(4, 5)
            val token = SshHandoff.offer(SshRoute(endpoint, "pin", SshCredentials(secret, key), device))
            if (discard) SshHandoff.discard(token) else assertNull(SshHandoff.take(token, endpoint.host, 2222))
            assertNull(SshHandoff.take(token, endpoint.host, endpoint.port))
            assertArrayEquals(ByteArray(2), key)
            assertArrayEquals(ByteArray(2), secret)
        }
    }
}
