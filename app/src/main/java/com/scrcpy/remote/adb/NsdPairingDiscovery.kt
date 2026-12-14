package com.scrcpy.remote.adb

import android.annotation.SuppressLint
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ext.SdkExtensions
import android.util.Log
import java.io.Closeable
import java.util.ArrayDeque
import java.util.Locale

/**
 * Discovers the `_adb-tls-pairing._tcp.` mDNS service advertised by an Android 11+ device right
 * after its camera scans our Wireless Debugging QR code.
 */
class NsdPairingDiscovery(
    context: Context,
    deadlineMillis: Long = PairingDiscovery.DEFAULT_DEADLINE_MS,
) {
    private val application = context.applicationContext
    private val discovery = PairingDiscovery(
        browserFactory = { expectedServiceName ->
            AdbServiceBrowser { listener ->
                val manager = checkNotNull(application.getSystemService(NsdManager::class.java))
                val multicast = if (Build.VERSION.SDK_INT < 34) {
                    checkNotNull(application.getSystemService(WifiManager::class.java))
                        .createMulticastLock("scrcpy-adb-qr-pairing")
                        .apply { setReferenceCounted(false) }
                } else null
                val registration = Registration(manager, expectedServiceName, listener)
                try {
                    multicast?.acquire()
                    registration.start()
                    Closeable {
                        try {
                            registration.close()
                        } finally {
                            if (multicast?.isHeld == true) multicast.release()
                        }
                    }
                } catch (error: Throwable) {
                    registration.close()
                    if (multicast?.isHeld == true) multicast.release()
                    throw error
                }
            }
        },
        deadlineMillis = deadlineMillis,
    )

    suspend fun awaitEndpoint(expectedServiceName: String): PairingDiscoveryResult =
        discovery.awaitEndpoint(expectedServiceName)

    @Suppress("DEPRECATION")
    private class Registration(
        private val manager: NsdManager,
        private val expectedServiceName: String,
        listener: AdbServiceBrowser.Listener,
    ) : Closeable {
        private class Service(val key: String, val info: NsdServiceInfo)
        private class Resolution(val service: Service, val listener: NsdManager.ResolveListener)

        private val lock = Any()
        private var closed = false
        private var discoveryStarted = false
        private var callback: AdbServiceBrowser.Listener? = listener
        private val services = mutableMapOf<String, Service>()
        private val pending = ArrayDeque<Service>()
        private var resolution: Resolution? = null
        private val canCancelResolution = Build.VERSION.SDK_INT >= 34 ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) >= 7)

        private val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                synchronized(lock) { callback?.onFailure(errorCode) }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                synchronized(lock) { if (!closed) callback?.onFailure(null) }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                synchronized(lock) { callback?.onFailure(errorCode) }
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                synchronized(lock) {
                    if (closed || !matchesExpectedPairingService(serviceInfo)) return
                    val key = serviceKey(serviceInfo)
                    if (key in services) return
                    val service = Service(key, serviceInfo)
                    services[key] = service
                    pending.addLast(service)
                    callback?.onFound(key)
                    resolveNext()
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                synchronized(lock) {
                    if (closed || !matchesExpectedPairingService(serviceInfo)) return
                    val key = serviceKey(serviceInfo)
                    services.remove(key)
                    pending.removeAll { it.key == key }
                    callback?.onLost(key)
                    val active = resolution
                    if (active?.service?.key == key && canCancelResolution) {
                        resolution = null
                        cancelResolution(active)
                        resolveNext()
                    }
                }
            }
        }

        fun start() {
            synchronized(lock) {
                check(!closed)
                discoveryStarted = true
                manager.discoverServices(
                    PairingDiscovery.PAIRING_SERVICE_TYPE,
                    NsdManager.PROTOCOL_DNS_SD,
                    discoveryListener,
                )
            }
        }

        private fun resolveNext() {
            if (closed || resolution != null) return
            while (pending.isNotEmpty()) {
                val service = pending.removeFirst()
                if (services[service.key] !== service) continue
                val resolver = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        finishResolution(this, null)
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        finishResolution(this, serviceInfo)
                    }
                }
                resolution = Resolution(service, resolver)
                try {
                    manager.resolveService(service.info, resolver)
                    return
                } catch (error: Exception) {
                    resolution = null
                    Log.w(TAG, "QR pairing NSD resolution failed", error)
                    callback?.onResolutionFailed(service.key)
                }
            }
        }

        private fun finishResolution(resolver: NsdManager.ResolveListener, resolved: NsdServiceInfo?) {
            synchronized(lock) {
                val active = resolution ?: return
                if (closed || active.listener !== resolver) return
                resolution = null
                val service = active.service
                if (services[service.key] === service) {
                    if (resolved != null && matchesExpectedPairingService(resolved)) {
                        val hosts = if (Build.VERSION.SDK_INT >= 34) {
                            resolved.hostAddresses.mapNotNull { it.hostAddress }
                        } else {
                            listOfNotNull(resolved.host?.hostAddress)
                        }
                        callback?.onResolved(service.key, DiscoveredAdbService(hosts, resolved.port))
                    } else {
                        callback?.onResolutionFailed(service.key)
                    }
                }
                resolveNext()
            }
        }

        override fun close() {
            synchronized(lock) {
                if (closed) return
                closed = true
                callback = null
                services.clear()
                pending.clear()
                val active = resolution
                resolution = null
                if (active != null) cancelResolution(active)
                if (discoveryStarted) {
                    try {
                        manager.stopServiceDiscovery(discoveryListener)
                    } catch (error: Exception) {
                        Log.d(TAG, "QR pairing NSD discovery already stopped", error)
                    }
                }
            }
        }

        private fun matchesExpectedPairingService(info: NsdServiceInfo): Boolean =
            !info.serviceName.isNullOrBlank() &&
                NsdServiceTypes.matches(info.serviceType, PairingDiscovery.PAIRING_SERVICE_TYPE) &&
                info.serviceName.trim().equals(expectedServiceName, ignoreCase = true)

        private fun serviceKey(info: NsdServiceInfo): String {
            val network = if (Build.VERSION.SDK_INT >= 33) info.network?.networkHandle else null
            return "${info.serviceName.lowercase(Locale.ROOT)}|${NsdServiceTypes.canonical(info.serviceType)}|$network"
        }

        @SuppressLint("NewApi")
        private fun cancelResolution(active: Resolution) {
            if (canCancelResolution) {
                try {
                    manager.stopServiceResolution(active.listener)
                } catch (error: Exception) {
                    Log.d(TAG, "QR pairing NSD resolution already finished", error)
                }
            }
        }
    }

    private companion object {
        const val TAG = "AdbQrPairingDiscovery"
    }
}
