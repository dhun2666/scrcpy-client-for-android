package com.scrcpy.remote.ui

import com.scrcpy.remote.R
import com.scrcpy.remote.adb.EndpointHost
import com.scrcpy.remote.adb.HostPort
import com.scrcpy.remote.data.SavedDevice
import com.scrcpy.remote.data.sameEndpoint
import java.text.Collator
import java.text.Normalizer

internal enum class DeviceFilter(val label: Int) {
    ALL(R.string.device_filter_all),
    FAVORITES(R.string.device_filter_favorites),
    CUSTOM(R.string.device_filter_custom),
    GLOBAL(R.string.device_settings_global_summary);

    fun includes(device: SavedDevice) = when (this) {
        ALL -> true
        FAVORITES -> device.isFavorite
        CUSTOM -> device.mirroringSettings != null
        GLOBAL -> device.mirroringSettings == null
    }
}

private fun String.composed() = Normalizer.normalize(this, Normalizer.Form.NFC)

/** A pasted connection link is a local lookup only. Ignore its name and session options. */
internal class DeviceSearch(query: String) {
    private val term = query.trim().composed()
    private val isLink = term.startsWith("scrcpy://", ignoreCase = true)
    private val link = if (isLink) parseLinkEndpoint(term) else null
    private val pair = if (!isLink && ':' in term) HostPort.parse(term) else null
    private val hostKey = when {
        isLink || pair != null -> null
        ':' in term || '.' in term || term.any { it.code > 127 } -> EndpointHost.normalize(term)
        else -> null
    }

    fun matches(device: SavedDevice): Boolean {
        if (term.isEmpty()) return true
        if (isLink) return link != null && sameEndpoint(device.host, device.port, link.host, link.port)
        if (device.name.composed().contains(term, ignoreCase = true)) return true
        // Keep substring search while the user types a host or port. Interface names in a
        // scoped address are case-sensitive, even though IPv6 hex digits are not.
        val scoped = '%' in term
        if (device.host.contains(term, ignoreCase = !scoped) ||
            device.address.contains(term, ignoreCase = !scoped)) return true
        if (pair != null) return sameEndpoint(device.host, device.port, pair.host, pair.port)
        return hostKey != null && hostKey == EndpointHost.normalize(device.host)
    }
}

internal fun visibleDevices(
    devices: List<SavedDevice>,
    query: String,
    filter: DeviceFilter = DeviceFilter.ALL,
): List<SavedDevice> {
    val search = DeviceSearch(query)
    val names = Collator.getInstance().apply { strength = Collator.SECONDARY }
    return devices.filter { filter.includes(it) && search.matches(it) }.sortedWith(
        compareByDescending<SavedDevice> { it.isFavorite }
            .thenComparator { first, second -> names.compare(first.name, second.name) },
    )
}
