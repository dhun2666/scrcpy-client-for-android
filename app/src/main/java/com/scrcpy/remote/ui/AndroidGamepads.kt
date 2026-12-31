package com.scrcpy.remote.ui

import android.hardware.input.InputManager
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.scrcpy.remote.session.GamepadAxes
import com.scrcpy.remote.session.GamepadForwarder
import com.scrcpy.remote.session.GamepadMode
import com.scrcpy.remote.session.MirrorViewModel
import kotlin.math.abs

/** Translate Android input only while the mirror owns focus. Never reflect our own loopback UHID. */
internal class AndroidGamepads(private val model: MirrorViewModel) : InputManager.InputDeviceListener {
    private fun controller(device: InputDevice) = !device.isVirtual &&
        !device.name.startsWith(GamepadForwarder.NAME) &&
        (device.supportsSource(InputDevice.SOURCE_GAMEPAD) || device.supportsSource(InputDevice.SOURCE_JOYSTICK))

    fun attachConnected() {
        // For AOA, let the first controller actually used own the single USB slot.
        if (model.gamepadMode.value != GamepadMode.UHID) return
        val pads = model.liveGamepads ?: return
        for (id in InputDevice.getDeviceIds()) {
            if (InputDevice.getDevice(id)?.let(::controller) == true) pads.attach(id)
        }
    }

    override fun onInputDeviceAdded(deviceId: Int) {
        if (model.gamepadMode.value == GamepadMode.UHID &&
            InputDevice.getDevice(deviceId)?.let(::controller) == true) model.liveGamepads?.attach(deviceId)
    }

    override fun onInputDeviceChanged(deviceId: Int) {
        if (InputDevice.getDevice(deviceId)?.let(::controller) == true) onInputDeviceAdded(deviceId)
        else model.removeGamepad(deviceId)
    }

    override fun onInputDeviceRemoved(deviceId: Int) = model.removeGamepad(deviceId)

    /** Intercept before Compose can interpret a gamepad press as focus navigation or a click. */
    fun key(event: KeyEvent, remote: Boolean): Boolean {
        val mode = model.gamepadMode.value
        if (mode == GamepadMode.KEYS || !isGamepadKey(event)) return false
        if (!remote) return false
        if (mode.usesHid && event.device?.name?.startsWith(GamepadForwarder.NAME) != true) {
            val pads = model.liveGamepads ?: return true
            when (event.action) {
                KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) pads.button(event.deviceId, event.keyCode, true)
                KeyEvent.ACTION_UP -> pads.button(event.deviceId, event.keyCode, false)
            }
        }
        return true
    }

    fun motion(event: MotionEvent, remote: Boolean): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || !remote) return false
        if (model.gamepadMode.value == GamepadMode.KEYS) return false
        val pads = model.liveGamepads ?: return true
        val device = event.device
        if (device?.name?.startsWith(GamepadForwarder.NAME) == true) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_CANCEL -> pads.remove(event.deviceId)
            MotionEvent.ACTION_MOVE -> {
                // A short D-pad press can start and end in one Android batch.
                for (index in 0..event.historySize) pads.move(event.deviceId, axes(event, index))
            }
        }
        return true
    }

    companion object {
        fun isGamepadKey(event: KeyEvent): Boolean {
            if (KeyEvent.isGamepadButton(event.keyCode)) return true
            if (event.keyCode !in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER) return false
            return event.isFromSource(InputDevice.SOURCE_GAMEPAD) ||
                event.isFromSource(InputDevice.SOURCE_JOYSTICK) ||
                event.device?.supportsSource(InputDevice.SOURCE_GAMEPAD) == true ||
                event.device?.supportsSource(InputDevice.SOURCE_JOYSTICK) == true
        }

        internal fun axes(event: MotionEvent, index: Int = event.historySize): GamepadAxes {
            val device = event.device
            fun axis(code: Int, fallback: Int? = null): Float {
                val range = device?.getMotionRange(code, event.source)
                val use = if (range == null && fallback != null &&
                    device?.getMotionRange(fallback, event.source) != null) fallback else code
                val value = if (index == event.historySize) event.getAxisValue(use)
                    else event.getHistoricalAxisValue(use, index)
                val flat = device?.getMotionRange(use, event.source)?.flat ?: 0f
                return if (abs(value) > flat) value else 0f
            }
            return GamepadAxes(
                axis(MotionEvent.AXIS_X), axis(MotionEvent.AXIS_Y),
                axis(MotionEvent.AXIS_Z, MotionEvent.AXIS_RX), axis(MotionEvent.AXIS_RZ, MotionEvent.AXIS_RY),
                maxOf(axis(MotionEvent.AXIS_LTRIGGER), axis(MotionEvent.AXIS_BRAKE)),
                maxOf(axis(MotionEvent.AXIS_RTRIGGER), axis(MotionEvent.AXIS_GAS)),
                axis(MotionEvent.AXIS_HAT_X), axis(MotionEvent.AXIS_HAT_Y),
            )
        }
    }
}
