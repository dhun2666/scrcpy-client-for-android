package com.scrcpy.remote.adb

import java.io.Closeable

/** Service streams shared by direct ADB and the Mac's already-authorized USB transport. */
internal interface MirrorTransport : Closeable {
    fun openSync(): SyncChannel
    fun openShell(command: String): SyncChannel
    fun openLocalAbstract(name: String): SyncChannel
    fun runShellCommand(command: String, timeoutMs: Long = 25_000L): String
}

internal class DirectTransport(private val connection: AdbDeviceConnection) : MirrorTransport {
    override fun openSync() = AdbStreamChannel(connection.openSync())
    override fun openShell(command: String) = RawAdbStreamChannel(connection.openShell(command))
    override fun openLocalAbstract(name: String) = RawAdbStreamChannel(connection.openLocalAbstract(name))
    override fun runShellCommand(command: String, timeoutMs: Long) = connection.runShellCommand(command, timeoutMs)
    override fun close() { connection.disconnect() }
}
