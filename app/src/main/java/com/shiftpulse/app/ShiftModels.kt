package com.shiftpulse.app

import androidx.compose.ui.graphics.Color
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth

data class ShiftDefinition(
    val code: String,
    val label: String,
    val startTime: LocalTime?,
    val endTime: LocalTime?,
    val isWorkingShift: Boolean,
    val gradientStart: Long,
    val gradientEnd: Long,
    val accent: Long
) {
    fun timeRangeFormatted(): String {
        if (startTime == null || endTime == null) return "Full Day"
        return "%02d:%02d – %02d:%02d".format(
            startTime.hour, startTime.minute,
            endTime.hour, endTime.minute
        )
    }
}

data class EmployeeRoster(
    val name: String,
    val role: String,
    val shifts: Map<LocalDate, String>
)

data class ParsedSchedule(
    val fileName: String,
    val referenceMonth: YearMonth,
    val employees: List<EmployeeRoster>
)

data class OcrDraftEmployee(
    val name: String,
    val role: String,
    val columnShifts: Map<Int, String>
)

data class OcrDraftRoster(
    val fileName: String,
    val detectedStartDate: LocalDate,
    val columnCount: Int,
    val hasExplicitDateHeader: Boolean,
    val employees: List<OcrDraftEmployee>
) {
    fun toParsedSchedule(startDate: LocalDate): ParsedSchedule {
        val mapped = employees.map { emp ->
            val shiftMap = linkedMapOf<LocalDate, String>()
            for (col in 0 until columnCount) {
                val code = emp.columnShifts[col]
                if (!code.isNullOrBlank() && code != "--") {
                    shiftMap[startDate.plusDays(col.toLong())] = code
                }
            }
            EmployeeRoster(name = emp.name, role = emp.role, shifts = shiftMap)
        }
        return ParsedSchedule(
            fileName = fileName,
            referenceMonth = YearMonth.from(startDate),
            employees = mapped
        )
    }
}

data class ReminderSettings(
    val enabled: Boolean = true,
    val minutesBeforeShift: Int = 90,
    val eveningPreviewEnabled: Boolean = true,
    val eveningPreviewHour: Int = 21,
    val eveningPreviewMinute: Int = 0
)

object ShiftCatalog {
    val knownCodes = setOf("A", "B", "C", "D", "N", "G", "WO", "L", "T", "OFF", "CL", "EL", "SL")
    val editableCycle = listOf("A", "B", "C", "G", "D", "N", "WO", "L", "T", "--")

    fun defaultDefinitions(): Map<String, ShiftDefinition> = linkedMapOf(
        "A" to ShiftDefinition("A", "Morning Shift", LocalTime.of(6, 0), LocalTime.of(14, 0), true, 0xFFF59E0B, 0xFFD97706, 0xFFFDE68A),
        "B" to ShiftDefinition("B", "Afternoon Shift", LocalTime.of(14, 0), LocalTime.of(22, 0), true, 0xFF0EA5E9, 0xFF0369A1, 0xFFBAE6FD),
        "C" to ShiftDefinition("C", "Night Shift", LocalTime.of(22, 0), LocalTime.of(6, 0), true, 0xFF7C3AED, 0xFF4C1D95, 0xFFDDD6FE),
        "G" to ShiftDefinition("G", "General Shift", LocalTime.of(8, 0), LocalTime.of(16, 30), true, 0xFF10B981, 0xFF047857, 0xFFA7F3D0),
        "D" to ShiftDefinition("D", "Day Shift (12h)", LocalTime.of(8, 0), LocalTime.of(20, 0), true, 0xFF14B8A6, 0xFF0F766E, 0xFF99F6E4),
        "N" to ShiftDefinition("N", "Night Shift (12h)", LocalTime.of(20, 0), LocalTime.of(8, 0), true, 0xFF6366F1, 0xFF312E81, 0xFFC7D2FE),
        "WO" to ShiftDefinition("WO", "Weekly Off", null, null, false, 0xFFF97316, 0xFF9A3412, 0xFFFED7AA),
        "L" to ShiftDefinition("L", "On Leave", null, null, false, 0xFF22C55E, 0xFF166534, 0xFFBBF7D0),
        "T" to ShiftDefinition("T", "Training", LocalTime.of(9, 0), LocalTime.of(17, 0), true, 0xFF64748B, 0xFF334155, 0xFFE2E8F0)
    )

    fun resolve(code: String?, customDefs: Map<String, ShiftDefinition>): ShiftDefinition {
        val normalized = code?.trim()?.uppercase().orEmpty()
        if (normalized.isEmpty() || normalized == "--") {
            return ShiftDefinition("--", "Unscheduled", null, null, false, 0xFF334155, 0xFF1E293B, 0xFF94A3B8)
        }
        return customDefs[normalized]
            ?: defaultDefinitions()[normalized]
            ?: ShiftDefinition(normalized, "Shift $normalized", LocalTime.of(8, 0), LocalTime.of(16, 0), true, 0xFFEC4899, 0xFF9D174D, 0xFFFBCFE8)
    }

    fun ColorFrom(hex: Long): Color = Color(hex)
}
