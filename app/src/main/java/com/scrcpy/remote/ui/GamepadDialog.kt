package com.scrcpy.remote.ui

import android.hardware.usb.UsbDevice
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.scrcpy.remote.R
import com.scrcpy.remote.session.GamepadMode
import com.scrcpy.remote.session.UsbGamepad

internal val GamepadMode.label: Int
    get() = when (this) {
        GamepadMode.KEYS -> R.string.gamepad_keys
        GamepadMode.UHID -> R.string.gamepad_uhid
        GamepadMode.AOA -> R.string.gamepad_aoa
        GamepadMode.OFF -> R.string.gamepad_off
    }

@Composable
internal fun GamepadDialog(mode: GamepadMode, onSelect: (GamepadMode) -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(12.dp).widthIn(max = 440.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                Text(stringResource(R.string.gamepad_heading), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall)
                Text(stringResource(R.string.gamepad_help), Modifier.padding(vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium)
                Column(Modifier.selectableGroup()) {
                    for (choice in GamepadMode.entries) {
                        val detail = when (choice) {
                            GamepadMode.KEYS -> R.string.gamepad_keys_detail
                            GamepadMode.UHID -> R.string.gamepad_uhid_detail
                            GamepadMode.AOA -> R.string.gamepad_aoa_detail
                            GamepadMode.OFF -> R.string.gamepad_off_detail
                        }
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(choice == mode, role = Role.RadioButton) { onSelect(choice) }
                                .padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = mode == choice, onClick = null)
                            Column {
                                Text(stringResource(choice.label), style = MaterialTheme.typography.titleMedium)
                                Text(stringResource(detail), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.cancel))
                }
            }
        }
    }
}

@Composable
internal fun UsbGamepadDialog(viaSsh: Boolean, onSelect: (UsbDevice) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var devices by remember(viaSsh) { mutableStateOf(if (viaSsh) emptyList() else UsbGamepad.devices(context)) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(12.dp).widthIn(max = 440.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.gamepad_usb_target), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall)
                if (viaSsh) {
                    Text(stringResource(R.string.gamepad_usb_ssh))
                } else {
                    Text(stringResource(R.string.gamepad_usb_help))
                    if (devices.isEmpty()) Text(stringResource(R.string.gamepad_usb_empty))
                    for (device in devices) {
                        OutlinedButton(onClick = { onSelect(device) }, modifier = Modifier.fillMaxWidth()) {
                            Column {
                                device.productName?.takeIf { it.isNotBlank() }?.let { Text(it.take(64)) }
                                Text(stringResource(R.string.gamepad_usb_name,
                                    device.deviceId, device.vendorId, device.productId))
                            }
                        }
                    }
                    TextButton(onClick = { devices = UsbGamepad.devices(context) }) {
                        Text(stringResource(R.string.gamepad_usb_refresh))
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.cancel))
                }
            }
        }
    }
}
