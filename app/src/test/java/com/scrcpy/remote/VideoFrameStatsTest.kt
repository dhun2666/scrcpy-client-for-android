package com.scrcpy.remote

import com.scrcpy.remote.session.VideoFrameMeter
import org.junit.Assert.*
import org.junit.Test

class VideoFrameStatsTest {
    @Test fun countersSeparateReceivedDecodedAndSurfaceEvents() {
        var now = 0L
        val meter = VideoFrameMeter { now }
        repeat(60) { index ->
            now = index * 1_000_000_000L / 60
            meter.received()
            if (index % 2 == 0) { meter.decoded(); meter.presented(); meter.rendered(now) }
        }
        val result = meter.snapshot()
        assertEquals(60, result.receivedFps)
        assertEquals(30, result.decodedFps)
        assertEquals(30, result.surfaceFps)
        assertEquals(30L, result.presentedFrames)
        assertEquals(0L, result.skippedFrames)
    }

    @Test fun delayedCallbacksUseRenderTimeAndStaticScreensDecayToZero() {
        var now = 2_000_000_000L
        val meter = VideoFrameMeter { now }
        meter.rendered(500_000_000)
        assertEquals(0, meter.snapshot().surfaceFps)
        meter.received()
        meter.decoded()
        meter.skipped()
        assertEquals(1, meter.snapshot().decodedFps)
        now += 1_000_000_000
        val idle = meter.snapshot()
        assertEquals(0, idle.receivedFps)
        assertEquals(0, idle.decodedFps)
        assertEquals(1L, idle.receivedFrames)
        assertEquals(1L, idle.skippedFrames)
    }

    @Test fun framesAndBytesExpireAtTheSameInstant() {
        var now = 0L
        val meter = VideoFrameMeter { now }
        meter.received(125_000)
        now = 999_999_999L
        assertEquals(1000, meter.snapshot().receivedKbps)
        now++
        val expired = meter.snapshot()
        assertEquals(0, expired.receivedFps)
        assertEquals(0, expired.receivedKbps)
        assertEquals(1L, expired.receivedFrames)
    }

    @Test fun aLateCallbackDoesNotHideAnOlderExpiredTimestamp() {
        val meter = VideoFrameMeter { 2_000_000_000L }
        meter.rendered(1_999_000_000L)
        meter.rendered(100_000_000L)
        meter.rendered(2_000_000_001L)
        assertEquals(1, meter.snapshot().surfaceFps)
        assertEquals(3L, meter.snapshot().surfaceFrames)
    }

    @Test fun bitrateTracksTheNewestPacketsAfterWraparoundWithoutIntegerOverflow() {
        val meter = VideoFrameMeter { 1L }
        meter.received(125)
        repeat(512) { meter.received(4 * 1024 * 1024) }
        val snapshot = meter.snapshot()
        assertEquals(512, snapshot.receivedFps)
        assertEquals(513L, snapshot.receivedFrames)
        assertEquals(17_179_869, snapshot.receivedKbps)
    }

    @Test fun burstsHaveBoundedWindowMemoryButAccurateLifetimeCounts() {
        val meter = VideoFrameMeter { 0L }
        repeat(10_000) { meter.received(1_000) }
        val value = meter.snapshot()
        assertEquals(512, value.receivedFps)
        assertEquals(4_096, value.receivedKbps)
        assertEquals(10_000L, value.receivedFrames)
    }
}
