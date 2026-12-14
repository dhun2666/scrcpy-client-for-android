package com.scrcpy.remote.adb

import java.security.SecureRandom
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Ephemeral one-time Wireless Debugging QR pairing credentials (`WIFI:T:ADB;S:<name>;P:<pass>;;`).
 *
 * Kept strictly in transient memory while the QR pairing dialog is waiting; [toString] redacts the
 * password so debug logs cannot capture it.
 */
class QrPairingCredentials(
    val serviceName: String,
    val password: String,
) {
    init {
        require(serviceName.isNotBlank() && serviceName.all { it in SAFE_CHARS || it == '-' }) {
            "Unsafe QR pairing service name"
        }
        require(password.length >= 8 && password.all { it in SAFE_CHARS }) {
            "Unsafe QR pairing password"
        }
    }

    val qrPayload: String get() = "WIFI:T:ADB;S:$serviceName;P:$password;;"

    override fun toString(): String = "QrPairingCredentials(serviceName=$serviceName, password=<redacted>)"

    companion object {
        private const val SAFE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

        fun generate(random: SecureRandom = SecureRandom()): QrPairingCredentials =
            QrPairingCredentials(
                serviceName = "studio-" + randomToken(10, random),
                password = randomToken(12, random),
            )

        private fun randomToken(length: Int, random: SecureRandom): String =
             buildString(length) {
                repeat(length) {
                    append(SAFE_CHARS[random.nextInt(SAFE_CHARS.length)])
                }
            }
    }
}

data class ResolvedPairingEndpoint(
    val host: String,
    val port: Int,
)

sealed interface PairingDiscoveryResult {
    data class Found(val endpoint: ResolvedPairingEndpoint) : PairingDiscoveryResult
    data object TimedOut : PairingDiscoveryResult
    data object Failed : PairingDiscoveryResult
}

/**
 * Waits for a scanned Wireless Debugging QR code to advertise its matching `_adb-tls-pairing._tcp.`
 * mDNS service on the local network and returns its resolved numeric host and pairing port.
 */
class PairingDiscovery(
    private val browserFactory: (expectedServiceName: String) -> AdbServiceBrowser,
    private val deadlineMillis: Long = DEFAULT_DEADLINE_MS,
) {
    suspend fun awaitEndpoint(expectedServiceName: String): PairingDiscoveryResult {
        require(expectedServiceName.isNotBlank()) { "Expected service name cannot be blank" }
        return withTimeoutOrNull(deadlineMillis) {
            suspendCancellableCoroutine { continuation ->
                var completed = false
                var registration: java.io.Closeable? = null

                fun finish(result: PairingDiscoveryResult) {
                    if (completed) return
                    completed = true
                    try {
                        registration?.close()
                    } catch (_: Throwable) {
                    }
                    if (continuation.isActive) continuation.resume(result)
                }

                val listener = object : AdbServiceBrowser.Listener {
                    override fun onFound(id: String) = Unit

                    override fun onResolved(id: String, service: DiscoveredAdbService) {
                        if (service.port !in 1..65535) return
                        val host = selectPreferredHost(service.hosts) ?: return
                        finish(PairingDiscoveryResult.Found(ResolvedPairingEndpoint(host, service.port)))
                    }

                    override fun onResolutionFailed(id: String) = Unit

                    override fun onLost(id: String) = Unit

                    override fun onFailure(errorCode: Int?) {
                        finish(PairingDiscoveryResult.Failed)
                    }
                }

                val started = try {
                    browserFactory(expectedServiceName).start(listener)
                } catch (_: Throwable) {
                    finish(PairingDiscoveryResult.Failed)
                    return@suspendCancellableCoroutine
                }
                registration = started
                if (completed) {
                    try {
                        started.close()
                    } catch (_: Throwable) {
                    }
                } else {
                    continuation.invokeOnCancellation {
                        try {
                            started.close()
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        } ?: PairingDiscoveryResult.TimedOut
    }

    companion object {
        const val DEFAULT_DEADLINE_MS = 90_000L
        const val PAIRING_SERVICE_TYPE = "_adb-tls-pairing._tcp."

        /**
         * Chooses a usable numeric host from a resolved mDNS service, preferring IPv4 when both
         * IPv4 and IPv6 addresses are advertised so saved addresses remain human-readable.
         */
        fun selectPreferredHost(rawHosts: Iterable<String>): String? {
            val candidates = rawHosts.mapNotNull { raw ->
                val trimmed = raw.trim().removePrefix("/").removeSurrounding("[", "]")
                if (trimmed.isEmpty()) return@mapNotNull null
                val identity = EndpointHost.normalize(trimmed) ?: return@mapNotNull null
                when {
                    identity.startsWith("ip4:") -> {
                        val v4 = identity.removePrefix("ip4:")
                        if (v4 == "0.0.0.0" || v4.startsWith("127.")) null else v4
                    }
                    identity.startsWith("ip6:") -> {
                        val hex = identity.removePrefix("ip6:").substringBefore('%')
                        if (hex == "0".repeat(32) || hex == "0".repeat(31) + "1") null else trimmed
                    }
                    else -> null
                }
            }
            return candidates.firstOrNull { ':' !in it } ?: candidates.firstOrNull()
        }
    }
}
