package com.scrcpy.remote

import com.scrcpy.remote.scrcpy.DeviceDisplay
import com.scrcpy.remote.scrcpy.DeviceDisplayListParser
import com.scrcpy.remote.scrcpy.ScrcpySession
import com.scrcpy.remote.scrcpy.ScrcpyServerVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class DeviceDisplayListParserTest {

    /** Reproduces the server's own formatting from LogUtils.buildDisplayListMessage. */
    private fun entry(id: Int, size: String) = "    --display-id=$id    ($size)"

    @Test fun readsEveryDisplayAndItsSize() {
        val output = buildString {
            appendLine("INFO: ${DeviceDisplayListParser.HEADER}")
            appendLine(entry(0, "1080x2400"))
            appendLine(entry(2, "1920x1080"))
        }
        assertEquals(
            listOf(DeviceDisplay(0, 1080, 2400), DeviceDisplay(2, 1920, 1080)),
            DeviceDisplayListParser.parse(output),
        )
    }

    @Test fun readsScrcpy51DisplayMetadataIncludingDpiTypeAndNamesWithParentheses() {
        val output = buildString {
            appendLine("[server] ${DeviceDisplayListParser.HEADER}")
            appendLine(entry(0, """1080x2340 420dpi, internal, "Built-in Screen""""))
            appendLine(entry(2, """1920x1080, virtual, "Desktop""""))
            appendLine(entry(4, """3840x2160 320dpi, external, "LG HDR (HDMI)""""))
        }
        val parsed = DeviceDisplayListParser.parse(output)
        assertEquals(
            listOf(
                DeviceDisplay(0, 1080, 2340, dpi = 420, type = "internal", name = "Built-in Screen"),
                DeviceDisplay(2, 1920, 1080, dpi = 0, type = "virtual", name = "Desktop"),
                DeviceDisplay(4, 3840, 2160, dpi = 320, type = "external", name = "LG HDR (HDMI)"),
            ),
            parsed,
        )
        assertEquals("Built-in Screen · 420 dpi · internal", parsed[0].details)
        assertEquals("Desktop · virtual", parsed[1].details)
    }

    @Test fun aDisplayTheDeviceCannotMeasureIsStillOffered() {
        // scrcpy 5.1 prints "display info unavailable" (and earlier servers printed "size unknown")
        // when it has no DisplayInfo. Dropping the entry would hide a display that can still be mirrored.
        for (unknown in listOf("display info unavailable", "size unknown")) {
            val output = "INFO: ${DeviceDisplayListParser.HEADER}\n" + entry(3, unknown) + "\n"
            val displays = DeviceDisplayListParser.parse(output)
            assertEquals(listOf(DeviceDisplay(3, 0, 0)), displays)
            assertFalse(displays.single().sizeKnown)
        }
    }

    @Test fun aDeviceWithNoDisplaysIsNotTreatedAsAFailure() {
        // The server prints "(none)" rather than omitting the section.
        val output = "INFO: ${DeviceDisplayListParser.HEADER}\n    (none)\n"
        assertEquals(emptyList<DeviceDisplay>(), DeviceDisplayListParser.parseServerOutput(output))
    }

    @Test fun ignoresLogPrefixesAndUnrelatedOutput() {
        val output = """
            INFO: Device: [Google] google sdk_gphone64_x86_64 (Android 16)
            INFO: ${DeviceDisplayListParser.HEADER}
            ${entry(0, "1080x2400")}
            WARN: something unrelated
        """.trimIndent()
        assertEquals(listOf(DeviceDisplay(0, 1080, 2400)), DeviceDisplayListParser.parse(output))
    }

    @Test fun aRepeatedIdIsReportedOnce() {
        val output = "INFO: ${DeviceDisplayListParser.HEADER}\n" +
            entry(0, "1080x2400") + "\n" + entry(0, "1080x2400") + "\n"
        assertEquals(1, DeviceDisplayListParser.parse(output).size)
    }

    @Test fun outputWithoutTheListHeaderIsReportedAsAFailure() {
        // A missing jar makes app_process abort with no Java-level error at all, so "no displays"
        // and "the list never ran" are indistinguishable without checking for the header.
        val failure = assertThrows(IOException::class.java) {
            DeviceDisplayListParser.parseServerOutput("Aborted")
        }
        assertTrue(failure.message, failure.message!!.contains("Aborted"))
        assertTrue(
            assertThrows(IOException::class.java) { DeviceDisplayListParser.parseServerOutput("") }
                .message!!.contains("no output")
        )
    }

    @Test fun theListCommandNeverLetsTheServerDeleteItself() {
        // The server unlinks its own jar on startup when cleanup is enabled, which would remove
        // the deployed server that live sessions reuse.
        val command = ScrcpySession.listDisplaysCommand(ScrcpyServerVersion.V5_0)
        assertTrue(command, command.contains("cleanup=false"))
        assertTrue(command, command.contains("list_displays=true"))
    }
}
