package com.scrcpy.remote.adb

/** Form input is checked as a whole. Dropping a character could select a different device. */
internal fun parsePort(text: String): Int? {
    if (text.length !in 1..5 || text.any { it !in '0'..'9' }) return null
    return text.toInt().takeIf { it in 1..65535 }
}

internal fun validPairingCode(text: String) = text.length == 6 && text.all { it in '0'..'9' }

internal data class HostPort(val host: String, val port: Int) {
    companion object {
        /** Only explicit host:port pairs. In particular, never split an unbracketed IPv6 address. */
        fun parse(text: String): HostPort? {
            if (text.length !in 3..259 || text.any { it.isWhitespace() || it.isISOControl() }) return null
            val separator = text.lastIndexOf(':')
            if (separator < 1 || (text.indexOf(':') != separator && text[separator - 1] != ']')) return null
            val port = parsePort(text.substring(separator + 1)) ?: return null
            val raw = text.substring(0, separator)
            if (EndpointHost.normalize(raw) == null) return null
            return HostPort(unbracket(raw), port)
        }

        /** Called only for validated hosts. Decode a bracketed zone delimiter once. */
        fun unbracket(raw: String): String {
            if (!raw.startsWith('[')) return raw
            val literal = raw.removeSurrounding("[", "]")
            return if (literal.substringAfter("%25", "").isNotEmpty()) literal.replaceFirst("%25", "%") else literal
        }
    }
}
