package com.scrcpy.remote.session

import android.os.Build
import android.os.SystemClock
import android.view.SurfaceView
import android.view.ViewGroup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.scrcpy.remote.scrcpy.ScrcpyCodecs
import com.scrcpy.remote.scrcpy.ScrcpyStreamReader
import com.scrcpy.remote.ui.MainActivity
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

/** Exercise the actual pooled stream reader and Android codecs together. */
@RunWith(AndroidJUnit4::class)
class StreamPlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun fragmentedH264ReachesTheSurface() {
        val clip = EncodedMedia.h264(60)
        val failure = AtomicReference<Exception>()
        lateinit var view: SurfaceView
        compose.runOnUiThread {
            view = SurfaceView(compose.activity)
            compose.activity.setContentView(view, ViewGroup.LayoutParams(640, 360))
        }
        await("surface creation") { view.holder.surface.isValid }
        val decoder = VideoDecoder(reader(ScrcpyCodecs.VIDEO_H264, clip), { _, _, _ -> }, failure::set, {})
        // Older codecs may retain frames while waiting for more input on the live stream.
        val expected = clip.frames.size.toLong()
        val minDecoded = if (Build.VERSION.SDK_INT >= 30) expected else expected - 8
        try {
            decoder.start(view.holder.surface)
            await("H.264 rendering") {
                val stats = decoder.frameStats()
                failure.get() != null || (stats.receivedFrames == expected && stats.decodedFrames >= minDecoded &&
                    stats.surfaceFrames > 0 && decoder.latencyStats().hasSamples)
            }
            assertNull(failure.get())
        } finally {
            decoder.stop()
            assertTrue(decoder.awaitStopped(3_000))
        }
    }

    @Test fun fragmentedAacReachesAudioOutput() {
        val clip = EncodedMedia.aac(2.0, 1_000_000L)
        val failure = AtomicReference<Exception>()
        val audio = AudioPlayer(reader(ScrcpyCodecs.AUDIO_AAC, clip), failure::set, {})
        try {
            audio.start()
            await("decoded AAC samples") {
                failure.get() != null || (audio.playbackStats()?.writtenFrames ?: 0L) > 0
            }
            assertNull(failure.get())
        } finally {
            audio.stop()
            assertTrue(audio.awaitStopped(3_000))
        }
    }

    private fun reader(codec: Int, clip: EncodedMedia.Stream): ScrcpyStreamReader {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(codec)
            if (codec == ScrcpyCodecs.VIDEO_H264) {
                out.writeInt(Int.MIN_VALUE) // New video session
                out.writeInt(EncodedMedia.WIDTH)
                out.writeInt(EncodedMedia.HEIGHT)
            }
            out.writeLong(1L shl 62) // Codec configuration
            out.writeInt(clip.config.size)
            out.write(clip.config)
            for (frame in clip.frames) {
                val pts = frame.ptsUs.coerceAtLeast(0)
                out.writeLong(if (frame.keyFrame) pts or (1L shl 61) else pts)
                out.writeInt(frame.data.size)
                out.write(frame.data)
            }
        }
        return ScrcpyStreamReader(object : ByteArrayInputStream(bytes.toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                // Simulate an idle socket after the burst, until stop interrupts the reader.
                if (available() == 0) CountDownLatch(1).await()
                return super.read(b, off, minOf(7, len))
            }
        })
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        while (!condition()) {
            if (SystemClock.elapsedRealtime() >= deadline) fail("Timed out waiting for $description")
            SystemClock.sleep(10)
        }
    }
}
