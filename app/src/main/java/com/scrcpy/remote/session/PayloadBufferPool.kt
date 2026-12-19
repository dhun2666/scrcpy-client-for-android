package com.scrcpy.remote.session

/**
 * Bounded pool of payload buffers, reused across packets in one stream.
 *
 * The scrcpy reader fills a leased array directly. Sources that supply shared scratch arrays
 * instead copy into a lease before handing the packet to another thread.
 *
 * Recycling is only safe because nothing downstream keeps the array: every consumer copies out of
 * it (into a codec input buffer, the PCM ring, or its own configuration copy) before the packet is
 * released. A buffer handed back here must therefore already be finished with.
 *
 * Capacities are rounded up so that buffers are reusable between packets of similar size rather
 * than only between identical ones; a returned buffer may be larger than the packet it carried,
 * which is why every consumer reads `length` rather than `data.size`.
 */
internal class PayloadBufferPool(private val maxPooledBytes: Int) {
    private val lock = Any()
    private val free = ArrayDeque<ByteArray>()
    private var pooledBytes = 0
    private var closed = false

    /** Buffers currently held for reuse. */
    val size: Int get() = synchronized(lock) { free.size }

    /** Bytes currently held for reuse, which is memory this pool is keeping off the heap's churn. */
    val retainedBytes: Int get() = synchronized(lock) { pooledBytes }

    /** A buffer of at least [length] bytes. Its contents are undefined. */
    fun acquire(length: Int): ByteArray {
        require(length >= 0)
        // Only a buffer of exactly the size class this packet wants. Handing out any buffer that
        // merely fits let a recycled 4 MiB array carry a few hundred bytes, and since the
        // ownership budget charges the payload rather than the array, that oversize was memory
        // nothing accounted for. Matching the class keeps allocation within one block of the
        // payload, so the budget stays an honest bound.
        val capacity = capacityFor(length)
        synchronized(lock) {
            for (index in free.indices) {
                if (free[index].size != capacity) continue
                val buffer = free.removeAt(index)
                pooledBytes -= buffer.size
                return buffer
            }
        }
        return ByteArray(capacity)
    }

    /** Hands [buffer] back. It must not be used again by the caller. */
    fun recycle(buffer: ByteArray) {
        synchronized(lock) {
            if (closed || buffer.size > maxPooledBytes) return
            // A change of resolution can leave the entire pool holding obsolete size classes.
            // Evict the oldest idle buffers so the current packet size can be reused too.
            while (pooledBytes > maxPooledBytes - buffer.size) {
                pooledBytes -= free.removeFirst().size
            }
            free.addLast(buffer)
            pooledBytes += buffer.size
        }
    }

    /** Discard late returns too, e.g. a read unblocked by closing the socket after shutdown. */
    fun close() {
        synchronized(lock) {
            closed = true
            free.clear()
            pooledBytes = 0
        }
    }

    private companion object {
        const val MINIMUM = 4 * 1024
        const val GRANULARITY = 8 * 1024

        /**
         * Rounded up to a block, so similar sizes share a buffer instead of each needing its own.
         *
         * The ownership budget counts payload bytes. Fixed steps bound the unused capacity
         * per packet independently of the size of the payload.
         */
        fun capacityFor(length: Int): Int {
            if (length <= MINIMUM) return MINIMUM
            val blocks = (length + GRANULARITY - 1) / GRANULARITY
            val capacity = blocks * GRANULARITY
            // A payload this large is already bounded by MediaPacketLimits; give it exactly what
            // it asked for rather than overflowing into a negative capacity.
            return if (capacity <= 0) length else capacity
        }
    }
}
