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
import java.time.Month
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipInputStream

private data class SheetCell(
    val value: String,
    val fillRgb: Int? = null
)

object RosterParser {

    fun isImageUri(context: Context, uri: Uri): Boolean {
        val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.ROOT)
        if (mime.startsWith("image/")) return true
        val name = resolveFileName(context, uri).lowercase(Locale.ROOT)
        return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".webp")
    }

    fun parseUri(context: Context, uri: Uri, fallbackMonth: YearMonth): ParsedSchedule {
        val fileName = resolveFileName(context, uri)
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            if (fileName.endsWith(".csv", ignoreCase = true) ||
                fileName.endsWith(".txt", ignoreCase = true)
            ) {
                val rows = parseCsv(stream)
                buildSchedule(fileName, rows, fallbackMonth)
            } else {
                parseXlsxWorkbook(fileName, stream, fallbackMonth)
            }
        } ?: error("Unable to open selected file.")
    }

    fun resolveFileName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) return cursor.getString(idx)
        }
        return uri.lastPathSegment ?: "schedule.xlsx"
    }

    private fun parseCsv(input: InputStream): List<Map<Int, SheetCell>> {
        val rows = mutableListOf<Map<Int, SheetCell>>()
        BufferedReader(InputStreamReader(input)).use { reader ->
            reader.forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val cells = splitCsvLine(line)
                val map = linkedMapOf<Int, SheetCell>()
                cells.forEachIndexed { idx, value ->
                    val cleaned = value.trim()
                    if (cleaned.isNotEmpty()) map[idx] = SheetCell(cleaned, null)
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

    private fun parseXlsxWorkbook(
        fileName: String,
        input: InputStream,
        fallbackMonth: YearMonth
    ): ParsedSchedule {
        var sharedStringsBytes: ByteArray? = null
        var stylesBytes: ByteArray? = null
        var themeBytes: ByteArray? = null
        val sheetFiles = linkedMapOf<String, ByteArray>()

        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name.lowercase(Locale.ROOT)
                when {
                    name == "xl/sharedstrings.xml" -> sharedStringsBytes = zis.readBytes()
                    name == "xl/styles.xml" -> stylesBytes = zis.readBytes()
                    name == "xl/theme/theme1.xml" -> themeBytes = zis.readBytes()
                    name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml") -> {
                        sheetFiles[name] = zis.readBytes()
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        if (sheetFiles.isEmpty()) error("No worksheet found inside .xlsx archive.")

        val sharedStrings = sharedStringsBytes?.let { parseSharedStrings(it) } ?: emptyList()
        val themeColors = themeBytes?.let { parseThemeColors(it) } ?: defaultOfficeThemeColors()
        val styleIndexToFillRgb = stylesBytes?.let { parseStyleFillColors(it, themeColors) } ?: emptyMap()

        // Evaluate all sheets and select the one containing the most valid employee shift rows
        var bestSchedule: ParsedSchedule? = null
        var lastError: Throwable? = null

        val sortedSheets = sheetFiles.entries.sortedBy { it.key }
        for ((_, bytes) in sortedSheets) {
            val grid = parseWorksheetXml(bytes, sharedStrings, styleIndexToFillRgb)
            val attempt = runCatching { buildSchedule(fileName, grid, fallbackMonth) }
            attempt.onSuccess { candidate ->
                if (bestSchedule == null || candidate.employees.size > bestSchedule!!.employees.size) {
                    bestSchedule = candidate
                }
            }.onFailure { err ->
                lastError = err
            }
        }

        return bestSchedule ?: throw (lastError ?: IllegalStateException("No valid shift roster found in workbook."))
    }

    /**
     * Parses OOXML theme colors in the standard 12-slot order used by Excel:
     * 0=lt1, 1=dk1, 2=lt2, 3=dk2, 4=accent1..9=accent6, 10=hlink, 11=folHlink.
     */
    private fun parseThemeColors(bytes: ByteArray): List<Int> {
        val tagToRgb = mutableMapOf<String, Int>()
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")

        var inClrScheme = false
        var currentSlot: String? = null
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val localName = parser.name.substringAfter(':')
                    when {
                        localName == "clrScheme" -> inClrScheme = true
                        inClrScheme && localName in setOf(
                            "lt1", "dk1", "lt2", "dk2",
                            "accent1", "accent2", "accent3", "accent4", "accent5", "accent6",
                            "hlink", "folHlink"
                        ) -> currentSlot = localName
                        inClrScheme && currentSlot != null && localName == "srgbClr" -> {
                            parser.getAttributeValue(null, "val")?.let { hex ->
                                hex.toIntOrNull(16)?.let { tagToRgb[currentSlot!!] = it }
                            }
                        }
                        inClrScheme && currentSlot != null && localName == "sysClr" -> {
                            parser.getAttributeValue(null, "lastClr")?.let { hex ->
                                hex.toIntOrNull(16)?.let { tagToRgb[currentSlot!!] = it }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val localName = parser.name.substringAfter(':')
                    if (localName == "clrScheme") inClrScheme = false
                    if (localName == currentSlot) currentSlot = null
                }
            }
            event = parser.next()
        }

        val defaults = defaultOfficeThemeColors()
        val orderedKeys = listOf(
            "lt1", "dk1", "lt2", "dk2",
            "accent1", "accent2", "accent3", "accent4", "accent5", "accent6",
            "hlink", "folHlink"
        )
        return orderedKeys.mapIndexed { idx, key -> tagToRgb[key] ?: defaults[idx] }
    }

    private fun defaultOfficeThemeColors(): List<Int> = listOf(
        0xFFFFFF, 0x000000, 0xE7E6E6, 0x44546A,
        0x4472C4, 0xED7D31, 0xA5A5A5, 0xFFC000,
        0x5B9BD5, 0x70AD47, 0x0563C1, 0x954F72
    )

    /**
     * Parses xl/styles.xml to build a direct map: cell style index (`s`) -> resolved RGB fill color (0xRRGGBB).
     */
    private fun parseStyleFillColors(bytes: ByteArray, themeColors: List<Int>): Map<Int, Int> {
        val customIndexed = mutableListOf<Int>()
        val fillRgbList = mutableListOf<Int?>()
        val xfFillIds = mutableListOf<Int>()

        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")

        var inIndexedColors = false
        var inFills = false
        var inFill = false
        var inCellXfs = false
        var currentPatternType: String? = null
        var currentFillRgb: Int? = null

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.substringAfter(':')
                    when (name) {
                        "indexedColors" -> inIndexedColors = true
                        "rgbColor" -> if (inIndexedColors) {
                            parseHexRgb(parser.getAttributeValue(null, "rgb"))?.let { customIndexed.add(it) }
                        }
                        "fills" -> inFills = true
                        "fill" -> if (inFills) {
                            inFill = true
                            currentPatternType = null
                            currentFillRgb = null
                        }
                        "patternFill" -> if (inFill) {
                            currentPatternType = parser.getAttributeValue(null, "patternType")
                        }
                        "fgColor" -> if (inFill && currentPatternType != null &&
                            !currentPatternType.equals("none", ignoreCase = true)
                        ) {
                            currentFillRgb = resolveColorTag(parser, themeColors, customIndexed)
                        }
                        "cellXfs" -> inCellXfs = true
                        "xf" -> if (inCellXfs) {
                            val fillId = parser.getAttributeValue(null, "fillId")?.toIntOrNull() ?: 0
                            xfFillIds.add(fillId)
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val name = parser.name.substringAfter(':')
                    when (name) {
                        "indexedColors" -> inIndexedColors = false
                        "fills" -> inFills = false
                        "fill" -> if (inFill) {
                            fillRgbList.add(currentFillRgb)
                            inFill = false
                        }
                        "cellXfs" -> inCellXfs = false
                    }
                }
            }
            event = parser.next()
        }

        val result = mutableMapOf<Int, Int>()
        xfFillIds.forEachIndexed { styleIdx, fillId ->
            val rgb = fillRgbList.getOrNull(fillId)
            if (rgb != null) result[styleIdx] = rgb
        }
        return result
    }

    private fun resolveColorTag(
        parser: XmlPullParser,
        themeColors: List<Int>,
        customIndexed: List<Int>
    ): Int? {
        val rgbAttr = parser.getAttributeValue(null, "rgb")
        val themeAttr = parser.getAttributeValue(null, "theme")?.toIntOrNull()
        val indexedAttr = parser.getAttributeValue(null, "indexed")?.toIntOrNull()
        val tintAttr = parser.getAttributeValue(null, "tint")?.toDoubleOrNull() ?: 0.0

        val baseRgb = when {
            rgbAttr != null -> parseHexRgb(rgbAttr)
            themeAttr != null -> themeColors.getOrNull(themeAttr)
            indexedAttr != null -> {
                if (indexedAttr >= 64) null
                else customIndexed.getOrNull(indexedAttr)
                    ?: AreaColorClassifier.standardIndexedPalette.getOrNull(indexedAttr)
            }
            else -> null
        } ?: return null

        return if (tintAttr != 0.0) AreaColorClassifier.applyTint(baseRgb, tintAttr) else baseRgb
    }

    private fun parseHexRgb(raw: String?): Int? {
        val clean = raw?.trim()?.removePrefix("#") ?: return null
        return when (clean.length) {
            8 -> {
                val alpha = clean.substring(0, 2).toIntOrNull(16) ?: 255
                if (alpha == 0) null else clean.substring(2).toIntOrNull(16)
            }
            6 -> clean.toIntOrNull(16)
            else -> null
        }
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
                    val name = parser.name.substringAfter(':')
                    if (name == "si") {
                        inSi = true
                        buffer.clear()
                    } else if (inSi && name == "t") {
                        buffer.append(parser.nextText())
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.substringAfter(':') == "si") {
                        strings.add(buffer.toString())
                        inSi = false
                    }
                }
            }
            event = parser.next()
        }
        return strings
    }

    private fun parseWorksheetXml(
        bytes: ByteArray,
        sharedStrings: List<String>,
        styleIndexToFillRgb: Map<Int, Int>
    ): List<Map<Int, SheetCell>> {
        val rows = mutableListOf<Map<Int, SheetCell>>()
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")

        var currentRow: MutableMap<Int, SheetCell>? = null
        var currentCol = -1
        var currentType: String? = null
        var currentFillRgb: Int? = null
        var fallbackColCounter = 0

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name.substringAfter(':')) {
                    "row" -> {
                        currentRow = linkedMapOf()
                        fallbackColCounter = 0
                    }
                    "c" -> {
                        val ref = parser.getAttributeValue(null, "r")
                        currentCol = if (ref != null) columnIndexFromRef(ref) else fallbackColCounter
                        fallbackColCounter = currentCol + 1
                        currentType = parser.getAttributeValue(null, "t")
                        val styleIdx = parser.getAttributeValue(null, "s")?.toIntOrNull()
                        currentFillRgb = styleIdx?.let { styleIndexToFillRgb[it] }
                    }
                    "v" -> {
                        val raw = parser.nextText().trim()
                        val resolved = if (currentType == "s") {
                            raw.toIntOrNull()?.let { sharedStrings.getOrNull(it) }.orEmpty()
                        } else {
                            raw
                        }
                        val cleaned = resolved.replace(Regex("\\s+"), " ").trim()
                        if (cleaned.isNotEmpty() && currentCol >= 0) {
                            currentRow?.set(currentCol, SheetCell(cleaned, currentFillRgb))
                        }
                    }
                    "t" -> {
                        if (currentType == "inlineStr" && currentCol >= 0) {
                            val text = parser.nextText().replace(Regex("\\s+"), " ").trim()
                            if (text.isNotEmpty()) {
                                currentRow?.set(currentCol, SheetCell(text, currentFillRgb))
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.substringAfter(':') == "row") {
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
        rows: List<Map<Int, SheetCell>>,
        fallbackMonth: YearMonth
    ): ParsedSchedule {
        if (rows.isEmpty()) error("The uploaded file contains no readable rows.")

        val shiftColVotes = mutableMapOf<Int, Int>()
        val employeeRowIndices = mutableListOf<Int>()

        rows.forEachIndexed { rowIdx, row ->
            val shiftCols = row.entries
                .filter { (_, cell) -> cell.value.uppercase(Locale.ROOT) in ShiftCatalog.knownCodes }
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

        val headerRows = rows.take(firstEmployeeRow)
        val titleMonth = detectMonthFromBanner(headerRows, fallbackMonth)
        val colToDate = detectColumnDates(headerRows, shiftStartCol, titleMonth)
        val resolvedMonth = colToDate.values.firstOrNull()?.let { YearMonth.from(it) } ?: titleMonth

        val employees = mutableListOf<EmployeeRoster>()
        for (rowIdx in employeeRowIndices) {
            val row = rows[rowIdx]
            val name = row[nameCol]?.value?.trim().orEmpty()
            if (name.isEmpty() || name.equals("name", ignoreCase = true)) continue
            val role = roleCol?.let { row[it]?.value?.trim() }.orEmpty()

            val shifts = linkedMapOf<LocalDate, ShiftEntry>()
            val maxCol = row.keys.maxOrNull() ?: shiftStartCol
            for (col in shiftStartCol..maxCol) {
                val cell = row[col] ?: continue
                val rawShift = cell.value.trim().uppercase(Locale.ROOT)
                if (rawShift.isEmpty()) continue

                val date = colToDate[col] ?: run {
                    val dayOffset = col - shiftStartCol
                    val dayOfMonth = 1 + dayOffset
                    if (dayOfMonth in 1..resolvedMonth.lengthOfMonth()) {
                        resolvedMonth.atDay(dayOfMonth)
                    } else null
                }
                if (date != null) {
                    val area = AreaColorClassifier.classifyWorkingArea(cell.fillRgb, rawShift)
                    shifts[date] = ShiftEntry(rawShift, area).normalized()
                }
            }

            if (shifts.isNotEmpty()) {
                employees.add(EmployeeRoster(name = name, role = role, shifts = shifts))
            }
        }

        if (employees.isEmpty()) error("No employee rows found before shift columns.")
        return ParsedSchedule(fileName, resolvedMonth, employees)
    }

    private fun detectMonthFromBanner(
        headerRows: List<Map<Int, SheetCell>>,
        fallbackMonth: YearMonth
    ): YearMonth {
        val monthTokens = mapOf(
            "JANUARY" to Month.JANUARY, "JAN" to Month.JANUARY,
            "FEBRUARY" to Month.FEBRUARY, "FEB" to Month.FEBRUARY,
            "MARCH" to Month.MARCH, "MAR" to Month.MARCH,
            "APRIL" to Month.APRIL, "APR" to Month.APRIL,
            "MAY" to Month.MAY,
            "JUNE" to Month.JUNE, "JUN" to Month.JUNE,
            "JULY" to Month.JULY, "JUL" to Month.JULY,
            "AUGUST" to Month.AUGUST, "AUG" to Month.AUGUST,
            "SEPTEMBER" to Month.SEPTEMBER, "SEP" to Month.SEPTEMBER, "SEPT" to Month.SEPTEMBER,
            "OCTOBER" to Month.OCTOBER, "OCT" to Month.OCTOBER,
            "NOVEMBER" to Month.NOVEMBER, "NOV" to Month.NOVEMBER,
            "DECEMBER" to Month.DECEMBER, "DEC" to Month.DECEMBER
        )

        val yearRegex = Regex("\\b(20\\d{2})\\b")
        for (row in headerRows) {
            val joined = row.values.joinToString(" ") { it.value }.uppercase(Locale.ENGLISH)
            val words = joined.split(Regex("[^A-Z0-9]+")).filter { it.isNotEmpty() }
            val matchedMonth = words.firstNotNullOfOrNull { monthTokens[it] }
            if (matchedMonth != null) {
                val matchedYear = yearRegex.find(joined)?.groupValues?.get(1)?.toIntOrNull()
                    ?: fallbackMonth.year
                return YearMonth.of(matchedYear, matchedMonth)
            }
        }
        return fallbackMonth
    }

    private fun detectColumnDates(
        headerRows: List<Map<Int, SheetCell>>,
        shiftStartCol: Int,
        fallbackMonth: YearMonth
    ): Map<Int, LocalDate> {
        val result = linkedMapOf<Int, LocalDate>()
        val excelEpoch = LocalDate.of(1899, 12, 30)
        val patterns = listOf(
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("d-MMM-yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d/M/yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d.M.yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d-MMM-yy", Locale.ENGLISH)
        )

        for (row in headerRows) {
            val candidate = linkedMapOf<Int, LocalDate>()
            for ((col, cell) in row) {
                if (col < shiftStartCol) continue
                val parsed = parseHeaderCellDate(cell.value, fallbackMonth, excelEpoch, patterns)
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
            if (intVal in 40000..65000) {
                return excelEpoch.plusDays(intVal.toLong())
            }
        }
        // Handle "1-Jan" / "01-Jan" / "1/1" without year
        val shortDayMonth = Regex("^(\\d{1,2})[-/ ]([A-Za-z]{3})$").matchEntire(clean)
        if (shortDayMonth != null) {
            val day = shortDayMonth.groupValues[1].toIntOrNull()
            val monStr = shortDayMonth.groupValues[2].uppercase(Locale.ENGLISH)
            val mon = Month.values().firstOrNull { it.name.startsWith(monStr) }
            if (day != null && mon != null) {
                val ym = YearMonth.of(fallbackMonth.year, mon)
                if (day in 1..ym.lengthOfMonth()) return ym.atDay(day)
            }
        }
        for (fmt in patterns) {
            val parsed = runCatching { LocalDate.parse(clean, fmt) }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }
}
