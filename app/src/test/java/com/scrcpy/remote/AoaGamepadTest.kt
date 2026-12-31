package com.scrcpy.remote

import android.view.KeyEvent
import com.scrcpy.remote.session.AoaGamepad
import com.scrcpy.remote.session.GamepadAxes
import com.scrcpy.remote.session.GamepadForwarder
import com.scrcpy.remote.session.UsbGamepadQueue
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class AoaGamepadTest {
    private data class Request(val type: Int, val code: Int, val id: Int, val index: Int, val data: ByteArray)
    private val calls = mutableListOf<Request>()
    private fun target(version: Int = 2, short: Int = -1) = AoaGamepad { type, code, id, index, data ->
        calls += Request(type, code, id, index, data.copyOf())
        if (code == 51) data[0] = version.toByte()
        if (code == short) data.size - 1 else data.size
    }

    @Test fun usbTargetMustMatchBeforeAnyVendorRequest() {
        for ((expected, actual) in listOf("A" to null, "A" to "B", "" to "", "unknown" to "unknown")) {
            assertThrows(AoaGamepad.WrongDevice::class.java) {
                runBlocking { target().run(expected, actual) { fail() } }
            }
        }
        assertTrue(calls.isEmpty())
    }

    @Test fun unsupportedAndShortProtocolResponsesNeverRegister() {
        for (device in listOf(target(version = 1), target(short = 51))) {
            assertThrows(AoaGamepad.Unsupported::class.java) {
                runBlocking { device.run("A", "A") { fail() } }
            }
        }
        assertEquals(listOf(51, 51), calls.map { it.code })
    }

    @Test fun usesEndpointZeroAndUploadsDescriptorInOrderBeforeInput() = runBlocking {
        val press = ByteArray(13).apply { this[10] = 1 }
        target().run("A", "A") { it(press) }
        assertEquals(listOf(51, 54, 56, 56, 57, 57, 55), calls.map { it.code })
        assertEquals(0xc0, calls.first().type)
        assertEquals(0, calls.first().id)
        assertEquals(2, calls.first().data.size)
        assertTrue(calls.drop(1).all { it.type == 0x40 && it.id == 1 })
        val descriptor = GamepadForwarder.descriptor()
        assertEquals(descriptor.size, calls[1].index)
        assertEquals(0, calls[2].index)
        assertEquals(64, calls[3].index)
        assertArrayEquals(descriptor, calls[2].data + calls[3].data)
        assertArrayEquals(press, calls[4].data)
        assertArrayEquals(ByteArray(13), calls[5].data)
    }

    @Test fun partialDescriptorOrReportUnregistersTheDevice() {
        for (code in listOf(56, 57)) {
            calls.clear()
            assertThrows(IOException::class.java) {
                runBlocking { target(short = code).run("A", "A") { it(ByteArray(13)) } }
            }
            assertEquals(55, calls.last().code)
            if (code == 56) assertFalse(calls.any { it.code == 57 })
        }
    }

    @Test fun cancellationLiftsHeldButtonsBeforeUnregistering() = runBlocking {
        val ready = CompletableDeferred<Unit>()
        val job = launch {
            target().run("A", "A") { send ->
                send(ByteArray(13) { 1 })
                ready.complete(Unit)
                awaitCancellation()
            }
        }
        ready.await()
        job.cancelAndJoin()
        assertEquals(listOf(57, 55), calls.takeLast(2).map { it.code })
        assertArrayEquals(ByteArray(13), calls[calls.lastIndex - 1].data)
    }

    @Test fun onePadOwnsUsbUntilRemovalAndStickCoalescingPreservesEdges() = runBlocking {
        val queue = UsbGamepadQueue()
        val pads = GamepadForwarder(queue)
        pads.move(2, GamepadAxes())
        pads.button(1, KeyEvent.KEYCODE_BUTTON_A, true)
        pads.button(2, KeyEvent.KEYCODE_BUTTON_B, true)
        repeat(100) { pads.move(1, GamepadAxes(x = (it + 1) / 100f)) }
        pads.remove(1)
        pads.button(2, KeyEvent.KEYCODE_BUTTON_B, true)
        pads.releaseAll()
        withTimeout(2000) {
            assertEquals(1, queue.next()[10].toInt())
            val held = queue.next()
            assertEquals(127, held[1].toInt())
            assertEquals(1, held[10].toInt())
            assertArrayEquals(ByteArray(13), queue.next())
            assertEquals(2, queue.next()[10].toInt())
            assertArrayEquals(ByteArray(13), queue.next())
        }
    }

    @Test fun backlogOrDetachStopsInputInsteadOfReplayingStaleButtons() {
        val queue = UsbGamepadQueue()
        repeat(64) { assertTrue(queue.offer(ByteArray(13), false)) }
        assertFalse(queue.offer(ByteArray(13), false))
        assertThrows(IOException::class.java) { runBlocking { queue.next() } }
        val detached = UsbGamepadQueue()
        detached.fail()
        assertThrows(IOException::class.java) { runBlocking { detached.next() } }
    }
}
