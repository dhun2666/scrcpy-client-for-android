package com.scrcpy.remote.ui

import com.scrcpy.remote.data.DeviceMirroringSettings
import com.scrcpy.remote.data.SavedDevice
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

class DeviceListTest {
    @Test
    fun sortsFavoritesBeforeCaseInsensitiveNames() {
        val devices = listOf(
            device("1", "alpha"),
            device("2", "zulu", favorite = true),
            device("3", "Bravo"),
            device("4", "beta", favorite = true),
            device("5", "ALPINE"),
        )

        assertEquals(listOf("4", "2", "1", "5", "3"), visibleDevices(devices, "").map { it.id })
    }

    @Test
    fun preservesInputOrderForCaseInsensitiveTiesWithinFavoriteGroups() {
        val devices = listOf(
            device("1", "TABLET"),
            device("2", "Tablet", favorite = true),
            device("3", "tablet"),
            device("4", "TABLET", favorite = true),
            device("5", "Tablet"),
        )

        assertEquals(listOf("2", "4", "1", "3", "5"), visibleDevices(devices, "tablet").map { it.id })
    }

    @Test
    fun searchesNamesHostsAndFormattedAddresses() {
        val devices = listOf(
            device("name", "Kitchen display", host = "screen.local"),
            device("host", "Phone", host = "Kitchen.local", port = 4321),
            device("ip", "Spare", host = "192.168.1.20"),
        )

        assertEquals(listOf("name", "host"), visibleDevices(devices, " KITCHEN ").map { it.id })
        assertEquals(listOf("name"), visibleDevices(devices, "DISPLAY").map { it.id })
        assertEquals(listOf("host"), visibleDevices(devices, "kitchen.LOCAL:4321").map { it.id })
        assertEquals(listOf("host"), visibleDevices(devices, "kitchen.local:43").map { it.id })
        assertEquals(listOf("host"), visibleDevices(devices, ":4321").map { it.id })
        assertEquals(listOf("ip"), visibleDevices(devices, "168.1").map { it.id })
    }

    @Test
    fun searchesIpv6HostsAndBracketedAddresses() {
        val ipv6 = device("ipv6", "Tablet", host = "2001:db8::A", port = 37123)
        val devices = listOf(ipv6, device("ipv4", "Phone", host = "192.168.1.20"))

        for (query in listOf("2001:DB8::a", "[2001:db8::a]:37123", "::a", "]:37123")) {
            assertEquals(query, listOf(ipv6), visibleDevices(devices, query))
        }
    }

    @Test
    fun matchesUnicodeNamesIgnoringCaseWithoutDependingOnDefaultLocale() {
        val devices = listOf(
            device("accent", "Écran"),
            device("greek", "Συσκευή"),
            device("korean", "거실 태블릿"),
            device("latin", "DISPLAY", host = "MIRROR.local"),
        )
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(listOf("accent"), visibleDevices(devices, "éCRAN").map { it.id })
            assertEquals(listOf("greek"), visibleDevices(devices, "σΥΣΚΕΥΉ").map { it.id })
            assertEquals(listOf("korean"), visibleDevices(devices, "태블릿").map { it.id })
            assertEquals(listOf("latin"), visibleDevices(devices, "display").map { it.id })
            assertEquals(listOf("latin"), visibleDevices(devices, "mirror.LOCAL").map { it.id })
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun sortsAccentedNamesWithTheirBaseLetters() {
        val devices = listOf(device("1", "Zed"), device("2", "Étoile"), device("3", "alpha"))
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            assertEquals(listOf("3", "2", "1"), visibleDevices(devices, "").map { it.id })
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun blankQueriesIncludeAllDevicesAndUnmatchedQueriesReturnEmpty() {
        val devices = listOf(device("1", "Tablet"), device("2", "Phone"))

        assertEquals(visibleDevices(devices, ""), visibleDevices(devices, " \t\n "))
        assertEquals(emptyList<SavedDevice>(), visibleDevices(devices, "missing"))
        assertEquals(emptyList<SavedDevice>(), visibleDevices(emptyList(), ""))
        assertEquals(emptyList<SavedDevice>(), visibleDevices(emptyList(), "phone"))
    }

    @Test
    fun sortingAndFilteringNeverMutateTheInputList() {
        val devices = mutableListOf(
            device("1", "Zulu"),
            device("2", "Beta", favorite = true),
            device("3", "Alpha"),
        )
        val original = devices.toList()

        val sorted = visibleDevices(devices, "")
        visibleDevices(devices, "alpha")

        assertEquals(original, devices)
        assertNotSame(devices, sorted)
        assertEquals(listOf("2", "3", "1"), sorted.map { it.id })
    }

    @Test fun equivalentIpv6SpellingFindsOnlyTheRequestedPort() {
        val phone = device("1", "Phone", host = "2001:db8::a", port = 37123)
        val devices = listOf(phone, phone.copy(id = "2", port = 5555))
        assertEquals(listOf(phone), visibleDevices(devices, "[2001:0db8:0:0:0:0:0:a]:37123"))
        assertEquals(devices, visibleDevices(devices, "2001:0db8:0:0:0:0:0:a"))
    }

    @Test fun decomposedAndComposedNamesMatchInBothDirections() {
        val devices = listOf(device("1", "Café"), device("2", "Cafe\u0301"))
        assertEquals(devices, visibleDevices(devices, "CAFE\u0301"))
        assertEquals(devices, visibleDevices(devices, "café"))
    }

    @Test fun linkSearchUsesTheEndpointOnlyAndNeverFallsBackToAnInvalidPort() {
        val first = device("1", "Tablet", host = "desk.local", port = 42123)
        val second = first.copy(id = "2", name = "Games", isFavorite = true)
        val devices = listOf(first, second, first.copy(id = "3", port = 5555, name = "Work"))
        for (term in listOf("scrcpy://Desk.local:42123", "desk.local.:42123",
            "scrcpy://connect?host=desk.local&port=42123&name=Work&preset=responsive")) {
            assertEquals(term, listOf(second, first), visibleDevices(devices, term))
        }
        for (bad in listOf("scrcpy://desk.local:65536", "scrcpy://desk.local:bad",
            "scrcpy://connect?host=desk.local&port=42123&port=5555")) {
            assertEquals(bad, emptyList<SavedDevice>(), visibleDevices(devices, bad))
        }
    }

    @Test fun addressSearchDistinguishesInterfacesAndMapsIpv4() {
        val host = device("1", "Desk", host = "fe80::1%en0")
        val other = host.copy(id = "2", host = "fe80::1%EN0")
        val devices = listOf(host, other)
        assertEquals(listOf(host), visibleDevices(devices, "[fe80::1%25en0]:5555"))
        assertEquals(listOf(other), visibleDevices(devices, "fe80::1%EN0"))
        val ip = device("3", "TV", host = "192.0.2.7")
        assertEquals(listOf(ip), visibleDevices(listOf(ip), "[::ffff:192.0.2.7]:5555"))
    }

    @Test fun filtersComposeWithTextSearchAndKeepFavoriteFirst() {
        val first = device("1", "Desk", host = "host.local")
        val custom = first.copy(id = "2", mirroringSettings = DeviceMirroringSettings())
        val favorite = custom.copy(id = "3", isFavorite = true)
        val devices = listOf(first, custom, favorite, device("4", "Phone", favorite = true))
        assertEquals(listOf(favorite), visibleDevices(devices, "Desk", DeviceFilter.FAVORITES))
        assertEquals(listOf(favorite, custom), visibleDevices(devices, "host", DeviceFilter.CUSTOM))
        assertEquals(listOf(first), visibleDevices(devices, "Desk", DeviceFilter.GLOBAL))
        assertEquals(listOf(favorite, first, custom), visibleDevices(devices, "Desk"))
    }

    private fun device(
        id: String,
        name: String,
        favorite: Boolean = false,
        host: String = "$id.local",
        port: Int = 5555,
    ) = SavedDevice(id = id, name = name, host = host, port = port, isFavorite = favorite)
}
