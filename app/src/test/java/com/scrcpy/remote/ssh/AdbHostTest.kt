package com.scrcpy.remote.ssh

import com.scrcpy.remote.adb.SyncChannel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbHostTest {
    private class Reply(text: String) : SyncChannel {
        var closed = false
        override val output = ByteArrayOutputStream()
        override val input = object : ByteArrayInputStream(text.toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 2))
        }
        override fun close() { closed = true }
    }

    private fun frame(text: String) = text.toByteArray().size.toString(16).padStart(4, '0') + text

    private fun entry(serial: String, id: String, type: String = "USB", state: String = "DEVICE") =
        """device {
          |  serial: "$serial"
          |  state: $state
          |  model: "Test_Phone"
          |  connection_type: $type
          |  transport_id: $id
          |}
          |""".trimMargin()

    @Test fun oneSnapshotIncludesOnlyRealUsbTransportsAndExplainsUnavailableDevices() {
        val snapshot = entry("ready", "12") + entry("wifi", "13", "SOCKET") +
            entry("locked", "14", state = "UNAUTHORIZED") + entry("gone", "0") +
            entry("bad id", "15") + entry("invalid", "bad") + entry("offline", "16", state = "OFFLINE")
        val response = Reply("OKAY" + frame(snapshot) + "0000")
        val devices = AdbHost { response }.devices()
        assertEquals(frame("host:track-devices-proto-text"), response.output.toString())
        assertTrue(response.closed)
        assertEquals(listOf("ready", "locked", "offline"), devices.map { it.serial })
        assertEquals("Test Phone", devices.first().label)
        assertEquals(listOf(true, false, false), devices.map { it.ready })
    }

    @Test fun aModelWithSpacesIsVisibleAndSearchableInTheLivePicker() {
        val text = entry("ABC", "5").replace("Test_Phone", "Pixel 9 Pro")
        val phone = AdbHost.parseDevices(text).single()
        assertEquals("Pixel 9 Pro", phone.label)
        assertTrue(phone.matchesSearch("9 pro"))
        assertEquals("ABC", AdbHost.parseDevices(text.replace("Pixel 9 Pro", "bad/model")).single().label)
    }

    @Test fun oneLiveChannelReportsApprovalUnplugAndReconnectEvenWithFragmentedFrames() {
        val locked = entry("phone", "5", state = "UNAUTHORIZED")
        val ready = entry("phone", "5") + entry("wifi", "6", type = "SOCKET")
        val response = Reply("OKAY" + frame(locked) + frame(ready) + frame("") + frame(entry("phone", "9")))
        val history = mutableListOf<List<UsbDevice>>()
        assertThrows(java.io.EOFException::class.java) {
            runBlocking {
                AdbHost { response }.watchDevices { list, live ->
                    assertTrue(live)
                    history.add(list)
                }
            }
        }
        assertEquals(listOf(false, true, null, true), history.map { it.singleOrNull()?.ready })
        assertEquals(9L, history.last().single().transportId)
        assertTrue(response.closed)
        assertEquals(frame("host:track-devices-proto-text"), response.output.toString())
    }

    @Test fun liveListOnlyFallsBackOnAnExplicitRefusalAndClosesThePreviousChannel() {
        val refused = Reply("FAIL" + frame("unsupported"))
        val old = Reply("OKAY" + frame("A device usb:1-2 product:p model:Pixel_8 transport_id:44\n"))
        var calls = 0
        val changes = mutableListOf<String>()
        runBlocking {
            AdbHost { if (calls++ == 0) refused else old }.watchDevices { list, live ->
                assertTrue(refused.closed)
                assertFalse(live)
                changes.add(list.single().serial)
            }
        }
        assertEquals(listOf("A"), changes)
        assertEquals(2, calls)
        assertTrue(old.closed)
        assertEquals(frame("host:devices-l"), old.output.toString())
    }

    @Test fun badLiveFrameStopsTrackingWithoutPublishingAnEmptyList() {
        for (badFrame in listOf("0x01", "00", "0008abc")) {
            val reply = Reply("OKAY" + frame(entry("phone", "41")) + badFrame)
            var changes = 0
            assertThrows(IOException::class.java) {
                runBlocking { AdbHost { reply }.watchDevices { list, _ ->
                    assertEquals("phone", list.single().serial)
                    changes++
                } }
            }
            assertEquals(1, changes)
            assertTrue(reply.closed)
        }
    }

    @Test fun fallbackRequiresUsbPathAndTransportId() {
        val typed = Reply("FAIL" + frame("unsupported"))
        val legacy = Reply("OKAY" + frame(
            "A device usb:1-2 product:p model:Pixel_8 transport_id:44\n" +
                "B device model:Wifi transport_id:45\nC device usb:1-2 product:p\n"))
        val responses = mutableListOf(typed, legacy)
        assertEquals(UsbDevice("A", "Pixel_8", "DEVICE", 44),
            AdbHost { responses.removeAt(0) }.devices().single())
        assertEquals(frame("host:devices-l"), legacy.output.toString())
        assertTrue(typed.closed && legacy.closed)
    }

    @Test fun reconnectUsesFreshIdAndRequiresOneReadyCopyOfSelectedSerial() {
        val selected = UsbDevice("A", "", "DEVICE", 7)
        fun select(text: String) = AdbHost { Reply("OKAY" + frame(text)) }.select(selected)
        val current = entry("A", "17")
        assertEquals(17L, select(entry("B", "7") + current).transportId)
        for (text in listOf("", entry("B", "7"), entry("A", "7", "SOCKET"), current + entry("A", "8"))) {
            assertEquals(SshProblem.DEVICE_GONE,
                assertThrows(SshFailure::class.java) { select(text) }.problem)
        }
        assertEquals(SshProblem.DEVICE_NOT_READY,
            assertThrows(SshFailure::class.java) { select(entry("A", "7", state = "OFFLINE")) }.problem)
    }

    @Test fun serviceSelectsOneTransportAndLeavesTheMediaBytesUntouched() {
        val response = Reply("OKAYOKAYpayload")
        val name = "shell:echo héllo"
        AdbHost { response }.service(51, name, 2_000).use {
            assertEquals(frame("host:transport-id:51") + frame(name), response.output.toString("UTF-8"))
            assertEquals("payload", it.input.readBytes().decodeToString())
            assertFalse(response.closed)
        }
        assertTrue(response.closed)
    }

    @Test fun refusedTransportNeverReceivesServiceAndDoesNotLeakHostErrors() {
        val response = Reply("FAIL" + frame("private message"))
        val failure = assertThrows(IOException::class.java) {
            AdbHost { response }.service(1, "sync:", 2_000)
        }
        assertTrue(response.closed)
        assertEquals(frame("host:transport-id:1"), response.output.toString())
        assertFalse(failure.toString().contains("private message"))
    }

    @Test fun malformedOrShortFrameCannotTriggerLegacySelection() {
        for (bad in listOf("OKAYzzzz", "OKAY0010short", "bad!")) {
            val response = Reply(bad)
            assertThrows(IOException::class.java) { AdbHost { response }.devices() }
            assertTrue(response.closed)
            assertEquals(frame("host:track-devices-proto-text"), response.output.toString())
        }
    }
}
