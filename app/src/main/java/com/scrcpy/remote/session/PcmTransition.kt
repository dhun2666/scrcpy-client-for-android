package com.scrcpy.remote.session

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Single-writer view of the playback chunk. Each call resets the range, including after short writes. */
internal class PcmBufferView {
    private var buffer: ByteBuffer? = null

    fun range(data: ByteArray, offset: Int, length: Int): ByteBuffer {
        require(offset >= 0 && length >= 0 && offset <= data.size - length)
        var view = buffer
        if (view == null || view.array() !== data) {
            view = ByteBuffer.wrap(data).order(ByteOrder.nativeOrder())
            buffer = view
        }
        view.limit(offset + length)
        view.position(offset)
        return view
    }
}

/** A short ramp across catch-up/route discontinuities avoids a full-scale sample step. */
internal class PcmTransition(sampleRate: Int, private val channels: Int, private val floatPcm: Boolean) {
    private val rampFrames = (sampleRate * 5 / 1_000).coerceAtLeast(1)
    private val previous = DoubleArray(channels)
    private var remaining = 0
    private val origin = DoubleArray(channels)
    private val sampleBytes = if (floatPcm) 4 else 2
    private val frameBytes = channels * sampleBytes
    private val view = PcmBufferView()

    fun apply(data: ByteArray, length: Int, discontinuity: Boolean) {
        require(length in 0..data.size && length % frameBytes == 0)
        if (discontinuity) {
            previous.copyInto(origin)
            remaining = rampFrames
        }
        if (length == 0) return
        val bytes = view.range(data, 0, length)
        val frames = length / frameBytes
        val fading = minOf(frames, remaining)
        repeat(fading) {
            val mix = (rampFrames - remaining + 1).toDouble() / rampFrames
            repeat(channels) { channel ->
                val position = bytes.position()
                val value = if (floatPcm) bytes.float.toDouble() else bytes.short.toDouble()
                val adjusted = origin[channel] * (1 - mix) + value * mix
                if (floatPcm) bytes.putFloat(position, adjusted.toFloat())
                else bytes.putShort(position, adjusted.toInt().coerceIn(-32768, 32767).toShort())
                previous[channel] = adjusted
            }
            remaining--
        }
        // Steady audio only needs the last frame as the starting point for the next ramp.
        if (frames > fading) {
            bytes.position(length - frameBytes)
            repeat(channels) { channel ->
                previous[channel] = if (floatPcm) bytes.float.toDouble() else bytes.short.toDouble()
            }
        }
    }

    fun reset() {
        previous.fill(0.0)
        origin.fill(0.0)
        remaining = rampFrames
    }
}
