package com.scrcpy.remote.ssh

import com.scrcpy.remote.adb.EndpointHost
import com.scrcpy.remote.adb.HostPort

internal fun validSshUser(user: String) =
    user.length in 1..128 && user.none { it.isISOControl() || it.isWhitespace() }

internal fun sshPinKey(host: String, port: Int): String? =
    EndpointHost.normalize(host)?.let { "$it:$port" }

/** A draft only. The user reviews the separate fields before a host check can start. */
internal data class SshAddress(val host: String, val port: Int?, val user: String?) {
    val hasDetails get() = port != null || user != null

    companion object {
        // Reject credential-bearing user info before it can enter a visible address field.
        fun containsCredentials(input: String): Boolean {
            if ('@' !in input) return false
            val prefix = input.substringBeforeLast('@').substringAfter("://")
            return prefix.any { it == ':' || it == '%' || it == '@' }
        }

        fun parse(input: String): SshAddress? {
            if (input.length !in 1..400 || input.any { it.isWhitespace() || it.isISOControl() }) return null
            val uri = input.startsWith("ssh://", ignoreCase = true)
            val authority = if (uri) input.drop(6) else input
            if (authority.any { it in "/\\?#" }) return null
            val user = if ('@' in authority) authority.substringBefore('@') else null
            if (user != null && (!validSshUser(user) || containsCredentials(input))) return null
            val address = authority.substringAfter('@')
            HostPort.parse(address)?.let { return SshAddress(it.host, it.port, user) }
            if (uri && ':' in address && !address.startsWith('[')) return null
            if (EndpointHost.normalize(address) == null) return null
            return SshAddress(HostPort.unbracket(address), null, user)
        }
    }
}
