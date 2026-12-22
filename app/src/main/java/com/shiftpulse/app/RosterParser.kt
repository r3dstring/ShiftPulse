package com.shiftpulse.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipInputStream

object RosterParser {

    fun isImageUri(context: Context, uri: Uri): Boolean {
        val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.ROOT)
        if (mime.startsWith("image/")) return true
        val name = resolveFileName(context, uri).lowercase(Locale.ROOT)
        return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".webp")
    }

    fun parseUri(context: Context, uri: Uri, fallbackMonth: YearMonth): ParsedSchedule {
        val fileName = resolveFileName(context, uri)
        val rawGrid: List<Map<Int, String>> = context.contentResolver.openInputStream(uri)?.use { stream ->
            if (fileName.endsWith(".csv", ignoreCase = true) ||
                fileName.endsWith(".txt", ignoreCase = true)
            ) {
                parseCsv(stream)
            } else {
                parseXlsx(stream)
            }
        } ?: error("Unable to open selected file.")

        return buildSchedule(fileName, rawGrid, fallbackMonth)
    }

    fun resolveFileName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) return cursor.getString(idx)
        }
        return uri.lastPathSegment ?: "schedule.xlsx"
    }

    private fun parseCsv(input: InputStream): List<Map<Int, String>> {
        val rows = mutableListOf<Map<Int, String>>()
        BufferedReader(InputStreamReader(input)).use { reader ->
            reader.forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val cells = splitCsvLine(line)
                val map = linkedMapOf<Int, String>()
                cells.forEachIndexed { idx, value ->
                    val cleaned = value.trim()
                    if (cleaned.isNotEmpty()) map[idx] = cleaned
                }
                if (map.isNotEmpty()) rows.add(map)
            }
        }
        return rows
    }

    private fun splitCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' && inQuotes && i + 1 < line.length && line[i + 1] == '"' -> {
                    current.append('"')
                    i++
                }
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> {
                    result.add(current.toString())
                    current.clear()
                }
                else -> current.append(ch)
            }
            i++
        }
        result.add(current.toString())
        return result
    }

    private fun parseXlsx(input: InputStream): List<Map<Int, String>> {
        var sharedStringsBytes: ByteArray? = null
        var sheetBytes: ByteArray? = null

        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name.lowercase(Locale.ROOT)
                when {
                    name == "xl/sharedstrings.xml" -> sharedStringsBytes = zis.readBytes()
                    name == "xl/worksheets/sheet1.xml" -> sheetBytes = zis.readBytes()
                    sheetBytes == null && name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml") -> {
                        sheetBytes = zis.readBytes()
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val targetSheet = sheetBytes ?: error("No worksheet found inside .xlsx archive.")
        val sharedStrings = sharedStringsBytes?.let { parseSharedStrings(it) } ?: emptyList()
        return parseWorksheetXml(targetSheet, sharedStrings)
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val strings = mutableListOf<String>()
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")

        var inSi = false
        val buffer = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    if (parser.name == "si") {
                        inSi = true
                        buffer.clear()
                    } else if (inSi && parser.name == "t") {
                        buffer.append(parser.nextText())
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "si") {
                        strings.add(buffer.toString())
                        inSi = false
                    }
                }
            }
            event = parser.next()
        }
        return strings
    }

    private fun parseWorksheetXml(bytes: ByteArray, sharedStrings: List<String>): List<Map<Int, String>> {
        val rows = mutableListOf<Map<Int, String>>()
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")

        var currentRow: MutableMap<Int, String>? = null
        var currentCol = -1
        var currentType: String? = null
        var fallbackColCounter = 0

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> {
                        currentRow = linkedMapOf()
                        fallbackColCounter = 0
                    }
                    "c" -> {
                        val ref = parser.getAttributeValue(null, "r")
                        currentCol = if (ref != null) columnIndexFromRef(ref) else fallbackColCounter
                        fallbackColCounter = currentCol + 1
                        currentType = parser.getAttributeValue(null, "t")
                    }
                    "v" -> {
                        val raw = parser.nextText().trim()
                        val resolved = if (currentType == "s") {
                            raw.toIntOrNull()?.let { sharedStrings.getOrNull(it) }.orEmpty()
                        } else {
                            raw
                        }
                        if (resolved.isNotEmpty() && currentCol >= 0) {
                            currentRow?.set(currentCol, resolved.trim())
                        }
                    }
                    "t" -> {
                        if (currentType == "inlineStr" && currentCol >= 0) {
                            val text = parser.nextText().trim()
                            if (text.isNotEmpty()) currentRow?.set(currentCol, text)
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "row") {
                        currentRow?.let { if (it.isNotEmpty()) rows.add(it) }
                        currentRow = null
                    }
                }
            }
            event = parser.next()
        }
        return rows
    }

    private fun columnIndexFromRef(ref: String): Int {
        var col = 0
        for (ch in ref) {
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
            } else {
                break
            }
        }
        return (col - 1).coerceAtLeast(0)
    }

    private fun buildSchedule(
        fileName: String,
        rows: List<Map<Int, String>>,
        fallbackMonth: YearMonth
    ): ParsedSchedule {
        if (rows.isEmpty()) error("The uploaded file contains no readable rows.")

        val shiftColVotes = mutableMapOf<Int, Int>()
        val employeeRowIndices = mutableListOf<Int>()

        rows.forEachIndexed { rowIdx, row ->
            val shiftCols = row.entries
                .filter { (_, v) -> v.uppercase(Locale.ROOT) in ShiftCatalog.knownCodes }
                .map { it.key }
                .sorted()

            if (shiftCols.size >= 3) {
                employeeRowIndices.add(rowIdx)
                val firstShiftCol = shiftCols.first()
                shiftColVotes[firstShiftCol] = (shiftColVotes[firstShiftCol] ?: 0) + 1
            }
        }

        val shiftStartCol = shiftColVotes.maxByOrNull { it.value }?.key ?: 3
        val firstEmployeeRow = employeeRowIndices.firstOrNull()
            ?: error("Could not detect shift rows (expected codes like A, B, C, G, D, N, WO, L, T).")

        val nameCol = (shiftStartCol - 1).coerceAtLeast(0)
        val roleCol = (shiftStartCol - 2).takeIf { it >= 0 }

        val colToDate = detectColumnDates(rows.take(firstEmployeeRow), shiftStartCol, fallbackMonth)
        val resolvedMonth = colToDate.values.firstOrNull()?.let { YearMonth.from(it) } ?: fallbackMonth

        val employees = mutableListOf<EmployeeRoster>()
        for (rowIdx in employeeRowIndices) {
            val row = rows[rowIdx]
            val name = row[nameCol]?.trim().orEmpty()
            if (name.isEmpty() || name.equals("name", ignoreCase = true)) continue
            val role = roleCol?.let { row[it]?.trim() }.orEmpty()

            val shifts = linkedMapOf<LocalDate, String>()
            val maxCol = row.keys.maxOrNull() ?: shiftStartCol
            for (col in shiftStartCol..maxCol) {
                val rawShift = row[col]?.trim()?.uppercase(Locale.ROOT).orEmpty()
                if (rawShift.isEmpty()) continue

                val date = colToDate[col] ?: run {
                    val dayOffset = col - shiftStartCol
                    val dayOfMonth = 1 + dayOffset
                    if (dayOfMonth in 1..resolvedMonth.lengthOfMonth()) {
                        resolvedMonth.atDay(dayOfMonth)
                    } else null
                }
                if (date != null) shifts[date] = rawShift
            }

            if (shifts.isNotEmpty()) {
                employees.add(EmployeeRoster(name = name, role = role, shifts = shifts))
            }
        }

        if (employees.isEmpty()) error("No employee rows found before shift columns.")
        return ParsedSchedule(fileName, resolvedMonth, employees)
    }

    private fun detectColumnDates(
        headerRows: List<Map<Int, String>>,
        shiftStartCol: Int,
        fallbackMonth: YearMonth
    ): Map<Int, LocalDate> {
        val result = linkedMapOf<Int, LocalDate>()
        val excelEpoch = LocalDate.of(1899, 12, 30)
        val patterns = listOf(
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("d-MMM-yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d/M/yyyy", Locale.ENGLISH)
        )

        for (row in headerRows) {
            val candidate = linkedMapOf<Int, LocalDate>()
            for ((col, raw) in row) {
                if (col < shiftStartCol) continue
                val parsed = parseHeaderCellDate(raw, fallbackMonth, excelEpoch, patterns)
                if (parsed != null) candidate[col] = parsed
            }
            if (candidate.size >= 3) {
                result.putAll(candidate)
                break
            }
        }
        return result
    }

    private fun parseHeaderCellDate(
        raw: String,
        fallbackMonth: YearMonth,
        excelEpoch: LocalDate,
        patterns: List<DateTimeFormatter>
    ): LocalDate? {
        val clean = raw.trim()
        val numeric = clean.toDoubleOrNull()
        if (numeric != null) {
            val intVal = numeric.toInt()
            if (intVal in 1..fallbackMonth.lengthOfMonth()) {
                return fallbackMonth.atDay(intVal)
            }
            if (intVal in 40000..60000) {
                return excelEpoch.plusDays(intVal.toLong())
            }
        }
        for (fmt in patterns) {
            val parsed = runCatching { LocalDate.parse(clean, fmt) }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }
}
