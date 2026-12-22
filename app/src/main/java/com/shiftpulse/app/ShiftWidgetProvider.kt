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
            val todayDef = ShiftCatalog.resolve(employee?.shifts?.get(today), defs)
            val tomorrowDef = ShiftCatalog.resolve(employee?.shifts?.get(tomorrow), defs)

            val views = RemoteViews(context.packageName, R.layout.widget_shift_pulse)

            // Header & Shift-Change Indicator
            val headerTitle = if (employee != null) {
                "SHIFTPULSE • ${employee.name.uppercase(Locale.ENGLISH)}"
            } else {
                "SHIFTPULSE • TAP TO UPLOAD ROSTER"
            }
            views.setTextViewText(R.id.widget_header_title, headerTitle)

            val showChangeBadge = employee != null &&
                todayDef.code != tomorrowDef.code &&
                tomorrowDef.isWorkingShift
            if (showChangeBadge) {
                views.setViewVisibility(R.id.widget_change_badge, View.VISIBLE)
                views.setTextViewText(
                    R.id.widget_change_badge,
                    "CHANGE ${todayDef.code} → ${tomorrowDef.code}"
                )
            } else {
                views.setViewVisibility(R.id.widget_change_badge, View.GONE)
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

            // Tap anywhere on the widget to open ShiftPulse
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
