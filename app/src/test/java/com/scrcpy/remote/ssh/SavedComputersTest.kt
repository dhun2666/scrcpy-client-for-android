package com.scrcpy.remote.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedComputersTest {
    private val mac = SshEndpoint("mini.local", 22, "owner")

    @Test fun preferencesOnlyContainAddressPortAndAccount() {
        val raw = SavedComputers.encode(listOf(mac))
        assertEquals("""[{"host":"mini.local","port":22,"user":"owner"}]""", raw)
        assertEquals(listOf(mac), SavedComputers.decode(raw))
    }

    @Test fun matchingIgnoresDnsCaseButKeepsAccountsAndPortsSeparate() {
        val alternate = mac.copy(host = "MINI.local.")
        val other = mac.copy(user = "Owner")
        val custom = mac.copy(port = 2222)
        assertTrue(SavedComputers.matches(mac, alternate))
        assertFalse(SavedComputers.matches(mac, other))
        assertFalse(SavedComputers.matches(mac, custom))
        val raw = SavedComputers.encode(listOf(mac, alternate, other, custom))
        assertEquals(listOf(mac, other, custom), SavedComputers.decode(raw))
    }

    @Test fun corruptOrInvalidEntriesAreRejected() {
        for (bad in listOf(null, "not json", "[]", """[{"host":"bad host","port":22,"user":"a"}]""",
            """[{"host":"host","port":70000,"user":"a"}]""",
            """[{"host":"host","port":22,"user":"","password":"x"}]""")) {
            assertTrue(SavedComputers.decode(bad).isEmpty())
        }
    }

    @Test fun oneDamagedEntryDoesNotHideOtherSavedComputers() {
        val next = mac.copy(user = "another")
        val valid = SavedComputers.encode(listOf(mac, next)).removeSurrounding("[", "]")
        for (bad in listOf("null", "42", "{}", """{"host":"bad host","port":22,"user":"me"}""",
            """{"host":"other","port":22,"user":"me","password":"x"}""")) {
            assertEquals(listOf(mac, next), SavedComputers.decode("[$bad,$valid]"))
        }
    }

    @Test fun nicknameIsSearchableButNeverPartOfTheHostOrAccountIdentity() {
        val named = mac.copy(nickname = "Studio desk")
        assertEquals(listOf(named), SavedComputers.decode(SavedComputers.encode(listOf(named, mac))))
        assertEquals(named.pinKey, mac.pinKey)
        assertTrue(SavedComputers.matches(named, mac))
        for (query in listOf("STUDIO", " desk ", "Owner@Mini", ":22", "LOCAL", "")) {
            assertTrue(query, SavedComputers.matchesSearch(named, query))
        }
        assertFalse(SavedComputers.matchesSearch(named, "laptop"))
        assertTrue(SavedComputers.validNickname("a".repeat(48)))
        for (invalid in listOf("a".repeat(49), "x\ny", "desk\u202e")) {
            assertThrows(IllegalArgumentException::class.java) { named.copy(nickname = invalid) }
        }
    }

    @Test fun limitNeverSilentlyEvictsAnExistingHost() {
        val entries = List(SavedComputers.LIMIT) { mac.copy(user = "user$it") }
        assertEquals(entries, SavedComputers.decode(SavedComputers.encode(entries)))
        assertThrows(IllegalArgumentException::class.java) { SavedComputers.encode(entries + mac) }
    }
}
