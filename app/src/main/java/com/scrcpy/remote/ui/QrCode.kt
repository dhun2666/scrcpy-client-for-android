package com.scrcpy.remote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.floor

/**
 * Dependency-free ISO/IEC 18004 QR Code encoder (Byte mode, Error Correction Level M, Versions 1..6).
 *
 * Encodes wireless-debugging pairing payloads (`WIFI:T:ADB;S:...;P:...;;`) locally in memory with
 * no external barcode runtime dependency.
 */
internal class QrMatrix(
    val size: Int,
    private val modules: BooleanArray,
) {
    init {
        require(size > 0 && modules.size == size * size) { "Invalid QR matrix dimensions" }
    }

    operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}

internal object QrCode {
    private data class VersionSpec(
        val version: Int,
        val dataCodewordsPerBlock: Int,
        val ecCodewordsPerBlock: Int,
        val blocks: Int,
        val alignmentCenters: IntArray,
    ) {
        val size: Int get() = 17 + version * 4
        val totalDataCodewords: Int get() = dataCodewordsPerBlock * blocks
        // Byte mode header: 4-bit mode (0100) + 8-bit byte count (for versions 1..9) = 12 bits -> leaves totalData - 2 bytes.
        val maxPayloadBytes: Int get() = totalDataCodewords - 2
    }

    // ISO/IEC 18004 Table 9 — Error Correction Level M (15% recovery), Versions 1..6.
    private val VERSIONS = listOf(
        VersionSpec(version = 1, dataCodewordsPerBlock = 16, ecCodewordsPerBlock = 10, blocks = 1, alignmentCenters = intArrayOf()),
        VersionSpec(version = 2, dataCodewordsPerBlock = 28, ecCodewordsPerBlock = 16, blocks = 1, alignmentCenters = intArrayOf(6, 18)),
        VersionSpec(version = 3, dataCodewordsPerBlock = 44, ecCodewordsPerBlock = 26, blocks = 1, alignmentCenters = intArrayOf(6, 22)),
        VersionSpec(version = 4, dataCodewordsPerBlock = 32, ecCodewordsPerBlock = 18, blocks = 2, alignmentCenters = intArrayOf(6, 26)),
        VersionSpec(version = 5, dataCodewordsPerBlock = 43, ecCodewordsPerBlock = 24, blocks = 2, alignmentCenters = intArrayOf(6, 30)),
        VersionSpec(version = 6, dataCodewordsPerBlock = 27, ecCodewordsPerBlock = 16, blocks = 4, alignmentCenters = intArrayOf(6, 34)),
    )

    fun encode(text: String): QrMatrix = encode(text.encodeToByteArray())

    fun encode(payload: ByteArray): QrMatrix {
        val spec = VERSIONS.firstOrNull { payload.size <= it.maxPayloadBytes }
            ?: throw IllegalArgumentException("Payload of ${payload.size} bytes exceeds QR Version 6-M limit")
        val dataCodewords = encodeDataCodewords(payload, spec.totalDataCodewords)
        val interleaved = interleaveWithEc(dataCodewords, spec)

        val size = spec.size
        val baseModules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)
        drawFunctionPatterns(spec, size, baseModules, isFunction)
        placeCodewords(interleaved, size, baseModules, isFunction)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestGrid = baseModules
        for (mask in 0..7) {
            val candidate = baseModules.copyOf()
            applyMask(mask, size, candidate, isFunction)
            drawFormatBits(mask, size, candidate, isFunction)
            val penalty = penaltyScore(size, candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestGrid = candidate
            }
        }
        // Ensure bestMask is recorded consistently.
        check(bestMask in 0..7)
        return QrMatrix(size, bestGrid)
    }

    private fun encodeDataCodewords(payload: ByteArray, totalDataCodewords: Int): IntArray {
        val totalBits = totalDataCodewords * 8
        val bits = ArrayList<Int>(totalBits)
        fun appendBits(value: Int, length: Int) {
            for (shift in length - 1 downTo 0) {
                bits.add((value ushr shift) and 1)
            }
        }
        // Byte mode indicator = 0100, followed by 8-bit character count (Versions 1..9).
        appendBits(0b0100, 4)
        appendBits(payload.size, 8)
        for (b in payload) {
            appendBits(b.toInt() and 0xFF, 8)
        }
        val terminator = minOf(4, totalBits - bits.size)
        repeat(terminator) { bits.add(0) }
        while (bits.size % 8 != 0) bits.add(0)
        val padBytes = intArrayOf(0xEC, 0x11)
        var padIndex = 0
        while (bits.size < totalBits) {
            appendBits(padBytes[padIndex % 2], 8)
            padIndex++
        }
        return IntArray(totalDataCodewords) { index ->
            var byteVal = 0
            for (bit in 0 until 8) {
                byteVal = (byteVal shl 1) or bits[index * 8 + bit]
            }
            byteVal
        }
    }

    private fun interleaveWithEc(data: IntArray, spec: VersionSpec): IntArray {
        val dataBlocks = Array(spec.blocks) { block ->
            val start = block * spec.dataCodewordsPerBlock
            IntArray(spec.dataCodewordsPerBlock) { i -> data[start + i] }
        }
        val generator = reedSolomonGenerator(spec.ecCodewordsPerBlock)
        val ecBlocks = Array(spec.blocks) { block ->
            reedSolomonRemainder(dataBlocks[block], generator)
        }
        val result = IntArray(spec.totalDataCodewords + spec.ecCodewordsPerBlock * spec.blocks)
        var pos = 0
        for (i in 0 until spec.dataCodewordsPerBlock) {
            for (b in 0 until spec.blocks) {
                result[pos++] = dataBlocks[b][i]
            }
        }
        for (i in 0 until spec.ecCodewordsPerBlock) {
            for (b in 0 until spec.blocks) {
                result[pos++] = ecBlocks[b][i]
            }
        }
        return result
    }

    private fun drawFunctionPatterns(
        spec: VersionSpec,
        size: Int,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        fun setFunction(x: Int, y: Int, dark: Boolean) {
            if (x !in 0 until size || y !in 0 until size) return
            val idx = y * size + x
            modules[idx] = dark
            isFunction[idx] = true
        }

        fun drawFinder(centerX: Int, centerY: Int) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    val dark = dist != 2 && dist != 4
                    setFunction(centerX + dx, centerY + dy, dark)
                }
            }
        }

        // Three finder patterns with 1-module white separators.
        drawFinder(3, 3)
        drawFinder(size - 4, 3)
        drawFinder(3, size - 4)

        // Timing patterns along row 6 and column 6.
        for (i in 0 until size) {
            if (!isFunction[6 * size + i]) setFunction(i, 6, i % 2 == 0)
            if (!isFunction[i * size + 6]) setFunction(6, i, i % 2 == 0)
        }

        // Alignment patterns (skipping the three finder corners).
        val centers = spec.alignmentCenters
        for (cy in centers) {
            for (cx in centers) {
                val overlapsFinder = (cx == 6 && cy == 6) ||
                    (cx == 6 && cy == size - 7) ||
                    (cx == size - 7 && cy == 6)
                if (overlapsFinder) continue
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                        setFunction(cx + dx, cy + dy, dist != 1)
                    }
                }
            }
        }

        // Dark module + reserved format information strips.
        drawFormatBits(mask = 0, size = size, modules = modules, isFunction = isFunction)
    }

    private fun drawFormatBits(
        mask: Int,
        size: Int,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        fun put(x: Int, y: Int, bit: Boolean) {
            val idx = y * size + x
            modules[idx] = bit
            isFunction[idx] = true
        }
        // Error Correction Level M = 00 in format info.
        val data = (0b00 shl 3) or mask
        var rem = data
        repeat(10) {
            rem = (rem shl 1) xor (((rem ushr 9) and 1) * 0x537)
        }
        val bits = ((data shl 10) or rem) xor 0x5412

        // First copy around top-left finder.
        for (i in 0..5) put(8, i, ((bits ushr i) and 1) != 0)
        put(8, 7, ((bits ushr 6) and 1) != 0)
        put(8, 8, ((bits ushr 7) and 1) != 0)
        put(7, 8, ((bits ushr 8) and 1) != 0)
        for (i in 9..14) put(14 - i, 8, ((bits ushr i) and 1) != 0)

        // Second copy along top-right and bottom-left finders.
        for (i in 0..7) put(size - 1 - i, 8, ((bits ushr i) and 1) != 0)
        for (i in 8..14) put(8, size - 15 + i, ((bits ushr i) and 1) != 0)
        // Always-dark module per ISO/IEC 18004 §7.9.
        put(8, size - 8, true)
    }

    private fun placeCodewords(
        codewords: IntArray,
        size: Int,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        var bitIndex = 0
        val totalBits = codewords.size * 8
        var right = size - 1
        var upward = true
        while (right >= 1) {
            if (right == 6) right = 5 // Skip vertical timing column.
            for (step in 0 until size) {
                val y = if (upward) size - 1 - step else step
                for (dx in 0..1) {
                    val x = right - dx
                    val idx = y * size + x
                    if (!isFunction[idx]) {
                        val dark = if (bitIndex < totalBits) {
                            ((codewords[bitIndex ushr 3] ushr (7 - (bitIndex and 7))) and 1) != 0
                        } else {
                            false // Remainder bits (0 or 7 depending on version) are 0.
                        }
                        modules[idx] = dark
                        bitIndex++
                    }
                }
            }
            upward = !upward
            right -= 2
        }
        check(bitIndex >= totalBits) { "QR codeword placement incomplete ($bitIndex / $totalBits)" }
    }

    private fun applyMask(mask: Int, size: Int, modules: BooleanArray, isFunction: BooleanArray) {
        for (y in 0 until size) {
            for (x in 0 until size) {
                val idx = y * size + x
                if (isFunction[idx]) continue
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (y / 2 + x / 3) % 2 == 0
                    5 -> (x * y) % 2 + (x * y) % 3 == 0
                    6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                    7 -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
                    else -> false
                }
                if (invert) modules[idx] = !modules[idx]
            }
        }
    }

    private fun penaltyScore(size: Int, modules: BooleanArray): Int {
        var score = 0
        // N1: runs of >= 5 same-color modules in rows and columns.
        for (y in 0 until size) {
            var runColor = modules[y * size]
            var runLen = 1
            for (x in 1 until size) {
                val c = modules[y * size + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }
        for (x in 0 until size) {
            var runColor = modules[x]
            var runLen = 1
            for (y in 1 until size) {
                val c = modules[y * size + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }
        // N2: 2x2 solid blocks.
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = modules[y * size + x]
                if (c == modules[y * size + x + 1] &&
                    c == modules[(y + 1) * size + x] &&
                    c == modules[(y + 1) * size + x + 1]
                ) {
                    score += 3
                }
            }
        }
        // N3: finder-like 1:1:3:1:1 patterns preceded or followed by 4 light modules.
        fun hasWhite4(rowOrCol: Boolean, fixed: Int, start: Int): Boolean {
            if (start < 0 || start + 4 > size) return true
            for (k in start until start + 4) {
                val dark = if (rowOrCol) modules[fixed * size + k] else modules[k * size + fixed]
                if (dark) return false
            }
            return true
        }
        for (fixed in 0 until size) {
            for (rowOrCol in listOf(true, false)) {
                for (i in 0..size - 7) {
                    fun m(offset: Int): Boolean =
                        if (rowOrCol) modules[fixed * size + i + offset] else modules[(i + offset) * size + fixed]
                    if (m(0) && !m(1) && m(2) && m(3) && m(4) && !m(5) && m(6)) {
                        if (hasWhite4(rowOrCol, fixed, i - 4)) score += 40
                        if (hasWhite4(rowOrCol, fixed, i + 7)) score += 40
                    }
                }
            }
        }
        // N4: dark/light balance away from 50%.
        val darkCount = modules.count { it }
        val total = size * size
        val k = (kotlin.math.abs(darkCount * 20 - total * 10) + total - 1) / total - 1
        if (k > 0) score += k * 10
        return score
    }

    private fun reedSolomonGenerator(degree: Int): IntArray {
        val result = IntArray(degree)
        result[degree - 1] = 1
        var root = 1
        repeat(degree) {
            for (j in 0 until degree) {
                result[j] = gfMultiply(result[j], root)
                if (j + 1 < degree) result[j] = result[j] xor result[j + 1]
            }
            root = gfMultiply(root, 0x02)
        }
        return result
    }

    private fun reedSolomonRemainder(data: IntArray, divisor: IntArray): IntArray {
        val result = IntArray(divisor.size)
        for (b in data) {
            val factor = b xor result[0]
            for (i in 0 until result.size - 1) result[i] = result[i + 1]
            result[result.size - 1] = 0
            for (i in divisor.indices) {
                result[i] = result[i] xor gfMultiply(divisor[i], factor)
            }
        }
        return result
    }

    private fun gfMultiply(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }
}

/**
 * Renders a wireless-debugging QR code with the mandatory 4-module light quiet zone on a high-
 * contrast surface so phone cameras decode reliably in both light and dark app themes.
 */
@Composable
internal fun QrCodeCard(
    payload: String,
    description: String,
    modifier: Modifier = Modifier,
    boxSize: Dp = 196.dp,
) {
    val matrix = remember(payload) { QrCode.encode(payload) }
    Box(
        modifier = modifier
            .size(boxSize)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFFFFFFF))
            .padding(12.dp)
            .testTag("pair_qr_code")
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(boxSize - 24.dp)) {
            val quietZone = 4
            val totalModules = matrix.size + quietZone * 2
            val cellPx = floor(minOf(size.width, size.height) / totalModules).coerceAtLeast(1f)
            val drawnPx = cellPx * totalModules
            val originX = floor((size.width - drawnPx) / 2f)
            val originY = floor((size.height - drawnPx) / 2f)
            drawRect(
                color = Color(0xFFFFFFFF),
                topLeft = Offset(originX, originY),
                size = Size(drawnPx, drawnPx),
            )
            val ink = Color(0xFF000000)
            for (my in 0 until matrix.size) {
                for (mx in 0 until matrix.size) {
                    if (matrix[mx, my]) {
                        drawRect(
                            color = ink,
                            topLeft = Offset(
                                originX + (mx + quietZone) * cellPx,
                                originY + (my + quietZone) * cellPx,
                            ),
                            size = Size(cellPx, cellPx),
                        )
                    }
                }
            }
        }
    }
}
