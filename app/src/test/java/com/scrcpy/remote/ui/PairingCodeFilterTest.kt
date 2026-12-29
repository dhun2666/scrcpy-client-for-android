package com.scrcpy.remote.ui

import com.scrcpy.remote.adb.HostPort
import com.scrcpy.remote.adb.parsePort
import com.scrcpy.remote.adb.validPairingCode
import org.junit.Assert.*
import org.junit.Test

class PairingCodeFilterTest {
    @Test fun onlyAcceptsSixAsciiDigitsWithoutChangingTheCode() {
        assertTrue(validPairingCode("002345"))
        for (bad in listOf("", "12345", "1234567", "12a3-4 5678", " 123456", "１２３４５６", "١2٣٤٥6")) {
            assertFalse(bad, validPairingCode(bad))
        }
    }

    @Test fun rejectsPortsWhichWouldHaveBeenTruncatedOrRewritten() {
        for (bad in listOf("+22", "-22", "0", "65536", "222222", "0 22", "2a2", "４２")) {
            assertNull(bad, parsePort(bad))
            assertNull(bad, HostPort.parse("desk:$bad"))
        }
    }

    @Test fun combinedAddressNeedsAnExplicitUnambiguousPort() {
        assertEquals(HostPort("192.0.2.4", 5555), HostPort.parse("192.0.2.4:5555"))
        assertEquals(HostPort("desk.local", 1), HostPort.parse("desk.local:1"))
        assertEquals(HostPort("2001:db8::1", 65535), HostPort.parse("[2001:db8::1]:65535"))
        assertEquals(HostPort("fe80::1%wlan0", 1122), HostPort.parse("[fe80::1%25wlan0]:1122"))
        for (bad in listOf("host", "host:", "host:22/path", "ssh://host:22", "user@host:22",
            "192.0.2.1:999:123", "2001:db8::1:5555", "[]:123", "[host]:1", "[::1]", "h:12\n")) {
            assertNull(bad, HostPort.parse(bad))
        }
    }
}
