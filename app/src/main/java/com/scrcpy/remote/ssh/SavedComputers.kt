package com.scrcpy.remote.ssh

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement

/** Local connection details and display names. Host trust is checked separately on every sign-in. */
internal object SavedComputers {
    const val KEY = "saved_computers_v1"
    const val LIMIT = 8

    const val MAX_NICKNAME = 48

    fun validNickname(value: String) = value.length <= MAX_NICKNAME &&
        value.none { it.isISOControl() || it in '\u2028'..'\u202e' || it in '\u2066'..'\u2069' }

    fun matchesSearch(entry: SshEndpoint, query: String): Boolean {
        val term = query.trim()
        return entry.nickname.contains(term, ignoreCase = true) ||
            (entry.user + "@" + entry.address).contains(term, ignoreCase = true)
    }

    fun matches(a: SshEndpoint, b: SshEndpoint) = a.pinKey == b.pinKey && a.user == b.user

    fun decode(raw: String?): List<SshEndpoint> {
        if (raw.isNullOrEmpty() || raw.length > 32_768) return emptyList()
        val entries = try {
            Json.parseToJsonElement(raw) as? JsonArray ?: return emptyList()
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        // Validate each record independently. A rejected account must not hide valid neighbors.
        return entries.asSequence().mapNotNull { item ->
            try {
                Json.decodeFromJsonElement<SshEndpoint>(item)
            } catch (_: IllegalArgumentException) {
                null
            }
        }.distinctBy { it.pinKey to it.user }.take(LIMIT).toList()
    }

    fun encode(entries: List<SshEndpoint>): String {
        require(entries.size <= LIMIT)
        return Json.encodeToString(entries)
    }
}
