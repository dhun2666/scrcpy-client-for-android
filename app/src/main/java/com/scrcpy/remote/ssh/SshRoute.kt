package com.scrcpy.remote.ssh

import com.scrcpy.remote.adb.MirrorTransport
import com.scrcpy.remote.session.StartupResources
import java.io.Closeable
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The Activity intent receives only an opaque handoff ID, never credentials. */
class SshRoute internal constructor(
    internal val endpoint: SshEndpoint,
    private val fingerprint: String,
    private val credentials: SshCredentials,
    internal val device: UsbDevice,
) : Closeable {
    internal val id = UUID.randomUUID().toString()

    internal fun connect(startup: StartupResources, authorized: () -> Unit): MirrorTransport {
        val tunnel = startup.trackTransport(SshTunnel(endpoint))
        tunnel.authenticate(fingerprint, credentials)
        authorized()
        startup.checkActive()
        // ADB transport IDs can change after a cable is reattached or the server restarts.
        val current = tunnel.adb.select(device)
        return UsbTransport(tunnel, tunnel.adb, current.transportId)
    }

    override fun close() = credentials.close()
}

internal object SshHandoff {
    private val pending = mutableMapOf<String, SshRoute>()

    @Synchronized fun offer(route: SshRoute): String {
        val id = route.id
        pending[id] = route
        CoroutineScope(Dispatchers.Default).launch {
            delay(60_000)
            discard(id)
        }
        return id
    }

    @Synchronized fun discard(id: String) {
        pending.remove(id)?.close()
    }

    @Synchronized fun take(id: String, host: String, port: Int): SshRoute? {
        val route = pending.remove(id) ?: return null
        if (route.endpoint.host == host && route.endpoint.port == port) return route
        route.close()
        return null
    }
}
