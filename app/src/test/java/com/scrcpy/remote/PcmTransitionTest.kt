package com.scrcpy.remote

import com.scrcpy.remote.session.PcmPlaybackBuffer
import com.scrcpy.remote.session.PcmBufferView
import com.scrcpy.remote.session.PcmTransition
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PcmTransitionTest {
    @Test fun audioWriteViewResetsPositionsAndLimitsAfterShortWritesAndArrayChanges() {
        val view = PcmBufferView()
        val data = ByteArray(12) { it.toByte() }
        val buffer = view.range(data, 0, 8)
        buffer.position(4)
        val tail = view.range(data, 4, 4)
        assertSame(buffer, tail)
        assertEquals(4, tail.remaining())
        assertEquals(4, tail.get().toInt())
        assertEquals(12, view.range(data, 0, 12).remaining())
        val replacement = byteArrayOf(42)
        assertSame(replacement, view.range(replacement, 0, 1).array())
        assertThrows(IllegalArgumentException::class.java) { view.range(data, 11, 2) }
    }

    @Test fun steadyFloatPlaybackPreservesTheExactSampleBitsAndReadsOnlyTheValidPrefix() {
        val transition = PcmTransition(1_000, 2, true)
        val chunk = floats(-0.0f, 0.0f, 0.25f, -0.5f, 0.95f, -0.9f)
        val original = chunk.clone()
        transition.apply(chunk, 16, false)
        assertArrayEquals(original, chunk)
        val ramp = floats(0f, 0f)
        transition.apply(ramp, ramp.size, true)
        assertArrayEquals(floats(0.2f, -0.4f), ramp)
    }

    @Test fun aCompletedRampUsesTheLastSteadyFrameAsTheNextOrigin() {
        val transition = PcmTransition(1_000, 1, false)
        val chunk = shorts(500, 500, 500, 500, 500, 700, 900, 999)
        transition.apply(chunk, chunk.size - 2, true)
        assertArrayEquals(shorts(100, 200, 300, 400, 500, 700, 900, 999), chunk)
        val next = shorts(0)
        transition.apply(next, 0, true)
        transition.apply(next, next.size, false)
        assertArrayEquals(shorts(720), next)
    }

    @Test fun reusingTheSameArrayNeverReadsAnOldTailOrKeepsAnOldLimit() {
        val transition = PcmTransition(1_000, 1, false)
        val chunk = shorts(100, 200, 300, 400, 500, 600)
        transition.apply(chunk, 2, false)
        transition.apply(chunk, chunk.size, false)
        val next = shorts(0)
        transition.apply(next, 2, true)
        assertArrayEquals(shorts(480), next)
    }

    @Test fun skippedStereoIntegerSamplesRampWithoutSwappingChannels() {
        val transition = PcmTransition(1_000, 2, false)
        val before = shorts(10_000, -10_000)
        transition.apply(before, before.size, false)
        val after = shorts(*IntArray(12) { if (it % 2 == 0) -10_000 else 10_000 })
        transition.apply(after, after.size, true)
        val result = ByteBuffer.wrap(after).order(ByteOrder.nativeOrder()).asShortBuffer()
        assertEquals(6_000, result[0].toInt())
        assertEquals(-6_000, result[1].toInt())
        assertEquals(-10_000, result[8].toInt())
        assertEquals(10_000, result[9].toInt())
    }

    @Test fun floatRampContinuesAcrossChunksAndResetStartsFromSilence() {
        val transition = PcmTransition(1_000, 1, true)
        val initial = floats(0.8f)
        transition.apply(initial, initial.size, false)
        val first = floats(-0.8f, -0.8f)
        transition.apply(first, first.size, true)
        assertEquals(0.48f, ByteBuffer.wrap(first).order(ByteOrder.nativeOrder()).float, 0.0001f)
        val next = floats(-0.8f, -0.8f, -0.8f)
        transition.apply(next, next.size, false)
        assertEquals(-0.8f, ByteBuffer.wrap(next).order(ByteOrder.nativeOrder()).getFloat(8), 0.0001f)
        transition.reset()
        val reset = floats(1f)
        transition.apply(reset, reset.size, false)
        assertEquals(0.2f, ByteBuffer.wrap(reset).order(ByteOrder.nativeOrder()).float, 0.0001f)
    }

    @Test fun timestampedQueuePreservesPtsAcrossPartialReadsAndDrops() {
        val buffer = PcmPlaybackBuffer(2, 10, 20, 1_000)
        buffer.offer(ByteArray(40), 40, 1_000_000)
        val first = buffer.pollChunk(ByteArray(10), 0)
        assertEquals(1_000_000L, first.ptsUs)
        assertFalse(first.discontinuity)
        buffer.offer(ByteArray(40), 40, 1_020_000)
        val latest = buffer.pollChunk(ByteArray(20), 0)
        assertEquals(1_030_000L, latest.ptsUs)
        assertTrue(latest.discontinuity)
        assertEquals(25L, buffer.droppedFrames)
    }

    @Test fun reconstructedTimestampGapIsNotConvertedIntoSampleDropping() {
        val buffer = PcmPlaybackBuffer(2, 10, 20, 1_000)
        buffer.offer(ByteArray(10), 10, 1_000_000)
        buffer.offer(ByteArray(10), 10, 2_000_000)
        assertEquals(5 * 2, buffer.pollChunk(ByteArray(20), 0).length)
        assertEquals(2_000_000L, buffer.pollChunk(ByteArray(20), 0).ptsUs)
        assertEquals(0L, buffer.droppedFrames)
    }

    private fun shorts(vararg samples: Int): ByteArray =
        ByteBuffer.allocate(samples.size * 2).order(ByteOrder.nativeOrder()).apply {
            samples.forEach { putShort(it.toShort()) }
        }.array()
    private fun floats(vararg samples: Float): ByteArray =
        ByteBuffer.allocate(samples.size * 4).order(ByteOrder.nativeOrder()).apply {
            samples.forEach { putFloat(it) }
        }.array()
}
