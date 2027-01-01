package com.shiftpulse.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

class ShiftWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            updateAppWidget(context, appWidgetManager, appWidgetId)
        }
        ShiftReminderScheduler.scheduleMidnightWidgetRefresh(context)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        ShiftReminderScheduler.scheduleMidnightWidgetRefresh(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        ShiftReminderScheduler.cancelMidnightWidgetRefresh(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_REFRESH_WIDGET,
            Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                refreshAll(context)
                // Keep rolling 31-day reminders fresh across midnight transitions
                ShiftReminderScheduler.rescheduleAll(context, refreshWidgets = false)
            }
        }
    }

    companion object {
        const val ACTION_REFRESH_WIDGET = "com.shiftpulse.app.ACTION_REFRESH_WIDGET"
        private val DAY_FORMATTER = DateTimeFormatter.ofPattern("EEE d", Locale.ENGLISH)

        fun hasActiveWidgets(context: Context): Boolean {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ShiftWidgetProvider::class.java))
            return ids.isNotEmpty()
        }

        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ShiftWidgetProvider::class.java))
            if (ids.isEmpty()) return
            for (id in ids) {
                updateAppWidget(context, manager, id)
            }
            ShiftReminderScheduler.scheduleMidnightWidgetRefresh(context)
        }

        fun updateAppWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int
        ) {
            val storage = RosterStorage(context)
            val schedule = storage.loadSchedule()
            val selectedName = storage.loadSelectedEmployee()
            val defs = storage.loadCustomDefinitions()

            val employee = schedule?.employees?.firstOrNull { it.name == selectedName }
                ?: schedule?.employees?.firstOrNull()

            val today = LocalDate.now()
            val tomorrow = today.plusDays(1)
            val todayEntry = employee?.shifts?.get(today)
            val tomorrowEntry = employee?.shifts?.get(tomorrow)
            val todayDef = ShiftCatalog.resolve(todayEntry?.code, defs)
            val tomorrowDef = ShiftCatalog.resolve(tomorrowEntry?.code, defs)
            val todayArea = todayEntry?.area ?: DutyArea.NONE
            val tomorrowArea = tomorrowEntry?.area ?: DutyArea.NONE

            val views = RemoteViews(context.packageName, R.layout.widget_shift_pulse)

            val headerTitle = if (employee != null) {
                "SHIFTPULSE • ${employee.name.uppercase(Locale.ENGLISH)}"
            } else {
                "SHIFTPULSE • TAP TO UPLOAD"
            }
            views.setTextViewText(R.id.widget_header_title, headerTitle)

            val shiftChanged = employee != null && todayDef.code != tomorrowDef.code && tomorrowDef.isWorkingShift
            val areaChanged = employee != null &&
                todayArea != tomorrowArea &&
                tomorrowArea != DutyArea.NONE &&
                todayArea != DutyArea.NONE

            when {
                shiftChanged -> {
                    views.setViewVisibility(R.id.widget_change_badge, View.VISIBLE)
                    views.setTextViewText(R.id.widget_change_badge, "SHIFT ${todayDef.code} → ${tomorrowDef.code}")
                }
                areaChanged -> {
                    views.setViewVisibility(R.id.widget_change_badge, View.VISIBLE)
                    views.setTextViewText(R.id.widget_change_badge, "AREA → ${tomorrowArea.shortLabel}")
                }
                else -> views.setViewVisibility(R.id.widget_change_badge, View.GONE)
            }

            // TODAY Hero Card
            views.setTextViewText(
                R.id.widget_today_date,
                "TODAY • ${today.format(DAY_FORMATTER).uppercase(Locale.ENGLISH)}"
            )
            views.setTextViewText(R.id.widget_today_code, todayDef.code)
            views.setTextViewText(
                R.id.widget_today_label,
                if (employee == null) "No Roster" else todayDef.label
            )
            views.setTextViewText(
                R.id.widget_today_time,
                if (employee == null) "Tap to import" else todayDef.timeRangeFormatted()
            )
            views.setTextColor(R.id.widget_today_time, todayDef.accent.toInt())
            views.setInt(
                R.id.widget_today_card,
                "setBackgroundResource",
                gradientDrawableFor(todayDef.code)
            )
            bindAreaBadge(views, R.id.widget_today_area, todayArea)

            // TOMORROW Bold Card
            views.setTextViewText(
                R.id.widget_tomorrow_date,
                "TOMORROW • ${tomorrow.format(DAY_FORMATTER).uppercase(Locale.ENGLISH)}"
            )
            views.setTextViewText(R.id.widget_tomorrow_code, tomorrowDef.code)
            views.setTextViewText(
                R.id.widget_tomorrow_label,
                if (employee == null) "No Roster" else tomorrowDef.label
            )
            views.setTextViewText(
                R.id.widget_tomorrow_time,
                if (employee == null) "Excel / CSV / Image" else tomorrowDef.timeRangeFormatted()
            )
            views.setTextColor(R.id.widget_tomorrow_time, tomorrowDef.accent.toInt())
            views.setInt(
                R.id.widget_tomorrow_code,
                "setBackgroundResource",
                gradientDrawableFor(tomorrowDef.code)
            )
            bindAreaBadge(views, R.id.widget_tomorrow_area, tomorrowArea)

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                appWidgetId,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, pendingIntent)

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        private fun bindAreaBadge(views: RemoteViews, viewId: Int, area: DutyArea) {
            if (area == DutyArea.NONE) {
                views.setViewVisibility(viewId, View.GONE)
                return
            }
            views.setViewVisibility(viewId, View.VISIBLE)
            views.setTextViewText(viewId, area.shortLabel)
            views.setTextColor(viewId, area.badgeTextHex.toInt())
            val bgRes = when (area) {
                DutyArea.FIELD -> R.drawable.widget_area_field
                DutyArea.INTERMEDIATE -> R.drawable.widget_area_intermediate
                DutyArea.PRODUCT -> R.drawable.widget_area_product
                DutyArea.NONE -> R.drawable.widget_change_pill_bg
            }
            views.setInt(viewId, "setBackgroundResource", bgRes)
        }

        private fun gradientDrawableFor(code: String): Int = when (code.uppercase(Locale.ROOT)) {
            "A" -> R.drawable.widget_grad_a
            "B" -> R.drawable.widget_grad_b
            "C" -> R.drawable.widget_grad_c
            "G" -> R.drawable.widget_grad_g
            "D" -> R.drawable.widget_grad_d
            "N" -> R.drawable.widget_grad_n
            "WO" -> R.drawable.widget_grad_wo
            "L" -> R.drawable.widget_grad_l
            "T" -> R.drawable.widget_grad_t
            "--", "" -> R.drawable.widget_grad_default
            else -> R.drawable.widget_grad_custom
        }
    }
}
