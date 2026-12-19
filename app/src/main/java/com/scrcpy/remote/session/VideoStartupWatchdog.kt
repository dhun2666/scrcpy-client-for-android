package com.scrcpy.remote.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Main-thread guard for the gap between opening the video stream and decoding its first frame.
 * Before the capture header there is no surface to wait for. After it, the UI must attach one.
 * A quiet stream is legitimate once a picture has arrived.
 */
internal class VideoStartupWatchdog(
    private val scope: CoroutineScope,
    private val requestFrame: () -> Unit,
    private val timedOut: () -> Unit,
    private val waitMillis: suspend (Long) -> Unit = { delay(it) },
) {
    private var timer: Job? = null
    private var finished = false

    fun update(visible: Boolean, hasHeader: Boolean, hasSurface: Boolean) {
        if (finished) return
        if (!visible || (hasHeader && !hasSurface)) {
            timer?.cancel()
            timer = null
            return
        }
        // Repeated headers (including a response to resetVideo) must not extend the wait.
        if (timer != null) return
        timer = scope.launch {
            waitMillis(5_000L)
            requestFrame()
            waitMillis(10_000L)
            finished = true
            timedOut()
        }
    }

    fun stop() {
        finished = true
        timer?.cancel()
        timer = null
    }
}
