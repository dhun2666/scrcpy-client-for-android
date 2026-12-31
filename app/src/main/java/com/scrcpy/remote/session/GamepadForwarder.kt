package com.scrcpy.remote.session

import android.view.KeyEvent
import com.scrcpy.remote.scrcpy.ControlMessage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

enum class GamepadMode {
    KEYS, UHID, AOA, OFF;

    val usesHid get() = this == UHID || this == AOA
}

internal data class GamepadAxes(
    val x: Float = 0f, val y: Float = 0f, val z: Float = 0f, val rz: Float = 0f,
    val left: Float = 0f, val right: Float = 0f,
    val hatX: Float = 0f, val hatY: Float = 0f,
)

/** Main-thread owner of gamepad state. USB has one pre-registered HID, UHID creates one per pad. */
internal class GamepadForwarder private constructor(
    private val create: (Int) -> Boolean,
    private val report: (Int, ByteArray, Boolean) -> Boolean,
    private val destroy: (Int) -> Unit,
    private val capacity: Int,
) {
    constructor(send: (ControlMessage) -> Boolean) : this(
        { id -> send(ControlMessage.UhidCreate(id, "$NAME $id", DESCRIPTOR)) },
        { id, data, motion -> send(ControlMessage.UhidInput(id, data, motion)) },
        { id -> send(ControlMessage.UhidDestroy(id)) },
        MAX_PADS,
    )

    constructor(usb: UsbGamepadQueue) : this(
        { true }, { _, data, motion -> usb.offer(data, motion) }, {}, 1,
    )

    private class Pad(val id: Int) {
        var buttons = 0
        var axes = GamepadAxes()
        var last = NEUTRAL

        fun report(): ByteArray {
            fun held(bit: Int) = (buttons ushr bit) and 1
            val horizontal = held(RIGHT) - held(LEFT)
            val vertical = held(DOWN) - held(UP)
            val x = if (horizontal != 0) horizontal else hat(axes.hatX)
            val y = if (vertical != 0) vertical else hat(axes.hatY)
            return ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(stick(axes.x)).putShort(stick(axes.y))
                .putShort(stick(axes.z)).putShort(stick(axes.rz))
                .put(trigger(axes.left, held(8))).put(trigger(axes.right, held(9)))
                .putShort(buttons.toShort()).put(HAT[(y + 1) * 3 + x + 1]).array()
        }
    }

    private val pads = mutableMapOf<Int, Pad>()

    fun attach(device: Int) {
        if (device in pads || pads.size >= capacity) return
        val id = (1..capacity).first { candidate -> pads.values.none { it.id == candidate } }
        if (create(id)) pads[device] = Pad(id)
    }

    fun button(device: Int, code: Int, down: Boolean) {
        val bit = when (code) {
            in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_R2 -> code - KeyEvent.KEYCODE_BUTTON_A
            KeyEvent.KEYCODE_BUTTON_SELECT -> 10
            KeyEvent.KEYCODE_BUTTON_START -> 11
            KeyEvent.KEYCODE_BUTTON_MODE -> 12
            KeyEvent.KEYCODE_BUTTON_THUMBL -> 13
            KeyEvent.KEYCODE_BUTTON_THUMBR -> 14
            KeyEvent.KEYCODE_DPAD_UP -> UP
            KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
            KeyEvent.KEYCODE_DPAD_CENTER -> 0
            in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16 -> code - KeyEvent.KEYCODE_BUTTON_1
            else -> return
        }
        if (down) attach(device)
        val pad = pads[device] ?: return
        val mask = 1 shl bit
        pad.buttons = if (down) pad.buttons or mask else pad.buttons and mask.inv()
        publish(pad)
    }

    fun move(device: Int, axes: GamepadAxes) {
        if (capacity == 1 && device !in pads && axes == GamepadAxes()) return
        attach(device)
        val pad = pads[device] ?: return
        pad.axes = axes
        publish(pad)
    }

    private fun publish(pad: Pad) {
        val next = pad.report()
        if (next.contentEquals(pad.last)) return
        // Only replace pure stick motion in the transport queue. Preserve button, hat and trigger edges.
        val motion = (8..12).all { next[it] == pad.last[it] }
        if (report(pad.id, next, motion)) pad.last = next
    }

    fun releaseAll() {
        for (pad in pads.values.toList()) {
            pad.buttons = 0
            pad.axes = GamepadAxes()
            publish(pad)
        }
    }

    fun remove(device: Int) {
        val pad = pads.remove(device) ?: return
        if (!pad.last.contentEquals(NEUTRAL)) report(pad.id, NEUTRAL, false)
        destroy(pad.id)
    }

    fun close() = pads.keys.toList().forEach(::remove)

    companion object {
        const val NAME = "Scrcpy Android Gamepad"
        private const val MAX_PADS = 4
        private const val UP = 16
        private const val DOWN = 17
        private const val LEFT = 18
        private const val RIGHT = 19
        private val NEUTRAL = ByteArray(13)
        fun descriptor() = DESCRIPTOR.copyOf()
        fun neutral() = NEUTRAL.copyOf()
        private val HAT = byteArrayOf(8, 1, 2, 7, 0, 3, 6, 5, 4)

        private fun hat(value: Float) = when {
            value > 0.5f -> 1
            value < -0.5f -> -1
            else -> 0
        }

        private fun stick(value: Float): Short =
            if (value.isFinite()) (value.coerceIn(-1f, 1f) * 32767).roundToInt().toShort() else 0

        private fun trigger(value: Float, pressed: Int): Byte =
            if (value.isFinite() && value > 0f) (value.coerceAtMost(1f) * 255).roundToInt().toByte()
            else (pressed * 255).toByte()

        // Generic Desktop Game Pad. Use Z/Rz for the right stick and Brake/Accelerator
        // for analog triggers to match Android's Generic.kl without a vendor-specific layout.
        private val DESCRIPTOR = intArrayOf(
            0x05, 0x01, 0x09, 0x05, 0xa1, 0x01, // Application
            0x09, 0x30, 0x09, 0x31, 0x09, 0x32, 0x09, 0x35, // X Y Z Rz
            0x16, 0x01, 0x80, 0x26, 0xff, 0x7f, // -32767..32767
            0x75, 16, 0x95, 4, 0x81, 0x02,
            0x05, 0x02, 0x09, 0xc5, 0x09, 0xc4, // Simulation controls, L2 and R2
            0x15, 0, 0x26, 0xff, 0, 0x75, 8, 0x95, 2, 0x81, 0x02,
            0x05, 0x09, 0x19, 1, 0x29, 16, // Buttons 1..16
            0x25, 1, 0x75, 1, 0x95, 16, 0x81, 0x02,
            0x05, 0x01, 0x09, 0x39, // D-pad, clockwise from up, 0 is centered
            0x15, 1, 0x25, 8, 0x75, 4, 0x95, 1, 0x81, 0x42,
            0x81, 0x03, // Four padding bits
            0xc0,
        ).map { it.toByte() }.toByteArray()
    }
}
