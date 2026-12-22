package com.shiftpulse.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.roundToInt

private data class OcrToken(
    val text: String,
    val rect: Rect
) {
    val centerX: Float get() = rect.exactCenterX()
    val centerY: Float get() = rect.exactCenterY()
    val height: Float get() = rect.height().toFloat().coerceAtLeast(1f)
    val width: Float get() = rect.width().toFloat().coerceAtLeast(1f)
}

object RosterImageParser {

    private val ocrShiftMap = mapOf(
        "A" to "A",
        "B" to "B",
        "C" to "C",
        "D" to "D",
        "N" to "N",
        "G" to "G",
        "L" to "L",
        "T" to "T",
        "WO" to "WO",
        "W0" to "WO",
        "WC" to "WO",
        "WD" to "WO",
        "VO" to "WO",
        "WQ" to "WO",
        "W" to "WO",
        "OFF" to "WO",
        "CL" to "L",
        "EL" to "L",
        "SL" to "L",
        "I" to "L",
        "|" to "L",
        "1" to "L",
        "!" to "L",
        "8" to "B",
        "6" to "G",
        "0" to "G"
    )

    suspend fun parseImageUri(
        context: Context,
        uri: Uri,
        fallbackMonth: YearMonth
    ): OcrDraftRoster = withContext(Dispatchers.Default) {
        val fileName = RosterParser.resolveFileName(context, uri)
        val bitmap = decodeAndNormalizeBitmap(context, uri)
            ?: error("Could not decode the selected image.")

        val visionText = try {
            runMlKitOcr(bitmap)
        } finally {
            bitmap.recycle()
        }

        reconstructGrid(fileName, visionText, fallbackMonth)
    }

    private fun decodeAndNormalizeBitmap(context: Context, uri: Uri): Bitmap? {
        val rotationDegrees = context.contentResolver.openInputStream(uri)?.use { stream ->
            runCatching {
                val exif = ExifInterface(stream)
                when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }.getOrDefault(0f)
        } ?: 0f

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > 3600 || bounds.outHeight / sampleSize > 3600) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return null

        val rotated = if (rotationDegrees != 0f) {
            val m = Matrix().apply { postRotate(rotationDegrees) }
            val r = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
            if (r != decoded) decoded.recycle()
            r
        } else decoded

        // Upscale narrow screenshots so single-letter Excel cells have crisp glyph height
        return if (rotated.width < 2200) {
            val scale = (2400f / rotated.width).coerceAtMost(2.2f)
            val newW = (rotated.width * scale).roundToInt()
            val newH = (rotated.height * scale).roundToInt()
            val scaled = Bitmap.createScaledBitmap(rotated, newW, newH, true)
            if (scaled != rotated) rotated.recycle()
            scaled
        } else {
            rotated
        }
    }

    private suspend fun runMlKitOcr(bitmap: Bitmap): Text = suspendCancellableCoroutine { cont ->
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(inputImage)
            .addOnSuccessListener { result ->
                recognizer.close()
                if (cont.isActive) cont.resume(result)
            }
            .addOnFailureListener { err ->
                recognizer.close()
                if (cont.isActive) cont.resumeWithException(err)
            }
    }

    private fun reconstructGrid(
        fileName: String,
        visionText: Text,
        fallbackMonth: YearMonth
    ): OcrDraftRoster {
        val tokens = visionText.textBlocks
            .flatMap { it.lines }
            .flatMap { it.elements }
            .mapNotNull { elem ->
                val box = elem.boundingBox ?: return@mapNotNull null
                val clean = elem.text.trim()
                if (clean.isEmpty()) null else OcrToken(clean, box)
            }

        if (tokens.size < 6) {
            error("Too little text detected in image. Crop closer to the roster table and retry.")
        }

        val heights = tokens.map { it.height }.sorted()
        val medianHeight = heights[heights.size / 2].coerceAtLeast(10f)

        // 1. Cluster tokens into horizontal rows using centerY
        val sortedByY = tokens.sortedBy { it.centerY }
        val rows = mutableListOf<MutableList<OcrToken>>()
        val rowCenters = mutableListOf<Float>()
        val yTolerance = medianHeight * 0.62f

        for (tok in sortedByY) {
            var bestRow = -1
            var bestDiff = Float.MAX_VALUE
            for (i in rowCenters.indices) {
                val diff = abs(tok.centerY - rowCenters[i])
                if (diff <= yTolerance && diff < bestDiff) {
                    bestDiff = diff
                    bestRow = i
                }
            }
            if (bestRow >= 0) {
                rows[bestRow].add(tok)
                rowCenters[bestRow] = rows[bestRow].map { it.centerY }.average().toFloat()
            } else {
                rows.add(mutableListOf(tok))
                rowCenters.add(tok.centerY)
            }
        }
        rows.forEach { it.sortBy { tok -> tok.centerX } }

        // 2. Locate trailing shift runs on each row to identify shift rows and column pitch
        val shiftRuns = mutableListOf<Pair<Int, List<OcrToken>>>()
        rows.forEachIndexed { rowIdx, row ->
            val run = extractTrailingShiftRun(row)
            if (run.size >= 3) {
                shiftRuns.add(rowIdx to run)
            }
        }

        if (shiftRuns.isEmpty()) {
            error("Could not detect shift columns (A, B, C, G, D, N, WO, L, T) in this image.")
        }

        // 3. Estimate single-column pitch (delta X) from adjacent tokens in shift runs
        val allDx = mutableListOf<Float>()
        for ((_, run) in shiftRuns) {
            for (i in 0 until run.lastIndex) {
                val dx = run[i + 1].centerX - run[i].centerX
                if (dx > medianHeight * 0.7f) allDx.add(dx)
            }
        }
        val colPitch = estimatePrimaryPitch(allDx, medianHeight * 2.5f)

        // 4. Find column-0 X anchor (leftmost recurring shift column across rows)
        val firstColCandidates = shiftRuns.map { it.second.first().centerX }.sorted()
        val col0AnchorX = findLeftmostRecurringAnchor(firstColCandidates, colPitch * 0.42f)
        val shiftZoneBoundaryX = col0AnchorX - colPitch * 0.52f

        // 5. Inspect rows above first shift row for explicit day numbers (1..31)
        val firstShiftRowIdx = shiftRuns.first().first
        var detectedStartDate = fallbackMonth.atDay(1)
        var hasExplicitDateHeader = false

        for (headerIdx in 0 until firstShiftRowIdx) {
            val headerRow = rows[headerIdx]
            val dayPairs = headerRow
                .filter { it.centerX >= shiftZoneBoundaryX }
                .mapNotNull { tok ->
                    val day = tok.text.filter { it.isDigit() }.toIntOrNull()
                    if (day != null && day in 1..31) {
                        val col = ((tok.centerX - col0AnchorX) / colPitch).roundToInt().coerceAtLeast(0)
                        col to day
                    } else null
                }
            if (dayPairs.size >= 3) {
                val baseDay = dayPairs.minByOrNull { it.first }
                if (baseDay != null) {
                    val dayAtCol0 = (baseDay.second - baseDay.first).coerceIn(1, fallbackMonth.lengthOfMonth())
                    detectedStartDate = fallbackMonth.atDay(dayAtCol0)
                    hasExplicitDateHeader = true
                    break
                }
            }
        }

        // 6. Build employee rows mapped onto the regular column lattice
        var maxColIndex = 0
        val draftEmployees = mutableListOf<OcrDraftEmployee>()

        for ((rowIdx, _) in shiftRuns) {
            val row = rows[rowIdx]
            val leftTokens = row.filter { it.centerX < shiftZoneBoundaryX }
            val rightTokens = row.filter { it.centerX >= shiftZoneBoundaryX }

            val (role, name) = parseRoleAndName(leftTokens, medianHeight)
            if (name.isBlank()) continue

            // Group tokens falling in the same lattice column (handles split "W" + "O")
            val byCol = linkedMapOf<Int, MutableList<OcrToken>>()
            for (tok in rightTokens) {
                val col = ((tok.centerX - col0AnchorX) / colPitch).roundToInt().coerceAtLeast(0)
                byCol.getOrPut(col) { mutableListOf() }.add(tok)
                if (col > maxColIndex) maxColIndex = col
            }

            val colShifts = linkedMapOf<Int, String>()
            for ((col, cellTokens) in byCol) {
                val joined = cellTokens.sortedBy { it.centerX }.joinToString("") { it.text }
                val normalized = normalizeShiftCode(joined)
                if (normalized != null) {
                    colShifts[col] = normalized
                }
            }

            if (colShifts.isNotEmpty()) {
                draftEmployees.add(OcrDraftEmployee(name = name, role = role, columnShifts = colShifts))
            }
        }

        if (draftEmployees.isEmpty()) {
            error("Detected shift grid, but could not match employee names on the left side.")
        }

        val colCount = (maxColIndex + 1).coerceIn(1, 31)
        return OcrDraftRoster(
            fileName = fileName,
            detectedStartDate = detectedStartDate,
            columnCount = colCount,
            hasExplicitDateHeader = hasExplicitDateHeader,
            employees = draftEmployees
        )
    }

    private fun extractTrailingShiftRun(row: List<OcrToken>): List<OcrToken> {
        val collected = mutableListOf<OcrToken>()
        for (i in row.lastIndex downTo 0) {
            val tok = row[i]
            val clean = tok.text.uppercase(Locale.ROOT).filter { it.isLetterOrDigit() || it == '|' }
            if (clean.length <= 3 && ocrShiftMap.containsKey(clean)) {
                collected.add(tok)
            } else if (collected.size >= 3) {
                break
            } else {
                // Allow skipping 1 stray punctuation artifact at far right edge
                if (clean.isNotEmpty()) collected.clear()
            }
        }
        return collected.reversed()
    }

    private fun estimatePrimaryPitch(values: List<Float>, fallback: Float): Float {
        if (values.isEmpty()) return fallback
        val sorted = values.sorted()
        var bestCenter = sorted[sorted.size / 3]
        var bestCount = -1
        for (candidate in sorted) {
            val tol = candidate * 0.22f
            val count = sorted.count { abs(it - candidate) <= tol }
            if (count > bestCount || (count == bestCount && candidate < bestCenter)) {
                bestCount = count
                bestCenter = candidate
            }
        }
        val cluster = sorted.filter { abs(it - bestCenter) <= bestCenter * 0.22f }
        return if (cluster.isNotEmpty()) cluster.average().toFloat() else fallback
    }

    private fun findLeftmostRecurringAnchor(sortedX: List<Float>, tolerance: Float): Float {
        if (sortedX.isEmpty()) return 0f
        val clusters = mutableListOf<MutableList<Float>>()
        for (x in sortedX) {
            val last = clusters.lastOrNull()
            if (last != null && abs(x - last.average().toFloat()) <= tolerance) {
                last.add(x)
            } else {
                clusters.add(mutableListOf(x))
            }
        }
        val minSupport = (sortedX.size / 5).coerceAtLeast(2).coerceAtMost(sortedX.size)
        val firstSupported = clusters.firstOrNull { it.size >= minSupport } ?: clusters.maxBy { it.size }
        return firstSupported.average().toFloat()
    }

    private fun parseRoleAndName(leftTokens: List<OcrToken>, medianHeight: Float): Pair<String, String> {
        if (leftTokens.isEmpty()) return "" to ""

        // Strip leading serial number column (e.g., "1".."99")
        val withoutSerial = if (
            leftTokens.size >= 2 &&
            leftTokens.first().text.all { it.isDigit() } &&
            leftTokens.first().text.length <= 3
        ) {
            leftTokens.drop(1)
        } else {
            leftTokens
        }

        if (withoutSerial.isEmpty()) return "" to ""

        // Group adjacent words into column clusters separated by large horizontal gaps
        val clusters = mutableListOf<MutableList<OcrToken>>()
        val gapThreshold = medianHeight * 1.15f
        for (tok in withoutSerial) {
            val prevCluster = clusters.lastOrNull()
            if (prevCluster == null) {
                clusters.add(mutableListOf(tok))
            } else {
                val gap = tok.rect.left - prevCluster.last().rect.right
                if (gap > gapThreshold) {
                    clusters.add(mutableListOf(tok))
                } else {
                    prevCluster.add(tok)
                }
            }
        }

        return if (clusters.size >= 2) {
            val name = clusters.last().joinToString(" ") { it.text }.trim()
            val role = clusters.dropLast(1).flatten().joinToString(" ") { it.text }.trim()
            role to name
        } else {
            val text = clusters.first().joinToString(" ") { it.text }.trim()
            "" to text
        }
    }

    private fun normalizeShiftCode(raw: String): String? {
        val cleaned = raw.uppercase(Locale.ROOT).filter { it.isLetterOrDigit() || it == '|' }
        if (cleaned.isEmpty()) return null
        ocrShiftMap[cleaned]?.let { return it }
        if (cleaned.startsWith("W") && cleaned.length == 2) return "WO"
        if (cleaned in ShiftCatalog.knownCodes) return cleaned
        return null
    }
}
