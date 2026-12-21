package com.scrcpy.remote.ssh

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * JSch's default pipe tracks the last reader thread and can break when the startup thread
 * exits before the media decoder takes over. Keep a bounded buffer per forwarded service.
 * One SSH receiver serves all channels, so a stalled consumer must eventually fail.
 */
internal class ChannelInput(
    capacity: Int = 512 * 1024,
    private val stallMs: Long = 5_000,
) : InputStream() {
    private val buffer = ByteArray(capacity.also { require(it > 0) })
    private val lock = ReentrantLock()
    private val readable = lock.newCondition()
    private val writable = lock.newCondition()
    private var head = 0
    private var size = 0
    private var eof = false
    private var closed = false
    private var failure: IOException? = null

    val sink = object : OutputStream() {
        override fun write(value: Int) = write(byteArrayOf(value.toByte()))

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            checkBounds(bytes, offset, length)
            var copied = 0
            lock.withLock {
                while (copied < length) {
                    var remaining = TimeUnit.MILLISECONDS.toNanos(stallMs)
                    while (!closed && !eof && size == buffer.size) {
                        if (remaining <= 0) fail(SocketTimeoutException("SSH stream stalled"))
                        remaining = try {
                            writable.awaitNanos(remaining)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            fail(InterruptedIOException())
                        }
                    }
                    if (closed || eof) throw IOException("Stream closed")
                    val tail = (head + size) % buffer.size
                    val count = minOf(length - copied, buffer.size - size, buffer.size - tail)
                    bytes.copyInto(buffer, tail, offset + copied, offset + copied + count)
                    size += count
                    copied += count
                    readable.signalAll()
                }
            }
        }

        override fun close() = lock.withLock {
            eof = true
            wakeBoth()
        }
    }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one) < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int = lock.withLock {
        checkBounds(bytes, offset, length)
        if (length == 0) return 0
        while (size == 0 && !eof && !closed) {
            try {
                readable.await()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            }
        }
        failure?.let { throw it }
        if (closed) throw IOException("Stream closed")
        if (size == 0) return -1
        val count = minOf(length, size, buffer.size - head)
        buffer.copyInto(bytes, offset, head, head + count)
        head = (head + count) % buffer.size
        size -= count
        writable.signalAll()
        count
    }

    override fun available() = lock.withLock { size }

    override fun close() = lock.withLock {
        closed = true
        size = 0
        wakeBoth()
    }

    private fun fail(error: IOException): Nothing {
        failure = error
        closed = true
        wakeBoth()
        throw error
    }

    private fun wakeBoth() {
        readable.signalAll()
        writable.signalAll()
    }

    private fun checkBounds(bytes: ByteArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || length > bytes.size - offset) throw IndexOutOfBoundsException()
    }
}
