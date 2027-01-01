package com.shiftpulse.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth

class RosterStorage(context: Context) {
    private val prefs = context.getSharedPreferences("shift_pulse_prefs", Context.MODE_PRIVATE)

    fun saveSchedule(schedule: ParsedSchedule) {
        val root = JSONObject().apply {
            put("version", 2)
            put("fileName", schedule.fileName)
            put("month", schedule.referenceMonth.toString())
            val empArr = JSONArray()
            schedule.employees.forEach { emp ->
                val obj = JSONObject().apply {
                    put("name", emp.name)
                    put("role", emp.role)
                    val shiftsObj = JSONObject()
                    emp.shifts.forEach { (date, entry) ->
                        shiftsObj.put(
                            date.toString(),
                            JSONObject().apply {
                                put("code", entry.code)
                                put("area", entry.area.name)
                            }
                        )
                    }
                    put("shifts", shiftsObj)
                }
                empArr.put(obj)
            }
            put("employees", empArr)
        }
        prefs.edit().putString("schedule_json", root.toString()).apply()
    }

    fun loadSchedule(): ParsedSchedule? {
        val raw = prefs.getString("schedule_json", null) ?: return null
        return runCatching {
            val root = JSONObject(raw)
            val fileName = root.getString("fileName")
            val month = YearMonth.parse(root.getString("month"))
            val empArr = root.getJSONArray("employees")
            val employees = buildList {
                for (i in 0 until empArr.length()) {
                    val obj = empArr.getJSONObject(i)
                    val shiftsObj = obj.getJSONObject("shifts")
                    val shifts = linkedMapOf<LocalDate, ShiftEntry>()
                    shiftsObj.keys().forEach { dateKey ->
                        val date = LocalDate.parse(dateKey)
                        val value = shiftsObj.get(dateKey)
                        val entry = if (value is JSONObject) {
                            ShiftEntry(
                                code = value.optString("code", ""),
                                area = DutyArea.fromStored(value.optString("area", "NONE"))
                            ).normalized()
                        } else {
                            // Seamless migration from v1.x plain-string shift format
                            ShiftEntry(value.toString(), DutyArea.NONE).normalized()
                        }
                        if (entry.code.isNotEmpty()) shifts[date] = entry
                    }
                    add(EmployeeRoster(obj.getString("name"), obj.optString("role", ""), shifts))
                }
            }
            ParsedSchedule(fileName, month, employees)
        }.getOrNull()
    }

    fun clearSchedule() {
        prefs.edit()
            .remove("schedule_json")
            .remove("selected_employee")
            .apply()
    }

    fun saveSelectedEmployee(name: String) {
        prefs.edit().putString("selected_employee", name).apply()
    }

    fun loadSelectedEmployee(): String? = prefs.getString("selected_employee", null)

    fun saveSettings(settings: ReminderSettings) {
        prefs.edit()
            .putBoolean("rem_enabled", settings.enabled)
            .putInt("rem_minutes_before", settings.minutesBeforeShift)
            .putBoolean("rem_preview_enabled", settings.eveningPreviewEnabled)
            .putInt("rem_preview_hour", settings.eveningPreviewHour)
            .putInt("rem_preview_minute", settings.eveningPreviewMinute)
            .apply()
    }

    fun loadSettings(): ReminderSettings = ReminderSettings(
        enabled = prefs.getBoolean("rem_enabled", true),
        minutesBeforeShift = prefs.getInt("rem_minutes_before", 90),
        eveningPreviewEnabled = prefs.getBoolean("rem_preview_enabled", true),
        eveningPreviewHour = prefs.getInt("rem_preview_hour", 21),
        eveningPreviewMinute = prefs.getInt("rem_preview_minute", 0)
    )

    fun saveCustomDefinitions(defs: Map<String, ShiftDefinition>) {
        val root = JSONObject()
        defs.forEach { (code, def) ->
            root.put(code, JSONObject().apply {
                put("label", def.label)
                put("start", def.startTime?.toString() ?: "")
                put("end", def.endTime?.toString() ?: "")
                put("working", def.isWorkingShift)
                put("gs", def.gradientStart)
                put("ge", def.gradientEnd)
                put("ac", def.accent)
            })
        }
        prefs.edit().putString("shift_defs_json", root.toString()).apply()
    }

    fun loadCustomDefinitions(): Map<String, ShiftDefinition> {
        val defaults = ShiftCatalog.defaultDefinitions().toMutableMap()
        val raw = prefs.getString("shift_defs_json", null) ?: return defaults
        runCatching {
            val root = JSONObject(raw)
            root.keys().forEach { code ->
                val obj = root.getJSONObject(code)
                val startStr = obj.optString("start", "")
                val endStr = obj.optString("end", "")
                defaults[code] = ShiftDefinition(
                    code = code,
                    label = obj.getString("label"),
                    startTime = startStr.takeIf { it.isNotEmpty() }?.let { LocalTime.parse(it) },
                    endTime = endStr.takeIf { it.isNotEmpty() }?.let { LocalTime.parse(it) },
                    isWorkingShift = obj.getBoolean("working"),
                    gradientStart = obj.getLong("gs"),
                    gradientEnd = obj.getLong("ge"),
                    accent = obj.getLong("ac")
                )
            }
        }
        return defaults
    }
}
