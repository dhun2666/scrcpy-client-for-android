package com.scrcpy.remote.ui

import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.scrcpy.remote.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Form dialogs keep their fields together. A field reserved an empty line under itself for an
 * error that was not there, which spread three fields over most of the screen.
 *
 * An outlined field is 56 dp plus 8 dp above it for its floating label; with 12 dp between fields
 * the pitch is about 77 dp, and the empty line made it 93.
 */
@RunWith(AndroidJUnit4::class)
class FormDialogsDesignTest {
    @get:Rule(order = 0) val touchMode = TouchModeRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    @Test fun addDeviceFieldsSitTogetherAndThePortExplainsItself() {
        show { DeviceEditorDialog(device = null, onDismiss = {}, onSave = {}) }
        val name = top(R.string.field_name_optional)
        val address = top(R.string.field_ip_address)
        assertTrue("Name and address are one field apart: ${(address - name) / density()} dp",
            address - name <= FIELD_PITCH * density())
        // The port's explanation is the port field's own helper line, not a card after the form.
        val port = compose.onNodeWithText(text(R.string.field_port)).fetchSemanticsNode().boundsInRoot
        val help = compose.onNodeWithText(text(R.string.port_help), useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Port help inside the port field: $help in $port", help.top >= port.top && help.bottom <= port.bottom + 1f)
    }

    @Test fun anErrorStillTakesTheLineWhenThereIsOne() {
        show { DeviceEditorDialog(device = null, onDismiss = {}, onSave = {}) }
        compose.onNodeWithText(text(R.string.field_ip_address)).performTextReplacement("not an address!")
        compose.onNodeWithText(text(R.string.ui_host_error), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun noFieldIsFocusedUntilTapped() {
        // Android 8 focused the first field as the dialog opened: highlighted, with no keyboard.
        show { DeviceEditorDialog(device = null, onDismiss = {}, onSave = {}) }
        assertInTouchMode(compose.activity)
        for (field in listOf(R.string.field_name_optional, R.string.field_ip_address, R.string.field_port)) {
            compose.onNodeWithText(text(field)).assertIsNotFocused()
        }
    }

    @Test fun noPairingFieldIsFocusedUntilTapped() {
        show { PairDialog(PairingState.Idle, onPair = { _, _, _ -> }, onDismiss = {}) }
        assertInTouchMode(compose.activity)
        for (field in listOf(R.string.field_ip_address, R.string.field_pairing_port, R.string.field_pairing_code)) {
            compose.onNodeWithText(text(field)).assertIsNotFocused()
        }
    }

    @Test fun pairingFieldsSitTogether() {
        show { PairDialog(PairingState.Idle, onPair = { _, _, _ -> }, onDismiss = {}) }
        val address = top(R.string.field_ip_address)
        val port = top(R.string.field_pairing_port)
        assertTrue("Address and port are one field apart: ${(port - address) / density()} dp",
            port - address <= FIELD_PITCH * density())
    }

    @Test fun pairingFieldsAndModeChipsLockWhileHandshakeIsRunning() {
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnUiThread {
                compose.activity.setContent {
                    ScrcpyRemoteTheme(darkTheme = false) {
                        PairDialog(
                            state = PairingState.Pairing,
                            onPair = { _, _, _ -> },
                            onStartQrPairing = {},
                            onDismiss = {},
                        )
                    }
                }
            }
            compose.mainClock.advanceTimeByFrame()
            for (field in listOf(
                R.string.field_ip_address,
                R.string.field_pairing_port,
                R.string.field_pairing_code,
                R.string.pair_mode_code,
                R.string.pair_mode_qr,
            )) {
                compose.onNodeWithText(text(field)).assertIsNotEnabled()
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun qrModeRendersCodeAndOffersOneTapAddDeviceOnSuccess() {
        var state by mutableStateOf<PairingState>(PairingState.Idle)
        var addedEndpoint: Pair<String, Int>? = null
        show {
            PairDialog(
                state = state,
                onPair = { _, _, _ -> },
                onStartQrPairing = {
                    state = PairingState.QrWaiting("WIFI:T:ADB;S:studio-Ab3x9Kp2Qm;P:7nR4vW8zLq2Y;;")
                },
                onAddPairedDevice = { host, port -> addedEndpoint = host to port },
                onDismiss = {},
            )
        }
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithText(text(R.string.pair_mode_qr)).performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("pair_qr_code").assertIsDisplayed()
            compose.onNodeWithText(text(R.string.pair_qr_waiting)).assertIsDisplayed()

            compose.runOnUiThread {
                state = PairingState.Success("Paired with 192.0.2.51.", "192.0.2.51", 41823)
            }
            compose.mainClock.advanceTimeByFrame()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.pair_add_device)).performClick()
        assertEquals("192.0.2.51" to 41823, addedEndpoint)
    }

    @Test fun fillingAnEndpointRequiresReviewAndNeverTruncatesThePort() {
        var saved: Pair<String, Int>? = null
        show { DeviceEditorDialog(null, {}, { saved = it.host to it.port }) }
        val host = compose.onNodeWithText(text(R.string.field_ip_address))
        val port = compose.onNodeWithText(text(R.string.field_port))
        host.performTextReplacement("[2001:db8::2]:32100")
        compose.onNodeWithText(text(R.string.fill_host_port)).performClick()
        assertEquals(null, saved)
        compose.onNodeWithText("2001:db8::2").assertExists()
        compose.onNodeWithText("32100").assertExists()
        val save = compose.onNodeWithText(text(R.string.save))
        for (bad in listOf("222222", "4f2", "000000", "65536")) {
            port.performTextReplacement(bad)
            compose.onNodeWithText(bad).assertExists()
            save.assertIsNotEnabled()
        }
        port.performTextReplacement("32000")
        save.assertIsEnabled().performClick()
        assertEquals("2001:db8::2" to 32000, saved)
    }

    @Test fun manualPairingOnlySendsTheUnchangedSixDigitCodeAndReviewedPort() {
        var result: Triple<String, Int, String>? = null
        show { PairDialog(PairingState.Idle, { host, port, code -> result = Triple(host, port, code) }, {}) }
        val address = compose.onNodeWithText(text(R.string.field_ip_address))
        val port = compose.onNodeWithText(text(R.string.field_pairing_port))
        val code = compose.onNodeWithText(text(R.string.field_pairing_code))
        code.performTextReplacement("001122")
        address.performTextReplacement("192.0.2.19:42317")
        compose.onNodeWithText(text(R.string.fill_host_port)).performClick()
        assertEquals(null, result)
        val pair = compose.onNodeWithText(text(R.string.pair))
        pair.assertIsEnabled()
        port.performTextReplacement("423177")
        pair.assertIsNotEnabled()
        port.performTextReplacement("42317")
        for (bad in listOf("1234567", "123a456", "１２３４５６", "12")) {
            code.performTextReplacement(bad)
            pair.assertIsNotEnabled()
        }
        code.performTextReplacement("001122")
        pair.performClick()
        assertEquals(Triple("192.0.2.19", 42317, "001122"), result)
    }

    private fun top(label: Int) = compose.onNodeWithText(text(label)).fetchSemanticsNode().boundsInRoot.top

    private fun show(content: @Composable () -> Unit) {
        compose.runOnUiThread {
            compose.activity.setContent { ScrcpyRemoteTheme(darkTheme = false) { content() } }
        }
        compose.waitForIdle()
    }

    private fun density() = compose.activity.resources.displayMetrics.density

    private companion object {
        /** One field and its spacing, with no line under it: well short of the 93 dp an empty line made. */
        const val FIELD_PITCH = 84
    }
    private fun text(id: Int) = compose.activity.getString(id)
}
