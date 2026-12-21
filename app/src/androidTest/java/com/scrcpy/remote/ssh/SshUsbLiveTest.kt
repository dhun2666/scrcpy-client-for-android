package com.scrcpy.remote.ssh

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.scrcpy.remote.scrcpy.ControlMessage
import com.scrcpy.remote.scrcpy.ScrcpyOptions
import com.scrcpy.remote.scrcpy.ScrcpySession
import com.scrcpy.remote.scrcpy.ScrcpyStreamReader
import com.scrcpy.remote.scrcpy.StreamPacket
import com.scrcpy.remote.session.StartupResources
import java.io.File
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in on an isolated emulator. Use a disposable account and an explicitly named test target. */
@RunWith(AndroidJUnit4::class)
class SshUsbLiveTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()

    @Test(timeout = 90_000)
    fun pinnedTunnelStartsMediaAndAcceptsControlAfterStartupThreadExits() {
        assumeTrue(args.containsKey("qaSshHost"))
        val endpoint = SshEndpoint(
            args.getString("qaSshHost")!!, args.getString("qaSshPort", "22").toInt(), args.getString("qaSshUser")!!)
        val pin = requireNotNull(args.getString("qaSshFingerprint"))
        val serial = requireNotNull(args.getString("qaSshSerial"))
        val key = File(app.cacheDir, "qa-ssh-key")
        val secret = File(app.cacheDir, "qa-ssh-secret")
        try {
            SshCredentials(secret.readBytes(), key.takeIf { it.isFile }?.readBytes()).use { credentials ->
                assertEquals(pin, SshTunnel(endpoint).use { it.discover() }.fingerprint)
                val rejected = runCatching {
                    SshTunnel(endpoint).use { it.authenticate("SHA256:wrong", credentials) }
                }.exceptionOrNull()
                assertEquals(SshProblem.CHANGED, (rejected as? SshFailure)?.problem)
                val device = SshTunnel(endpoint).use {
                    it.authenticate(pin, credentials)
                    it.adb.devices().single { d -> d.serial == serial && d.ready }
                }
                SshRoute(endpoint, pin, credentials.copy(), device).use { route ->
                    val startup = StartupResources()
                    val task = FutureTask {
                        ScrcpySession.start(app, endpoint.host, endpoint.port,
                            ScrcpyOptions(maxSize = 640, maxFps = 30), startup = startup, ssh = route)
                    }
                    try {
                        val starter = Thread(task, "ssh-test-start").apply { start() }
                        task.get(45, TimeUnit.SECONDS).use { session ->
                            starter.join(1_000)
                            assertTrue(!starter.isAlive)
                            val control = requireNotNull(session.controller)
                            assertTrue(control.send(ControlMessage.resetVideo()))
                            assertTrue(control.flushPending(2_000))
                            assertMedia(requireNotNull(session.videoReader))
                            assertMedia(requireNotNull(session.audioReader))
                            assertTrue(session.describeDevice().isNotBlank())
                        }
                    } finally {
                        startup.close()
                        task.cancel(true)
                    }
                }
            }
        } finally {
            secret.delete()
            key.delete()
        }
    }

    private fun assertMedia(reader: ScrcpyStreamReader) {
        repeat(12) {
            val packet = reader.readPacket()
            if (packet is StreamPacket.Media && !packet.isConfig && packet.length > 0) return
        }
        error("Expected media after stream configuration")
    }
}
