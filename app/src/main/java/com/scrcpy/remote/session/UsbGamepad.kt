package com.scrcpy.remote.session

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Only an explicit choice in the current mirror may open USB. Never retain permission callbacks. */
internal object UsbGamepad {
    class PermissionDenied : IOException()

    // Finish neutral/unregister/close before a subsequent activation can register the same HID id.
    private val port = Mutex()

    fun devices(context: Context): List<UsbDevice> =
        context.getSystemService(UsbManager::class.java)?.deviceList?.values.orEmpty().sortedBy { it.deviceId }

    suspend fun connect(
        context: Context,
        device: UsbDevice,
        serial: () -> String,
        onReady: (UsbGamepadQueue) -> Unit,
    ) {
        val manager = context.getSystemService(UsbManager::class.java) ?: throw IOException()
        fun attached() = manager.deviceList[device.deviceName]?.let {
            it.vendorId == device.vendorId && it.productId == device.productId
        } == true
        val queue = UsbGamepadQueue()
        val permission = CompletableDeferred<Unit>()
        val action = "${context.packageName}.USB_GAMEPAD.${UUID.randomUUID()}"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    action -> permission.complete(Unit)
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> if (!attached()) {
                        permission.complete(Unit)
                        queue.fail()
                    }
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            if (!attached()) throw IOException()
            if (!manager.hasPermission(device)) {
                val callback = PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
                try {
                    manager.requestPermission(device, callback)
                    withTimeoutOrNull(60_000) { permission.await() } ?: throw PermissionDenied()
                    // Immutable intents do not need (or trust) any permission extras.
                    if (!manager.hasPermission(device)) throw PermissionDenied()
                } finally {
                    callback.cancel()
                }
            }
            withContext(Dispatchers.IO) {
                port.withLock {
                    val expected = serial()
                    currentCoroutineContext().ensureActive()
                    if (!attached()) throw IOException()
                    val connection = manager.openDevice(device) ?: throw IOException()
                    try {
                        val hid = AoaGamepad { type, request, value, index, data ->
                            connection.controlTransfer(type, request, value, index, data, data.size, 500)
                        }
                        hid.run(expected, connection.serial) { send ->
                            withContext(Dispatchers.Main) { onReady(queue) }
                            while (true) {
                                val data = queue.next()
                                currentCoroutineContext().ensureActive()
                                send(data)
                            }
                        }
                    } finally {
                        connection.close()
                    }
                }
            }
        } finally {
            context.unregisterReceiver(receiver)
        }
    }
}
