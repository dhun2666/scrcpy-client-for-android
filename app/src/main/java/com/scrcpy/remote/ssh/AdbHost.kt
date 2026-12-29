package com.scrcpy.remote.ssh

import com.scrcpy.remote.adb.AdbStreamChannel
import com.scrcpy.remote.adb.DeadlineCall
import com.scrcpy.remote.adb.MirrorTransport
import com.scrcpy.remote.adb.SyncChannel
import com.scrcpy.remote.adb.readShellOutput
import com.scrcpy.remote.adb.withInactivityDeadline
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException

internal data class UsbDevice(
    val serial: String,
    val model: String,
    val state: String,
    val transportId: Long,
) {
    val ready get() = state == "DEVICE"
    val label get() = model.replace('_', ' ').ifBlank { serial }

    fun matchesSearch(term: String) = serial.contains(term, ignoreCase = true) ||
        model.contains(term, ignoreCase = true) || label.contains(term, ignoreCase = true)
}

/** ADB host protocol. Every SSH direct-tcpip channel is one fresh connection to the Mac's adb server. */
internal class AdbHost(private val open: () -> SyncChannel) {
    fun devices(): List<UsbDevice> = try {
        // Read just the first snapshot. The typed list works even when libusb omits the bus path.
        list("host:track-devices-proto-text", ::parseDevices)
    } catch (_: Refused) {
        // Older platform tools have only the long listing. Accept explicit USB paths only.
        list("host:devices-l", ::parseLegacyDevices)
    }

    /** Keep one SSH connection while the picker is visible. Legacy servers supply a single list. */
    suspend fun watchDevices(onList: suspend (List<UsbDevice>, live: Boolean) -> Unit) {
        open().use { raw ->
            val bounded = raw.withInactivityDeadline(8_000)
            try {
                bounded.request("host:track-devices-proto-text")
            } catch (_: Refused) {
                return@use
            }
            onList(parseDevices(bounded.readFrame()), true)
            while (true) {
                // A quiet USB bus can be idle indefinitely. Once an update starts, bound the
                // rest of the header and payload just as for the initial snapshot.
                val first = raw.input.read()
                if (first < 0) throw EOFException("USB device monitor disconnected")
                onList(parseDevices(bounded.readFrame(first.toChar())), true)
            }
        }
        onList(list("host:devices-l", ::parseLegacyDevices), false)
    }

    private fun list(request: String, parse: (String) -> List<UsbDevice>): List<UsbDevice> =
        open().withInactivityDeadline(8_000).use {
            it.request(request)
            parse(it.readFrame())
        }

    fun select(selected: UsbDevice): UsbDevice {
        val candidates = devices().filter { it.serial == selected.serial }
        val device = candidates.singleOrNull() ?: throw SshFailure(SshProblem.DEVICE_GONE)
        if (!device.ready) throw SshFailure(SshProblem.DEVICE_NOT_READY)
        return device
    }

    fun service(id: Long, name: String, timeoutMs: Long): SyncChannel {
        require(id > 0)
        val channel = open()
        try {
            val bounded = channel.withInactivityDeadline(timeoutMs)
            bounded.request("host:transport-id:$id")
            bounded.request(name)
            return channel
        } catch (error: Exception) {
            runCatching { channel.close() }
            throw error
        }
    }

    private fun SyncChannel.request(name: String) {
        val bytes = name.toByteArray()
        require(bytes.size in 1..0xffff)
        output.write(bytes.size.toString(16).padStart(4, '0').toByteArray())
        output.write(bytes)
        output.flush()
        when (readAscii(4)) {
            "OKAY" -> return
            "FAIL" -> {
                readFrame() // Do not echo host-controlled messages or commands into logs or reports.
                throw Refused()
            }
            else -> throw SshFailure(SshProblem.ADB)
        }
    }

    private class Refused : IOException("ADB service unavailable")

    private fun SyncChannel.readFrame(first: Char? = null): String {
        val header = if (first == null) readAscii(4) else first + readAscii(3)
        if (header.any { it.digitToIntOrNull(16) == null }) throw SshFailure(SshProblem.ADB)
        return readAscii(header.toInt(16))
    }

    private fun SyncChannel.readAscii(size: Int): String {
        val buffer = ByteArray(size)
        DataInputStream(input).readFully(buffer)
        return buffer.toString(Charsets.UTF_8)
    }

    companion object {
        // ADB's proto/adb_host.proto, printed by protobuf TextFormat. Match whole fields only.
        private val block = Regex("""(?ms)^device \{\r?\n(.*?)^\}""")
        private val token = Regex("""[A-Za-z0-9_.:+-]{1,256}""")
        private val modelName = Regex("""[A-Za-z0-9_.+() -]{1,160}""")
        private fun device(serial: String, model: String, state: String, id: String): UsbDevice? {
            val number = id.toLongOrNull()?.takeIf { it > 0 } ?: return null
            if (!token.matches(serial)) return null
            return UsbDevice(serial, model.takeIf(modelName::matches)?.trim().orEmpty(), state, number)
        }

        internal fun parseDevices(text: String): List<UsbDevice> = block.findAll(text).mapNotNull { entry ->
            val fields = entry.groupValues[1].lineSequence().map { it.trim() }.toList()
            fun field(key: String) = fields.singleOrNull { it.startsWith("$key: ") }
                ?.substringAfter(": ")?.removeSurrounding("\"").orEmpty()
            if (field("connection_type") != "USB") null
            else device(field("serial"), field("model"), field("state"), field("transport_id"))
        }.toList()

        internal fun parseLegacyDevices(text: String) = text.lineSequence().mapNotNull { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 4 || !parts[2].startsWith("usb:")) return@mapNotNull null
            fun field(key: String) = parts.drop(3).singleOrNull { it.startsWith("$key:") }
                ?.substringAfter(':').orEmpty()
            device(parts[0], field("model"), parts[1].uppercase(), field("transport_id"))
        }.toList()
    }
}

/** The selected transport ID is fixed across deployment, media, control and file transfers. */
internal class UsbTransport(
    private val tunnel: Closeable,
    private val host: AdbHost,
    private val id: Long,
) : MirrorTransport {
    override fun openSync() = host.service(id, "sync:", 8_000)
        .withInactivityDeadline(AdbStreamChannel.SYNC_INACTIVITY_MILLIS)

    override fun openShell(command: String) = host.service(id, "shell:$command", 8_000)

    override fun openLocalAbstract(name: String) = host.service(id, "localabstract:$name", 5_000)

    override fun runShellCommand(command: String, timeoutMs: Long): String {
        val channel = host.service(id, "shell:$command", timeoutMs)
        return channel.use {
            DeadlineCall.within(timeoutMs, "ssh-usb-shell", "USB shell timed out", {}) {
                readShellOutput(channel.input)
            }
        }
    }

    override fun close() = tunnel.close()
}
