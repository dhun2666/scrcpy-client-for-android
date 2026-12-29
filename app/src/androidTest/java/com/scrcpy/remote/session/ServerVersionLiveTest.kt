package com.scrcpy.remote.session

import android.app.Application
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.scrcpy.remote.data.MirrorSettings
import com.scrcpy.remote.scrcpy.ScrcpyServerVersion
import com.scrcpy.remote.ui.AndroidGamepads
import com.scrcpy.remote.ui.MainActivity
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Each scrcpy server the app carries is the one the device runs when chosen, read on the device
 * itself, through the loopback adbd of a disposable emulator. Opt in with `-e qaLoopbackAdbPort <port>`.
 */
@RunWith(AndroidJUnit4::class)
class ServerVersionLiveTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as Application

    @Test fun onlyTheCurrentBundledServerRunsOnTheDevice() {
        val port = livePort()
        for (server in ScrcpyServerVersion.entries) {
            // Pushed afresh, so what runs is this build's jar rather than one an earlier session left.
            shell("rm -f ${ScrcpyServerVersion.entries.joinToString(" ") { it.remotePath }}")
            withModel { model ->
                main {
                    model.connect(HOST, port, MirrorSettings(maxSize = 640, audioEnabled = false,
                        autoReconnect = false, serverVersion = server))
                }
                await("connected with ${server.version}") { model.state.value as? MirrorUiState.Connected }
                assertEquals(server, model.activeSettings.value?.serverVersion)
                val running = await("only ${server.version} running") {
                    serverProcesses().takeIf { it.isNotEmpty() && it.all { line -> "scrcpy.Server ${server.version} " in line } }
                }
                Log.i(TAG, "${server.version}: $running")
                // Listing uses the same official current server as streaming.
                main { model.loadEncoders() }
                val encoders = await("encoders listed") { model.encoders.value.takeIf { it.loaded && !it.loading } }
                assertNull(encoders.error)
                assertTrue("The device lists encoders through ${server.version}", encoders.encoders.isNotEmpty())
                val jars = shell("ls /data/local/tmp/").lines().map { it.trim() }.filter { it.startsWith("scrcpy-server-") }
                assertEquals("Only ${server.version}'s jar was pushed: $jars", listOf("scrcpy-server-${server.version}.jar"), jars)
            }
            await("the ${server.version} session ended") { true.takeIf { serverProcesses().isEmpty() } }
        }
    }

    /** Run on a disposable UHID-capable emulator with no controllers of its own. */
    @Test fun bundledServerCreatesAndRemovesTwoIndependentGamepads() {
        val port = livePort()
        assumeTrue(InstrumentationRegistry.getArguments().getString("qaUhid") == "true")
        fun pads() = InputDevice.getDeviceIds().asList().mapNotNull { InputDevice.getDevice(it) }
            .filter { it.name.startsWith(GamepadForwarder.NAME) }
        assertTrue(pads().isEmpty())
        withModel { model ->
            main {
                model.onVisibilityChanged(true)
                model.connect(HOST, port, MirrorSettings(maxSize = 640, audioEnabled = false, autoReconnect = false))
            }
            await("screen session") { model.state.value as? MirrorUiState.Connected }
            main {
                model.setGamepadMode(GamepadMode.UHID)
                val live = requireNotNull(model.liveGamepads)
                live.attach(100)
                live.attach(101)
            }
            val controllers = await("two virtual gamepads") { pads().takeIf { it.size == 2 } }
            for (pad in controllers) {
                Log.i(TAG, pad.toString())
                assertTrue(pad.name, pad.supportsSource(InputDevice.SOURCE_GAMEPAD))
                assertTrue(pad.name, pad.supportsSource(InputDevice.SOURCE_JOYSTICK))
                assertTrue(pad.hasKeys(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_X,
                    KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_THUMBR).all { it })
                for (axis in listOf(MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
                    MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER)) {
                    assertTrue(MotionEvent.axisToString(axis), pad.getMotionRange(axis) != null)
                }
            }
            verifyReports(model, controllers.single { it.name.endsWith(" 1") }.id)
            main { model.removeGamepad(100) }
            await("only the second gamepad remains") { pads().singleOrNull()?.takeIf { it.name.endsWith(" 2") } }
            main { model.setInputLocked(true) }
            await("input lock removed the gamepad") { true.takeIf { pads().isEmpty() } }
            assertTrue(model.state.value is MirrorUiState.Connected)
        }
    }

    /** Observe events from the actual target-side Android input service, including its key layout. */
    private fun verifyReports(model: MirrorViewModel, padId: Int) {
        val buttons = LinkedBlockingQueue<Pair<Int, Int>>()
        val axes = LinkedBlockingQueue<GamepadAxes>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var receiver: View
            scenario.onActivity { activity ->
                receiver = object : View(activity) {
                    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                        if (event.deviceId != padId) return super.dispatchKeyEvent(event)
                        if (event.repeatCount == 0) buttons.offer(event.keyCode to event.action)
                        return true
                    }

                    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
                        if (event.deviceId != padId) return super.onGenericMotionEvent(event)
                        axes.offer(AndroidGamepads.axes(event))
                        return true
                    }
                }
                activity.setContentView(receiver)
                receiver.isFocusableInTouchMode = true
                receiver.requestFocus()
            }
            await("receiver owns focus") { main { true.takeIf { receiver.hasWindowFocus() && receiver.hasFocus() } } }
            val router = AndroidGamepads(model)
            fun press() = KeyEvent(1L, 1L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, 0, 0,
                100, 0, 0, InputDevice.SOURCE_GAMEPAD)
            main {
                assertTrue(!router.key(press(), remote = false))
                assertTrue(router.key(press(), remote = true))
            }
            assertEquals(KeyEvent.KEYCODE_BUTTON_X to KeyEvent.ACTION_DOWN, buttons.poll(4, TimeUnit.SECONDS))
            main {
                val coordinates = MotionEvent.PointerCoords().apply {
                    x = -1f
                    y = 1f
                    setAxisValue(MotionEvent.AXIS_Z, 1f)
                    setAxisValue(MotionEvent.AXIS_RZ, -1f)
                    setAxisValue(MotionEvent.AXIS_BRAKE, 1f)
                    setAxisValue(MotionEvent.AXIS_GAS, 0.5f)
                    setAxisValue(MotionEvent.AXIS_HAT_X, 1f)
                    setAxisValue(MotionEvent.AXIS_HAT_Y, -1f)
                }
                val event = MotionEvent.obtain(1L, 1L, MotionEvent.ACTION_MOVE, 1,
                    arrayOf(MotionEvent.PointerProperties().apply { id = 0 }), arrayOf(coordinates),
                    0, 0, 1f, 1f, 100, 0, InputDevice.SOURCE_JOYSTICK, 0)
                try {
                    assertTrue(router.motion(event, remote = true))
                } finally {
                    event.recycle()
                }
            }
            val sample = requireNotNull(axes.poll(4, TimeUnit.SECONDS))
            assertTrue(sample.toString(), sample.x < -0.95f && sample.y > 0.95f &&
                sample.z > 0.95f && sample.rz < -0.95f && sample.left > 0.95f &&
                sample.right in 0.45f..0.55f && sample.hatX == 1f && sample.hatY == -1f)
            main { model.releaseHeldKeys() }
            assertEquals(KeyEvent.KEYCODE_BUTTON_X to KeyEvent.ACTION_UP, buttons.poll(4, TimeUnit.SECONDS))
            assertEquals(GamepadAxes(), axes.poll(4, TimeUnit.SECONDS))
        }
    }

    /** The running scrcpy servers' own command lines, without the shells that started them. */
    private fun serverProcesses(): List<String> =
        shell("ps -A -o ARGS").lines().map { it.trim() }
            .filter { it.startsWith("app_process") && "com.genymobile.scrcpy.Server " in it }
            .map { "$it " }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun livePort(): Int {
        val text = InstrumentationRegistry.getArguments().getString("qaLoopbackAdbPort")
        assumeTrue("Opt in with qaLoopbackAdbPort on a disposable emulator with loopback adbd enabled", text != null)
        return requireNotNull(text).toInt().also { require(it in 1..65535) }
    }

    private fun withModel(block: (MirrorViewModel) -> Unit) {
        val store = ViewModelStore()
        lateinit var model: MirrorViewModel
        instrumentation.runOnMainSync {
            model = MirrorViewModel(app)
            store.put("server-version-live-test", model)
        }
        try {
            block(model)
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }

    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun <T : Any> await(description: String, read: () -> T?): T {
        val until = SystemClock.elapsedRealtime() + 40_000
        while (SystemClock.elapsedRealtime() < until) {
            read()?.let { return it }
            SystemClock.sleep(100)
        }
        throw AssertionError("$description: timed out")
    }

    private companion object {
        const val HOST = "127.0.0.1"
        const val TAG = "ServerVersionLive"
    }
}
