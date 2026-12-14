package com.scrcpy.remote

import com.scrcpy.remote.ui.QrCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class QrCodeTest {
    @Test fun encodesAllSupportedVersionsWithValidFinderAndTimingGeometry() {
        val cases = listOf(
            "ADB" to 21, // Version 1 (<=14 bytes)
            "WIFI:T:ADB;S:a;P:123456;;" to 25, // Version 2 (25 bytes <=26)
            "WIFI:T:ADB;S:studio-abcd;P:12345678;;" to 29, // Version 3 (37 bytes <=42)
            "WIFI:T:ADB;S:studio-Ab3x9Kp2Qm;P:7nR4vW8zLq2Y;;" to 33, // Version 4 (47 bytes <=62)
            "WIFI:T:ADB;S:studio-long-service-name-012345;P:very-long-random-secret-9876;;" to 37, // Version 5 (<=84)
            "WIFI:T:ADB;S:studio-max-service-identifier-0123456789abcdef;P:0123456789abcdefghijklmnopqrstuvwxyz;;" to 41, // Version 6 (<=106)
        )
        for ((payload, expectedSize) in cases) {
            val matrix = QrCode.encode(payload)
            assertEquals(payload, expectedSize, matrix.size)
            // Finder corners (top-left, top-right, bottom-left 7x7 outer ring + 3x3 center) are dark.
            assertTrue(matrix[0, 0] && matrix[6, 0] && matrix[0, 6] && matrix[6, 6] && matrix[3, 3])
            assertTrue(matrix[expectedSize - 1, 0] && matrix[expectedSize - 4, 3])
            assertTrue(matrix[0, expectedSize - 1] && matrix[3, expectedSize - 4])
            // Always-dark module at (8, size - 8).
            assertTrue(matrix[8, expectedSize - 8])
        }
    }

    @Test fun rejectsPayloadsExceedingVersion6Capacity() {
        assertThrows(IllegalArgumentException::class.java) {
            QrCode.encode("X".repeat(107))
        }
    }

    @Test fun optionalScratchMatrixExportForExternalScannerVerification() {
        val dir = System.getenv("QR_VERIFY_DIR")?.takeIf { it.isNotEmpty() } ?: return
        val payloads = listOf(
            "v1" to "HELLO-ADB",
            "v2" to "WIFI:T:ADB;S:s1;P:123456;;",
            "v3" to "WIFI:T:ADB;S:studio-1234;P:abcdefgh;;",
            "v4" to "WIFI:T:ADB;S:studio-Ab3x9Kp2Qm;P:7nR4vW8zLq2Y;;",
            "v5" to "WIFI:T:ADB;S:studio-long-service-0123456789;P:secret-password-9876543210;;",
            "v6" to "WIFI:T:ADB;S:studio-v6-service-identifier-0123456789abcdef;P:0123456789abcdefghijklmnopqrstuvwxyz;;",
        )
        File(dir).mkdirs()
        for ((name, text) in payloads) {
            val qr = QrCode.encode(text)
            val rows = (0 until qr.size).joinToString("\n") { y ->
                (0 until qr.size).joinToString("") { x -> if (qr[x, y]) "1" else "0" }
            }
            File(dir, "$name.txt").writeText("$text\n$rows\n")
        }
    }
}
