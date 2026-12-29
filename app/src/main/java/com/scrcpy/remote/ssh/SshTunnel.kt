package com.scrcpy.remote.ssh

import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UserInfo
import com.scrcpy.remote.R
import com.scrcpy.remote.adb.EndpointHost
import com.scrcpy.remote.adb.SyncChannel
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.Serializable

internal enum class SshProblem(val messageId: Int) {
    CONNECT(R.string.ssh_error_connect),
    AUTH(R.string.ssh_error_auth),
    KEY(R.string.ssh_error_key),
    CHANGED(R.string.ssh_error_changed),
    ADB(R.string.ssh_error_adb),
    DEVICE_GONE(R.string.ssh_error_device_gone),
    DEVICE_NOT_READY(R.string.ssh_error_not_ready),
    EXPIRED(R.string.ssh_error_expired),
}

internal class SshFailure(val problem: SshProblem) : IOException(problem.name)

@Serializable
internal data class SshEndpoint(
    val host: String,
    val port: Int,
    val user: String,
    // Display metadata only. Defaults are omitted when encoding pre-3.6.9 entries.
    val nickname: String = "",
) {
    val address get() = EndpointHost.label(host, port)
    val pinKey get() = requireNotNull(sshPinKey(host, port))
    init {
        require(EndpointHost.normalize(host) != null && port in 1..65535)
        require(validSshUser(user))
        require(SavedComputers.validNickname(nickname))
    }
}

internal data class ServerIdentity(val type: String, val fingerprint: String)

/** One repository per connection, scoped to this endpoint. Discovery always rejects before auth. */
internal class HostPin(private val expected: String?) : HostKeyRepository {
    var observed: ServerIdentity? = null
        private set

    override fun check(host: String, key: ByteArray): Int {
        val digest = MessageDigest.getInstance("SHA-256").digest(key)
        val fingerprint = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
        observed = ServerIdentity(HostKey(host, key).type, fingerprint)
        return when {
            expected == null -> HostKeyRepository.NOT_INCLUDED
            expected == fingerprint -> HostKeyRepository.OK
            else -> HostKeyRepository.CHANGED
        }
    }

    override fun getKnownHostsRepositoryID() = "Pinned SSH host"
    override fun getHostKey() = emptyArray<HostKey>()
    override fun getHostKey(host: String?, type: String?) = emptyArray<HostKey>()
    override fun add(hostkey: HostKey, ui: UserInfo?) = Unit
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
}

/** Kept by the current session only. Give JSch its own copy on each reconnect. */
internal class SshCredentials(private val secret: ByteArray, private val privateKey: ByteArray?) : Closeable {
    private var closed = false

    @Synchronized fun copy(): SshCredentials {
        if (closed) throw SshFailure(SshProblem.EXPIRED)
        return SshCredentials(secret.clone(), privateKey?.clone())
    }

    fun configure(jsch: JSch, session: com.jcraft.jsch.Session) {
        if (privateKey == null) {
            session.setConfig("PreferredAuthentications", "password,keyboard-interactive")
            session.setPassword(secret)
        } else {
            session.setConfig("PreferredAuthentications", "publickey")
            try {
                jsch.addIdentity("USB over SSH", privateKey, null, secret.takeIf { it.isNotEmpty() })
            } catch (_: JSchException) {
                throw SshFailure(SshProblem.KEY)
            }
        }
    }

    @Synchronized override fun close() {
        closed = true
        secret.fill(0)
        privateKey?.fill(0)
    }
}

/** No local listener and no command shell on the SSH host. The only destination is its ADB server. */
internal class SshTunnel(private val endpoint: SshEndpoint) : Closeable {
    private val jsch = JSch()
    private val session = jsch.getSession(endpoint.user, endpoint.host, endpoint.port)
    private val socket = Socket()
    private val closed = AtomicBoolean(false)
    val adb = AdbHost(::openChannel)

    fun discover(): ServerIdentity {
        val pin = HostPin(null)
        try {
            connect(pin, null)
        } catch (_: JSchException) {
            // A previously unknown key is intentionally rejected by StrictHostKeyChecking.
            return pin.observed ?: throw SshFailure(SshProblem.CONNECT)
        }
        throw SshFailure(SshProblem.CONNECT)
    }

    fun authenticate(fingerprint: String, credentials: SshCredentials) {
        val pin = HostPin(fingerprint)
        try {
            connect(pin, credentials)
        } catch (_: JSchException) {
            throw SshFailure(when (pin.observed?.fingerprint) {
                null -> SshProblem.CONNECT
                fingerprint -> SshProblem.AUTH
                else -> SshProblem.CHANGED
            })
        }
    }

    private fun connect(pin: HostPin, credentials: SshCredentials?) {
        if (closed.get()) throw SshFailure(SshProblem.EXPIRED)
        session.setHostKeyRepository(pin)
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig("MaxAuthTries", "1")
        session.setDaemonThread(true)
        session.setServerAliveInterval(15_000)
        session.setServerAliveCountMax(2)
        session.setSocketFactory(object : SocketFactory {
            override fun createSocket(host: String, port: Int): Socket {
                socket.connect(InetSocketAddress(host, port), 10_000)
                socket.tcpNoDelay = true
                return socket
            }
            override fun getInputStream(socket: Socket) = socket.getInputStream()
            override fun getOutputStream(socket: Socket) = socket.getOutputStream()
        })
        try {
            credentials?.copy()?.use { it.configure(jsch, session) }
            session.connect(12_000)
        } finally {
            jsch.removeAllIdentity()
        }
    }

    private fun openChannel(): SyncChannel {
        val channel = try {
            session.openChannel("direct-tcpip") as ChannelDirectTCPIP
        } catch (_: JSchException) { throw SshFailure(SshProblem.ADB) }
        try {
            channel.setHost("127.0.0.1")
            channel.setPort(5037)
            channel.setOrgIPAddress("127.0.0.1")
            channel.setOrgPort(0)
            val incoming = ChannelInput()
            channel.setOutputStream(incoming.sink)
            val stream = object : SyncChannel {
                override val input = incoming
                override val output = channel.outputStream
                override fun close() {
                    incoming.close()
                    channel.disconnect()
                }
            }
            channel.connect(8_000)
            if (!channel.isConnected) throw SshFailure(SshProblem.ADB)
            return stream
        } catch (_: Exception) {
            channel.disconnect()
            throw SshFailure(SshProblem.ADB)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Release blocked channel writers and handshakes before waiting on JSch's own locks.
        runCatching { socket.close() }
        session.disconnect()
    }
}
