package com.scrcpy.remote.scrcpy

import java.io.IOException

/** One display the device reported, with its size and scrcpy 5.1 density/type/name metadata when known. */
data class DeviceDisplay(
    val id: Int,
    val width: Int,
    val height: Int,
    val dpi: Int = 0,
    val type: String? = null,
    val name: String? = null,
) {
    /** The device reports `display info unavailable` (or `size unknown`) when it cannot read DisplayInfo. */
    val sizeKnown: Boolean get() = width > 0 && height > 0

    /** Extra metadata reported by scrcpy 5.1 (`"Built-in Screen" · 420 dpi · internal`), or null when absent. */
    val details: String?
        get() = listOfNotNull(
            name?.takeIf { it.isNotBlank() },
            dpi.takeIf { it > 1 }?.let { "$it dpi" },
            type?.takeIf { it.isNotBlank() },
        ).joinToString(" · ").ifEmpty { null }
}

/**
 * Reads the display list the scrcpy server prints for `list_displays=true`.
 *
 * `scrcpy 5.1` includes optional density, display type, and quoted display name alongside the
 * pixel dimensions (or `display info unavailable` when `DisplayInfo` is missing):
 *
 * ```
 * List of displays:
 *     --display-id=0    (1080x2340 420dpi, internal, "Built-in Screen")
 *     --display-id=2    (1920x1080, virtual, "Desktop")
 *     --display-id=3    (display info unavailable)
 * ```
 *
 * Legacy `(1080x2400)` and `(size unknown)` lines remain accepted as well. A device with nothing
 * to report prints `(none)` instead of any entry, which is a successful listing rather than a failure.
 *
 * Pure so the format can be tested without a device.
 */
object DeviceDisplayListParser {

    /** Header the server prints before the entries. */
    const val HEADER = "List of displays:"

    private val ENTRY_LINE = Regex("""--display-id=(\d+)\s*\((.*)\)\s*$""")
    private val KNOWN_DESC = Regex("""^(\d+)x(\d+)(?:\s+(\d+)dpi)?(?:,\s*([a-z_]+))?(?:,\s*"(.*)")?$""")

    fun parse(output: String): List<DeviceDisplay> {
        val displays = mutableListOf<DeviceDisplay>()
        for (raw in output.lineSequence()) {
            val lineMatch = ENTRY_LINE.find(raw.trimEnd('\r')) ?: continue
            val id = lineMatch.groupValues[1].toIntOrNull() ?: continue
            val body = lineMatch.groupValues[2].trim()
            if (body == "display info unavailable" || body == "size unknown") {
                displays += DeviceDisplay(id, 0, 0)
                continue
            }
            val desc = KNOWN_DESC.matchEntire(body) ?: continue
            val width = desc.groupValues[1].toIntOrNull() ?: continue
            val height = desc.groupValues[2].toIntOrNull() ?: continue
            val dpi = desc.groupValues[3].toIntOrNull() ?: 0
            val type = desc.groupValues[4].takeIf { it.isNotEmpty() }
            val name = desc.groups[5]?.value?.takeIf { it.isNotEmpty() }
            displays += DeviceDisplay(id, width, height, dpi = dpi, type = type, name = name)
        }
        // A device can repeat an id across the listing; keep the first description of each.
        return displays.distinctBy { it.id }
    }

    /**
     * Parses server output, rejecting output that never reached the listing stage so the caller
     * reports a failure instead of a device that appears to have no displays at all.
     */
    @Throws(IOException::class)
    fun parseServerOutput(output: String): List<DeviceDisplay> {
        if (!output.contains(HEADER)) {
            throw IOException(
                "The device did not return its displays: " +
                    output.trim().ifBlank { "no output" }.take(200)
            )
        }
        return parse(output)
    }
}
