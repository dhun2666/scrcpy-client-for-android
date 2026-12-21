package com.scrcpy.remote.ssh

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelInputTest {
    @Test fun readerCanChangeThreadsAndDrainBytesAfterRemoteEof() {
        val input = ChannelInput(4)
        input.sink.write(255)
        val first = FutureTask { input.read() }
        Thread(first).apply { start(); join(1_000) }
        assertEquals(255, first.get(1, TimeUnit.SECONDS))
        input.sink.write(byteArrayOf(0, 1, 2, 3, 4, 5), 1, 4)
        input.sink.close()
        assertEquals(4, input.available())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), input.readBytes())
        assertEquals(-1, input.read())
        assertEquals(0, input.read(ByteArray(0)))
    }

    @Test(timeout = 5_000) fun largeWritesCanWrapAndResumeAsBytesAreRead() {
        val input = ChannelInput(17)
        val bytes = ByteArray(4096) { it.toByte() }
        val writer = thread(isDaemon = true) { input.sink.use { it.write(bytes) } }
        assertArrayEquals(bytes, input.readBytes())
        writer.join()
    }

    @Test fun closeUnblocksBothSides() {
        for (writing in listOf(true, false)) {
            val input = ChannelInput(1)
            val blocked = FutureTask {
                runCatching {
                    if (writing) input.sink.write(byteArrayOf(0, 1)) else input.read()
                }.exceptionOrNull()
            }
            thread(isDaemon = true) { blocked.run() }
            input.close()
            assertTrue(blocked.get(1, TimeUnit.SECONDS) is IOException)
        }
    }

    @Test fun stalledConsumerFailsStreamInsteadOfBlockingAllChannels() {
        val input = ChannelInput(1, stallMs = 10)
        assertThrows(SocketTimeoutException::class.java) { input.sink.write(byteArrayOf(0, 1)) }
        assertThrows(SocketTimeoutException::class.java) { input.read() }
    }
}
