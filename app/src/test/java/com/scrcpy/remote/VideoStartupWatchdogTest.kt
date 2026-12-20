package com.scrcpy.remote

import com.scrcpy.remote.session.VideoStartupWatchdog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoStartupWatchdogTest {
    private class Fixture(scope: CoroutineScope) {
        val events = mutableListOf<String>()
        val ticks = Channel<Unit>()
        val watch = VideoStartupWatchdog(scope, { events += "reset" }, { events += "timeout" }) {
            events += "wait $it"
            ticks.receive()
        }

        suspend fun advance() {
            withTimeout(2_000) { ticks.send(Unit) }
            yield()
        }
    }

    @Test fun aSilentStreamGetsOneRefreshThenAFailureEvenWithRepeatedHeaders() = runBlocking {
        val f = Fixture(this)
        f.watch.update(visible = true, hasHeader = false, hasSurface = false)
        f.advance()
        repeat(3) { f.watch.update(visible = true, hasHeader = true, hasSurface = true) }
        f.advance()
        f.watch.update(true, true, true)
        yield()
        assertEquals(listOf("wait 5000", "reset", "wait 10000", "timeout"), f.events)
    }

    @Test fun noDeadlineRunsWhileHiddenOrWaitingForTheViewToAttach() = runBlocking {
        val f = Fixture(this)
        f.watch.update(false, false, false)
        f.watch.update(true, true, false)
        yield()
        assertEquals(emptyList<String>(), f.events)
        f.watch.update(true, true, true)
        f.advance()
        f.watch.update(true, true, false)
        f.watch.update(false, true, true)
        yield()
        assertEquals(listOf("wait 5000", "reset", "wait 10000"), f.events)
        f.watch.update(true, true, true)
        f.advance()
        f.watch.update(false, true, false)
        f.watch.stop()
        yield()
        assertEquals(2, f.events.count { it == "reset" })
        assertEquals(0, f.events.count { it == "timeout" })
    }

    @Test fun decodingOrRetiringTheSessionDisarmsBothDeadlines() = runBlocking {
        for (afterRefresh in listOf(false, true)) {
            val f = Fixture(this)
            f.watch.update(true, false, false)
            if (afterRefresh) f.advance() else yield()
            f.watch.stop()
            f.watch.update(true, true, true)
            yield()
            assertEquals(if (afterRefresh) 1 else 0, f.events.count { it == "reset" })
            assertEquals(0, f.events.count { it == "timeout" })
        }
    }
}
