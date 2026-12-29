package com.scrcpy.remote

import android.view.KeyEvent
import com.scrcpy.remote.scrcpy.ControlMessage
import com.scrcpy.remote.session.GamepadAxes
import com.scrcpy.remote.session.GamepadForwarder
import org.junit.Assert.*
import org.junit.Test

class GamepadForwarderTest {
    private val frames = mutableListOf<ControlMessage>()
    private val pads = GamepadForwarder { frames.add(it) }

    private fun report() = (frames.last() as ControlMessage.UhidInput).toByteArray().drop(5).map { it.toInt() and 255 }

    @Test fun uhidHeadersUseNetworkOrderAndPayloadSnapshots() {
        val bytes = byteArrayOf(7, 8)
        val create = ControlMessage.UhidCreate(258, "Pad", bytes)
        val input = ControlMessage.UhidInput(258, bytes)
        bytes.fill(0)
        assertArrayEquals(byteArrayOf(12, 1, 2, 0, 0, 1, 2, 3, 80, 97, 100, 0, 2, 7, 8), create.toByteArray())
        assertArrayEquals(byteArrayOf(13, 1, 2, 0, 2, 7, 8), input.toByteArray())
        assertArrayEquals(byteArrayOf(14, 1, 2), ControlMessage.UhidDestroy(258).toByteArray())
        assertThrows(IllegalArgumentException::class.java) { ControlMessage.UhidDestroy(65536) }
        assertThrows(IllegalArgumentException::class.java) { ControlMessage.UhidInput(1, ByteArray(4097)) }
        assertThrows(IllegalArgumentException::class.java) { ControlMessage.UhidCreate(-1, "pad", bytes) }
    }

    @Test fun reportsUseLittleEndianSticksClampedTriggersAndEightWayHat() {
        pads.move(71, GamepadAxes(-2f, 1f, Float.NaN, 0.5f, 0.5f, 2f, 1f, -1f))
        assertEquals(listOf(1, 128, 255, 127, 0, 0, 0, 64, 128, 255, 0, 0, 2), report())
        assertFalse((frames.last() as ControlMessage.UhidInput).motionOnly)
        pads.move(71, GamepadAxes(left = 0.5f, right = 1f, hatX = 1f, hatY = -1f))
        assertTrue((frames.last() as ControlMessage.UhidInput).motionOnly)
        pads.releaseAll()
        assertEquals(List(13) { 0 }, report())
        assertFalse((frames.last() as ControlMessage.UhidInput).motionOnly)
    }

    @Test fun pressesSurviveMotionAndIndependentDeviceUpdates() {
        pads.button(87, KeyEvent.KEYCODE_BUTTON_A, true)
        pads.button(87, KeyEvent.KEYCODE_BUTTON_X, true)
        pads.button(87, KeyEvent.KEYCODE_BUTTON_THUMBR, true)
        pads.button(87, KeyEvent.KEYCODE_DPAD_LEFT, true)
        pads.button(87, KeyEvent.KEYCODE_DPAD_DOWN, true)
        pads.button(87, KeyEvent.KEYCODE_BUTTON_R2, true)
        pads.move(87, GamepadAxes(y = -1f))
        assertEquals(listOf(0, 255, 9, 66, 6), report().takeLast(5))
        pads.button(108, KeyEvent.KEYCODE_BUTTON_B, true)
        assertEquals(2, (frames.last() as ControlMessage.UhidInput).id)
        assertEquals(listOf(0, 0, 2, 0, 0), report().takeLast(5))
        pads.button(87, KeyEvent.KEYCODE_BUTTON_X, false)
        assertEquals(1, (frames.last() as ControlMessage.UhidInput).id)
        assertEquals(listOf(0, 255, 1, 66, 6), report().takeLast(5))
        pads.remove(87)
        assertEquals(ControlMessage.UhidDestroy(1), frames.last())
        assertEquals(List(13) { 0.toByte() }, frames[frames.lastIndex - 1].toByteArray().drop(5))
        pads.close()
        assertEquals(ControlMessage.UhidDestroy(2), frames.last())
    }

    @Test fun ignoresOrphanUpsRepeatsUnknownKeysAndUnchangedReports() {
        pads.button(1, KeyEvent.KEYCODE_BUTTON_A, false)
        pads.button(1, KeyEvent.KEYCODE_VOLUME_UP, true)
        assertTrue(frames.isEmpty())
        repeat(4) {
            pads.attach(1)
            pads.button(1, KeyEvent.KEYCODE_BUTTON_A, true)
            pads.move(1, GamepadAxes())
        }
        assertEquals(2, frames.size)
        pads.releaseAll()
        pads.button(1, KeyEvent.KEYCODE_BUTTON_A, false)
        assertEquals(3, frames.size)
        assertEquals(List(13) { 0 }, report())
    }

    @Test fun supportsFourPadsWithoutSharingSlotsAndReusesFreedIds() {
        repeat(6) { pads.attach(100 + it) }
        assertEquals(listOf(1, 2, 3, 4), frames.map { (it as ControlMessage.UhidCreate).id })
        pads.remove(102)
        pads.attach(105)
        assertEquals(3, (frames.last() as ControlMessage.UhidCreate).id)
        pads.close()
        assertEquals(5, frames.filterIsInstance<ControlMessage.UhidDestroy>().size)
    }

    @Test fun rejectedCreationNeverLeaksReportsIntoAnotherSlot() {
        val blocked = GamepadForwarder { frames += it; false }
        blocked.button(5, KeyEvent.KEYCODE_BUTTON_B, true)
        blocked.move(5, GamepadAxes(x = 0.25f))
        blocked.close()
        assertEquals(2, frames.size)
        assertTrue(frames.all { it is ControlMessage.UhidCreate })
    }
}
