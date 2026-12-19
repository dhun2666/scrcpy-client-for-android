package com.scrcpy.remote.session

/**
 * How long frames are taking to get from the network to the screen.
 *
 * Reported in milliseconds. A median says what the session normally feels like; the 95th percentile
 * and the worst case say how bad the occasional frame gets, which is what a user actually notices.
 */
data class LatencyStats(
    val samples: Int = 0,
    val medianMillis: Int = 0,
    val p95Millis: Int = 0,
    val worstMillis: Int = 0,
    /**
     * The 95th percentile of the part spent *before* the decoder accepted the frame.
     *
     * Reported separately because the two halves have different cures. Time before the decoder is
     * a backlog — the stream is arriving faster than this device can decode it, and the answer is
     * a lower bit rate, resolution or frame rate. Time after it is decode and present cost, and
     * the answer is a different encoder or fewer pixels. Without the split the two are
     * indistinguishable, and the same total sends a user looking in the wrong place.
     */
    val intakeP95Millis: Int = 0,
) {
    val hasSamples: Boolean get() = samples > 0
}

/**
 * Times frames from arrival to the moment they reach the surface.
 *
 * The app could measure how *many* frames it handled but never how *long* any of them took, so every
 * judgement about latency — including the ones that shaped this code — rested on reading it rather
 * than running it. This closes that gap for the part the client controls.
 *
 * Receipt time is carried by the pump's owned packet, not indexed here while it waits for input.
 * Submitted frames are matched by codec epoch and presentation timestamp; their entries remain
 * bounded and evicted oldest-first if a render callback never arrives.
 */
internal class FrameLatencyMeter(private val windowNanos: Long = DEFAULT_WINDOW_NANOS) {

    // Keep the active prefix in submission order. Recycle its slots on render or eviction.
    // Search backwards because most callbacks correspond to one of the newest submissions.
    private class Pending {
        var epoch = 0L
        var ptsUs = 0L
        var received = 0L
        var queued = 0L
    }

    private val pending = Array(MAX_PENDING) { Pending() }
    private var pendingCount = 0
    private val renderedAt = LongArray(MAX_SAMPLES)
    private val elapsed = LongArray(MAX_SAMPLES)
    private val intake = LongArray(MAX_SAMPLES)
    private var next = 0
    private var sampleCount = 0

    // Sort copies so a percentile calculation never breaks the timestamp pairing.
    private val elapsedTimes = LongArray(MAX_SAMPLES)
    private val intakeTimes = LongArray(MAX_SAMPLES)
    private var cachedStats: LatencyStats? = null
    private var cachedAt = 0L
    private var validFor = 0L

    private fun findPending(epoch: Long, ptsUs: Long): Int {
        for (i in pendingCount - 1 downTo 0) {
            if (pending[i].epoch == epoch && pending[i].ptsUs == ptsUs) return i
        }
        return -1
    }

    private fun removePending(index: Int): Pending {
        val frame = pending[index]
        if (index < pendingCount - 1) pending.copyInto(pending, index, index + 1, pendingCount)
        pending[--pendingCount] = frame
        return frame
    }

    /** The packet's original receipt stamp survives retries before the decoder accepts it. */
    @Synchronized
    fun arrived(ptsUs: Long, nanoTime: Long, receivedNanos: Long = nanoTime, codecEpoch: Long = 0) {
        val duplicate = findPending(codecEpoch, ptsUs)
        if (duplicate >= 0) removePending(duplicate)
        else if (pendingCount == MAX_PENDING) removePending(0)
        val frame = pending[pendingCount++]
        frame.epoch = codecEpoch
        frame.ptsUs = ptsUs
        frame.received = receivedNanos
        frame.queued = nanoTime
    }

    @Synchronized
    fun rendered(ptsUs: Long, nanoTime: Long, codecEpoch: Long = 0) {
        val index = findPending(codecEpoch, ptsUs)
        if (index < 0) return
        val frame = removePending(index)
        val duration = nanoTime - frame.received
        if (duration !in 0L..MAX_PLAUSIBLE_NANOS) return
        renderedAt[next] = nanoTime
        elapsed[next] = duration
        intake[next] = (frame.queued - frame.received).coerceIn(0, duration)
        next = (next + 1) % MAX_SAMPLES
        if (sampleCount < MAX_SAMPLES) sampleCount++
        cachedStats = null
    }

    @Synchronized
    fun reset() {
        pendingCount = 0
        sampleCount = 0
        next = 0
        cachedStats = null
    }

    @Synchronized
    fun snapshot(nanoTime: Long): LatencyStats {
        cachedStats?.let { if (nanoTime - cachedAt in 0L until validFor) return it }
        // Callbacks can be delayed or reordered. Check each render time independently.
        // A newer frame may have arrived after the caller read the clock.
        var count = 0
        var lifetime = Long.MAX_VALUE
        for (i in 0 until sampleCount) {
            val age = nanoTime - renderedAt[i]
            if (age < 0) {
                lifetime = minOf(lifetime, -age)
            } else if (age < windowNanos) {
                lifetime = minOf(lifetime, windowNanos - age)
                elapsedTimes[count] = elapsed[i]
                intakeTimes[count] = intake[i]
                count++
            }
        }
        cachedAt = nanoTime
        validFor = lifetime
        if (count == 0) return EMPTY.also { cachedStats = it }
        elapsedTimes.sort(0, count)
        intakeTimes.sort(0, count)
        val p95 = percentileIndex(count, 95)
        return LatencyStats(
            samples = count,
            medianMillis = millis(elapsedTimes[count / 2]),
            p95Millis = millis(elapsedTimes[p95]),
            worstMillis = millis(elapsedTimes[count - 1]),
            intakeP95Millis = millis(intakeTimes[p95]),
        ).also { cachedStats = it }
    }

    companion object {
        private val EMPTY = LatencyStats()
        /** Rounded rather than truncated: 1.6 ms reported as 1 would flatter the result. */
        fun millis(nanos: Long): Int = ((nanos + 500_000L) / 1_000_000L).toInt()

        /**
         * Zero-based index of the [percentile] value among [size] sorted samples, by nearest rank.
         *
         * Nearest rank is `ceil(p/100 * n)`, counting from one. Taking the floor instead — which
         * this did at first — lands one sample too high, so a window of a hundred frames reported
         * its 96th slowest as the 95th percentile, and a window of twenty reported its worst.
         * An instrument that exists to be trusted cannot round in the flattering direction.
         */
        fun percentileIndex(size: Int, percentile: Int): Int {
            if (size <= 0) return 0
            val rank = (size * percentile + 99) / 100
            return (rank - 1).coerceIn(0, size - 1)
        }

        private const val DEFAULT_WINDOW_NANOS = 5_000_000_000L
        private const val MAX_PENDING = 64
        private const val MAX_SAMPLES = 512

        /** Beyond this the pairing is not believable, so the sample is discarded rather than shown. */
        private const val MAX_PLAUSIBLE_NANOS = 10_000_000_000L
    }
}
