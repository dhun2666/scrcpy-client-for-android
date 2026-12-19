package com.scrcpy.remote.session

import java.util.concurrent.atomic.AtomicLong
import java.util.function.LongSupplier

data class VideoFrameStats(
    val receivedFps: Int = 0,
    val decodedFps: Int = 0,
    val surfaceFps: Int = 0,
    val receivedFrames: Long = 0,
    val decodedFrames: Long = 0,
    val presentedFrames: Long = 0,
    val skippedFrames: Long = 0,
    val surfaceFrames: Long = 0,
    /** Kilobits from the same one-second window as receivedFps, capped at 512 packets. */
    val receivedKbps: Int = 0,
)

internal class VideoFrameMeter(private val clock: LongSupplier = LongSupplier(System::nanoTime)) {
    private val received = FrameWindow(trackBytes = true)
    private val decoded = FrameWindow()
    private val surface = FrameWindow()
    private val presented = AtomicLong()
    private val skipped = AtomicLong()

    fun received(size: Int = 0) = received.record(clock.asLong, size.coerceAtLeast(0))
    fun decoded() = decoded.record(clock.asLong)
    fun presented() { presented.incrementAndGet() }
    fun skipped() { skipped.incrementAndGet() }
    fun rendered(nanoTime: Long) = surface.record(nanoTime)

    fun snapshot(): VideoFrameStats {
        val timestamp = clock.asLong
        val incoming = received.snapshot(timestamp)
        val output = decoded.snapshot(timestamp)
        val rendered = surface.snapshot(timestamp)
        return VideoFrameStats(incoming.fps, output.fps, rendered.fps,
            incoming.total, output.total, presented.get(), skipped.get(), rendered.total, incoming.kbps)
    }

    private data class Reading(val fps: Int, val total: Long, val kbps: Int)

    /** Store at most 512 recent timestamps. Only the input stream needs packet sizes. */
    private class FrameWindow(trackBytes: Boolean = false) {
        private val times = LongArray(CAPACITY)
        private val sizes = if (trackBytes) IntArray(CAPACITY) else null
        private var first = 0
        private var count = 0
        private var total = 0L

        @Synchronized fun record(time: Long, bytes: Int = 0) {
            total++
            if (count == CAPACITY) {
                first = (first + 1) % CAPACITY
                count--
            }
            val next = (first + count) % CAPACITY
            times[next] = time
            sizes?.set(next, bytes)
            count++
        }

        @Synchronized fun snapshot(time: Long): Reading {
            // Render callbacks can arrive late and a frame can arrive after the snapshot's
            // clock read. Apply the same one-second interval to both frame and byte counts.
            var frames = 0
            var bytes = 0L
            for (offset in 0 until count) {
                val index = (first + offset) % CAPACITY
                if (time - times[index] in 0 until SECOND_NANOS) {
                    frames++
                    if (sizes != null) bytes += sizes[index]
                }
            }
            return Reading(frames, total, (bytes * 8 / 1000).toInt())
        }

        private companion object {
            const val CAPACITY = 512
            const val SECOND_NANOS = 1_000_000_000L
        }
    }
}
