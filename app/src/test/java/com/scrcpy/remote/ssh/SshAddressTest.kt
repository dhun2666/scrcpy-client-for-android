package com.scrcpy.remote.ssh

import com.scrcpy.remote.adb.parsePort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SshAddressTest {
    @Test fun acceptsHostAndCombinedAddressesWithoutInventingAnAccountOrPort() {
        assertEquals(SshAddress("desk.local", null, null), SshAddress.parse("desk.local"))
        assertEquals(SshAddress("192.0.2.8", 2222, null), SshAddress.parse("192.0.2.8:2222"))
        assertEquals(SshAddress("Desk", null, "Me"), SshAddress.parse("Me@Desk"))
        assertEquals(SshAddress("Desk", 22, "Me"), SshAddress.parse("SSH://Me@Desk:22"))
        assertEquals(SshAddress("Desk", 22, "Me"), SshAddress.parse("Me@Desk:22"))
    }

    @Test fun preservesIpv6WordsAndDecodesBracketedZoneExactlyOnce() {
        assertEquals(SshAddress("2001:db8::22", null, null), SshAddress.parse("2001:db8::22"))
        assertEquals(SshAddress("2001:db8::1", 2222, "me"), SshAddress.parse("ssh://me@[2001:db8::1]:2222"))
        assertEquals(SshAddress("fe80::1%en0", 22, null), SshAddress.parse("[fe80::1%25en0]:22"))
        assertEquals(SshAddress("fe80::1%25", null, null), SshAddress.parse("[fe80::1%25]"))
        assertEquals(SshAddress("fe80::1%25en0", null, null), SshAddress.parse("fe80::1%25en0"))
    }

    @Test fun checksEveryPortCharacterWithoutTruncation() {
        for (bad in listOf("", "0", "00000", "65536", "222222", "000022", "2x2", "+22", " 22", "２２")) {
            assertNull(bad, parsePort(bad))
            assertNull(bad, SshAddress.parse("host:$bad"))
        }
        assertEquals(1, parsePort("1"))
        assertEquals(22, parsePort("00022"))
        assertEquals(65535, parsePort("65535"))
    }

    @Test fun rejectsCredentialsAndMalformedInput() {
        for (input in listOf("ssh://user:pass@host", "u:p@host", "ssh://u%3Ap@host", "a@b@host")) {
            assertTrue(input, SshAddress.containsCredentials(input))
            assertNull(input, SshAddress.parse(input))
        }
        for (raw in listOf("", "ssh://", "ssh://@host", "a@", "ssh://2001:db8::1", "[host]:22",
            "[::1]22", "host:22/path", "host?param", "https://host", "ssh://host#tag", "a b@host",
            "ssh://host\n", "host\\folder", "127.0.0.999", "x".repeat(129) + "@host")) {
            assertNull(raw, SshAddress.parse(raw))
        }
    }

    @Test fun preservesHostKeyIdentityRegardlessOfAccount() {
        assertEquals("dns:desk.local:2222", sshPinKey("Desk.LOCAL.", 2222))
        assertEquals(sshPinKey("desk.local", 2222), SshEndpoint("DESK.local", 2222, "owner").pinKey)
        assertFalse(validSshUser("a b"))
        assertTrue(validSshUser("a".repeat(128)))
        assertFalse(validSshUser("a".repeat(129)))
    }

    @Test fun findsUsbDevicesByModelDisplayNameOrSerial() {
        val phone = UsbDevice("AB123", "Pixel_9_Pro", "DEVICE", 42)
        for (query in listOf("", "pixel", "9 pro", "9_PRO", "b12")) assertTrue(phone.matchesSearch(query))
        assertFalse(phone.matchesSearch("tablet"))
    }
}
