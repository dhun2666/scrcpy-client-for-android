package com.scrcpy.remote.session

import java.io.IOException
import kotlinx.coroutines.channels.Channel

/** AOAv2 HID on endpoint zero. Leave the existing USB configuration and ADB session alone. */
internal class AoaGamepad(
    private val transfer: (type: Int, request: Int, value: Int, index: Int, data: ByteArray) -> Int,
) {
    class WrongDevice : IOException()
    class Unsupported : IOException()

    private fun write(request: Int, index: Int = 0, data: ByteArray = byteArrayOf()) {
        if (transfer(0x40, request, HID_ID, index, data) != data.size) throw IOException()
    }

    suspend fun run(serial: String, usbSerial: String?, sendReports: suspend ((ByteArray) -> Unit) -> Unit) {
        if (serial.isBlank() || serial.equals("unknown", true) || serial != usbSerial) throw WrongDevice()
        val version = ByteArray(2)
        if (transfer(0xc0, GET_PROTOCOL, 0, 0, version) != 2 ||
            ((version[0].toInt() and 255) or ((version[1].toInt() and 255) shl 8)) < 2) throw Unsupported()
        val descriptor = GamepadForwarder.descriptor()
        write(REGISTER, descriptor.size)
        try {
            for (offset in descriptor.indices step PACKET) {
                write(DESCRIPTOR, offset, descriptor.copyOfRange(offset, minOf(offset + PACKET, descriptor.size)))
            }
            try {
                sendReports { write(REPORT, data = it) }
            } finally {
                runCatching { write(REPORT, data = GamepadForwarder.neutral()) }
            }
        } finally {
            runCatching { write(UNREGISTER) }
        }
    }

    private companion object {
        const val GET_PROTOCOL = 51
        const val REGISTER = 54
        const val UNREGISTER = 55
        const val DESCRIPTOR = 56
        const val REPORT = 57
        const val HID_ID = 1
        const val PACKET = 64
    }
}

/** A slow USB host may skip intermediate stick positions, never a button release. */
internal class UsbGamepadQueue {
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val reports = ArrayDeque<ByteArray>()
    private var lastWasMotion = false
    private var failure: IOException? = null

    @Synchronized
    fun offer(data: ByteArray, motion: Boolean): Boolean {
        if (failure != null) return false
        if (motion && lastWasMotion && reports.isNotEmpty()) reports.removeLast()
        if (reports.size >= 64) {
            fail()
            return false
        }
        reports.addLast(data.copyOf())
        lastWasMotion = motion
        wake.trySend(Unit)
        return true
    }

    @Synchronized
    fun fail() {
        reports.clear()
        failure = IOException()
        wake.trySend(Unit)
    }

    suspend fun next(): ByteArray {
        while (true) {
            synchronized(this) {
                failure?.let { throw it }
                reports.removeFirstOrNull()?.let { return it }
            }
            wake.receive()
        }
    }
}
