package com.scrcpy.remote.ssh

import com.scrcpy.remote.adb.EndpointHost

internal fun sshPort(text: String): Int? {
    if (text.length !in 1..5 || text.any { it !in '0'..'9' }) return null
    return text.toInt().takeIf { it in 1..65535 }
}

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
            // Only a bracketed IPv6 address can supply a port. Never split the last IPv6 word.
            val separator = when {
                address.startsWith('[') -> address.indexOf("]:").let { if (it < 0) -1 else it + 1 }
                address.count { it == ':' } == 1 -> address.indexOf(':')
                uri && ':' in address -> return null
                else -> -1
            }
            val port = if (separator < 0) null else sshPort(address.substring(separator + 1)) ?: return null
            val raw = if (separator < 0) address else address.substring(0, separator)
            if (EndpointHost.normalize(raw) == null) return null
            val host = if (raw.startsWith('[')) {
                val literal = raw.removeSurrounding("[", "]")
                if (literal.substringAfter("%25", "").isNotEmpty()) literal.replaceFirst("%25", "%") else literal
            } else raw
            return SshAddress(host, port, user)
        }
    }
}
