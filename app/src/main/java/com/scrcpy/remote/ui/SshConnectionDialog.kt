package com.scrcpy.remote.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.edit
import com.scrcpy.remote.R
import com.scrcpy.remote.adb.EndpointHost
import com.scrcpy.remote.ssh.*
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.*

private enum class SshStep { HOST, VERIFY, LOGIN, DEVICES }

private fun Context.readSshKey(uri: Uri): ByteArray {
    if (uri.scheme != "content") throw IOException()
    val bytes = ByteArray(128 * 1024 + 1)
    val input = contentResolver.openInputStream(uri) ?: throw IOException()
    try {
        var size = 0
        while (size < bytes.size) {
            val count = input.read(bytes, size, bytes.size - size)
            if (count < 0) break
            if (count == 0) throw IOException()
            size += count
        }
        if (size == 0 || size == bytes.size) throw IOException()
        return bytes.copyOf(size)
    } finally {
        bytes.fill(0)
        input.close()
    }
}

@Composable
internal fun SshConnectionDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val prefs = remember { app.getSharedPreferences("ssh_host_keys", Context.MODE_PRIVATE) }
    var address by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("22") }
    var user by rememberSaveable { mutableStateOf("") }
    // No secret, key URI, trust challenge or authenticated state goes into saved instance state.
    var step by remember { mutableStateOf(SshStep.HOST) }
    val target = remember(address, port, user) {
        runCatching {
            requireNotNull(EndpointHost.normalize(address))
            val raw = address.trim()
            val host = if (raw.startsWith('[')) raw.removeSurrounding("[", "]").replaceFirst("%25", "%") else raw
            SshEndpoint(host, port.toInt(), user.trim())
        }.getOrNull()
    }
    val pinKey = remember(target) {
        target?.let {
            val digest = MessageDigest.getInstance("SHA-256").digest(it.pinKey.toByteArray())
            java.util.Base64.getEncoder().encodeToString(digest)
        }
    }
    var savedPin by remember(pinKey) { mutableStateOf(pinKey?.let { prefs.getString(it, null) }) }
    var candidate by remember { mutableStateOf<ServerIdentity?>(null) }
    var secret by remember { mutableStateOf("") }
    var keyMode by remember { mutableStateOf(false) }
    var keyUri by remember { mutableStateOf<Uri?>(null) }
    var devices by remember { mutableStateOf(emptyList<UsbDevice>()) }
    var login by remember { mutableStateOf<SshCredentials?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<SshProblem?>(null) }
    var confirmForget by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf<SshTunnel?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
        if (it != null) keyUri = it
    }

    fun resetLogin() {
        login?.close()
        login = null
        secret = ""
        keyUri = null
        devices = emptyList()
    }

    DisposableEffect(Unit) {
        onDispose {
            resetLogin()
            active?.let { tunnel -> Thread({ tunnel.close() }, "ssh-cancel").start() }
        }
    }

    fun checkHost() {
        val endpoint = target ?: return
        if (busy) return
        error = null
        busy = true
        scope.launch {
            try {
                val tunnel = SshTunnel(endpoint)
                active = tunnel
                val key = withContext(Dispatchers.IO) { tunnel.use { it.discover() } }
                candidate = key
                when (savedPin) {
                    null -> step = SshStep.VERIFY
                    key.fingerprint -> step = SshStep.LOGIN
                    else -> error = SshProblem.CHANGED
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = SshProblem.CONNECT
            } finally {
                active = null
                busy = false
            }
        }
    }

    fun findDevices() {
        val endpoint = target ?: return
        val pin = savedPin ?: return
        if (busy) return
        val file = keyUri.takeIf { keyMode }
        val existing = login
        if (existing == null && (if (keyMode) file == null else secret.isEmpty())) return
        busy = true
        error = null
        devices = emptyList()
        scope.launch {
            var pending: SshCredentials? = null
            try {
                val credentials = existing ?: run {
                    val key = if (file == null) null else try {
                        withContext(Dispatchers.IO) { app.readSshKey(file) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) { throw SshFailure(SshProblem.KEY) }
                    SshCredentials(secret.toByteArray(), key).also { pending = it }
                }
                secret = ""
                val tunnel = SshTunnel(endpoint)
                active = tunnel
                devices = withContext(Dispatchers.IO) {
                    tunnel.use {
                        it.authenticate(pin, credentials)
                        it.adb.devices()
                    }
                }
                login = credentials
                pending = null
                step = SshStep.DEVICES
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = (e as? SshFailure)?.problem ?: SshProblem.ADB
                if (error == SshProblem.CHANGED) {
                    resetLogin()
                    step = SshStep.HOST
                }
            } finally {
                pending?.close()
                active = null
                busy = false
            }
        }
    }

    fun mirror(device: UsbDevice) {
        val endpoint = target ?: return
        val pin = savedPin ?: return
        val credentials = login ?: return
        if (busy || !device.ready) return
        val route = SshRoute(endpoint, pin, credentials.copy(), device)
        val token = SshHandoff.offer(route)
        try {
            context.startActivity(MirrorActivity.newIntent(context, endpoint.host, endpoint.port, sshId = token))
            onDismiss()
        } catch (_: RuntimeException) {
            SshHandoff.discard(token)
            error = SshProblem.EXPIRED
        }
    }

    if (confirmForget) AlertDialog(
        onDismissRequest = { confirmForget = false },
        text = { Text(stringResource(R.string.ssh_forget_confirm, target?.address.orEmpty())) },
        confirmButton = {
            TextButton(onClick = {
                prefs.edit { remove(requireNotNull(pinKey)) }
                savedPin = null
                error = null
                confirmForget = false
            }) { Text(stringResource(R.string.ssh_forget)) }
        },
        dismissButton = { TextButton(onClick = { confirmForget = false }) { Text(stringResource(R.string.cancel)) } },
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(if (step == SshStep.DEVICES) R.string.ssh_pick else R.string.ssh_title)) },
        text = {
            key(step) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(stringResource(it.messageId), color = MaterialTheme.colorScheme.error) }
                    if (step != SshStep.HOST) Text(user + "@" + target?.address.orEmpty(),
                        style = MaterialTheme.typography.titleSmall)
                    when (step) {
                        SshStep.HOST -> {
                            OutlinedTextField(address, { address = it.trim(); error = null },
                                label = { Text(stringResource(R.string.ssh_host)) },
                                placeholder = { Text("mac-mini.local") }, singleLine = true, enabled = !busy,
                                isError = address.isNotBlank() && EndpointHost.normalize(address) == null,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(port, { port = asciiDigitsOnly(it, 5); error = null },
                                label = { Text(stringResource(R.string.ssh_port)) },
                                singleLine = true, enabled = !busy, isError = port.toIntOrNull() !in 1..65535,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(user, { user = it.trim(); error = null },
                                label = { Text(stringResource(R.string.ssh_user)) },
                                singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                            if (savedPin != null) {
                                SelectionContainer { Text(savedPin.orEmpty(), style = MaterialTheme.typography.bodySmall) }
                                TextButton(enabled = !busy, onClick = { confirmForget = true }) {
                                    Text(stringResource(R.string.ssh_forget))
                                }
                            }
                            Text(stringResource(R.string.ssh_setup), style = MaterialTheme.typography.bodySmall)
                            Text(stringResource(R.string.ssh_setup_mac), style = MaterialTheme.typography.bodySmall)
                        }
                        SshStep.VERIFY -> {
                            val key = requireNotNull(candidate)
                            Text(stringResource(R.string.ssh_fingerprint, key.type, target?.address.orEmpty()))
                            SelectionContainer { Text(key.fingerprint, fontFamily = FontFamily.Monospace) }
                            Text(stringResource(R.string.ssh_verify_help), style = MaterialTheme.typography.bodySmall)
                        }
                        SshStep.LOGIN -> {
                            Text(stringResource(R.string.ssh_verified, candidate?.type ?: "SSH"),
                                style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(!keyMode, { keyMode = false; secret = ""; keyUri = null },
                                    label = { Text(stringResource(R.string.ssh_password)) }, enabled = !busy)
                                FilterChip(keyMode, { keyMode = true; secret = "" },
                                    label = { Text(stringResource(R.string.ssh_private_key)) }, enabled = !busy)
                            }
                            if (keyMode) OutlinedButton({ picker.launch("*/*") }, enabled = !busy) {
                                Text(stringResource(if (keyUri == null) R.string.ssh_select_key else R.string.ssh_replace_key))
                            }
                            OutlinedTextField(secret, { secret = it },
                                label = { Text(stringResource(if (keyMode) R.string.ssh_passphrase else R.string.ssh_password)) },
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                            Text(stringResource(R.string.ssh_ephemeral), style = MaterialTheme.typography.bodySmall)
                        }
                        SshStep.DEVICES -> {
                            if (!busy && devices.isEmpty()) Text(stringResource(R.string.ssh_no_devices))
                            for (device in devices) {
                                val duplicate = devices.count { it.serial == device.serial } > 1
                                OutlinedButton(onClick = { mirror(device) }, enabled = !busy && device.ready && !duplicate,
                                    modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.fillMaxWidth()) {
                                        Text(device.label)
                                        if (device.serial != device.label) Text(device.serial, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                if (duplicate) Text(stringResource(R.string.ssh_duplicate))
                                else if (!device.ready) Text(if (device.state in listOf("UNAUTHORIZED", "AUTHORIZING"))
                                    stringResource(R.string.ssh_unauthorized) else stringResource(R.string.ssh_not_ready, device.state))
                            }
                        }
                    }
                    if (step != SshStep.HOST) TextButton(enabled = !busy, onClick = {
                        resetLogin()
                        error = null
                        step = SshStep.HOST
                    }) { Text(stringResource(R.string.ssh_back)) }
                }
            }
        },
        confirmButton = {
            val enabled = !busy && target != null &&
                (step != SshStep.LOGIN || if (keyMode) keyUri != null else secret.isNotEmpty())
            Button(enabled = enabled, onClick = {
                when (step) {
                    SshStep.HOST -> checkHost()
                    SshStep.VERIFY -> {
                        val fingerprint = requireNotNull(candidate).fingerprint
                        prefs.edit { putString(requireNotNull(pinKey), fingerprint) }
                        savedPin = fingerprint
                        step = SshStep.LOGIN
                    }
                    SshStep.LOGIN, SshStep.DEVICES -> findDevices()
                }
            }) {
                Text(stringResource(when (step) {
                    SshStep.HOST -> R.string.ssh_check
                    SshStep.VERIFY -> R.string.ssh_trust
                    SshStep.LOGIN -> R.string.ssh_find
                    SshStep.DEVICES -> R.string.ssh_refresh
                }))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
