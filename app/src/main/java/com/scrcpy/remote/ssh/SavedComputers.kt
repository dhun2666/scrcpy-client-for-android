package com.scrcpy.remote.ssh

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Only connection details belong here. Host trust is checked independently on every sign-in. */
internal object SavedComputers {
    const val KEY = "saved_computers_v1"
    const val LIMIT = 8

    fun matches(a: SshEndpoint, b: SshEndpoint) = a.pinKey == b.pinKey && a.user == b.user

    fun decode(raw: String?): List<SshEndpoint> {
        if (raw.isNullOrEmpty() || raw.length > 32_768) return emptyList()
        return try {
            Json.decodeFromString<List<SshEndpoint>>(raw)
                .distinctBy { it.pinKey to it.user }
                .take(LIMIT)
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    fun encode(entries: List<SshEndpoint>): String {
        require(entries.size <= LIMIT)
        return Json.encodeToString(entries)
    }
}
