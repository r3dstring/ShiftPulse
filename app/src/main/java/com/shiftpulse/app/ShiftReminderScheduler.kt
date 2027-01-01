package com.shiftpulse.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

object ShiftReminderScheduler {
    const val CHANNEL_ID = "shift_pulse_reminders"
    const val EXTRA_TITLE = "extra_title"
    const val EXTRA_BODY = "extra_body"
    const val EXTRA_NOTIF_ID = "extra_notif_id"
    private const val WIDGET_MIDNIGHT_REQ_CODE = 3000

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Shift Reminders",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Pre-shift duty alerts (with area) and nightly tomorrow briefings"
                enableVibration(true)
            }
            manager.createNotificationChannel(channel)
        }
    }

    fun rescheduleAll(context: Context, refreshWidgets: Boolean = true) {
        ensureChannel(context)
        if (refreshWidgets) {
            ShiftWidgetProvider.refreshAll(context)
        }

        val storage = RosterStorage(context)
        val schedule = storage.loadSchedule() ?: run {
            cancelAll(context)
            return
        }
        val selectedName = storage.loadSelectedEmployee() ?: return
        val employee = schedule.employees.firstOrNull { it.name == selectedName } ?: return
        val settings = storage.loadSettings()
        val defs = storage.loadCustomDefinitions()

        cancelAll(context)
        if (!settings.enabled && !settings.eveningPreviewEnabled) return

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val now = LocalDateTime.now()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now()

        for (offset in 0L..31L) {
            val date = today.plusDays(offset)
            val entry = employee.shifts[date]
            if (entry != null) {
                val def = ShiftCatalog.resolve(entry.code, defs)
                val areaSuffix = if (entry.area != DutyArea.NONE) " • ${entry.area.displayName}" else ""

                if (settings.enabled && def.isWorkingShift && def.startTime != null) {
                    val shiftStart = LocalDateTime.of(date, def.startTime)
                    val triggerTime = shiftStart.minusMinutes(settings.minutesBeforeShift.toLong())
                    if (triggerTime.isAfter(now)) {
                        val reqCode = 1000 + offset.toInt()
                        scheduleSingleAlarm(
                            context = context,
                            alarmManager = alarmManager,
                            requestCode = reqCode,
                            triggerAtMillis = triggerTime.atZone(zone).toInstant().toEpochMilli(),
                            title = "Shift ${def.code}$areaSuffix in ${settings.minutesBeforeShift}m",
                            body = "${def.label} (${def.timeRangeFormatted()})$areaSuffix • ${employee.name}"
                        )
                    }
                }
            }

            if (settings.eveningPreviewEnabled) {
                val tomorrow = date.plusDays(1)
                val tomorrowEntry = employee.shifts[tomorrow]
                if (tomorrowEntry != null) {
                    val tomorrowDef = ShiftCatalog.resolve(tomorrowEntry.code, defs)
                    val tomorrowArea = if (tomorrowEntry.area != DutyArea.NONE) " • ${tomorrowEntry.area.displayName}" else ""
                    val previewTime = LocalDateTime.of(
                        date,
                        LocalTime.of(settings.eveningPreviewHour, settings.eveningPreviewMinute)
                    )
                    if (previewTime.isAfter(now)) {
                        val reqCode = 2000 + offset.toInt()
                        scheduleSingleAlarm(
                            context = context,
                            alarmManager = alarmManager,
                            requestCode = reqCode,
                            triggerAtMillis = previewTime.atZone(zone).toInstant().toEpochMilli(),
                            title = "Tomorrow: Shift ${tomorrowDef.code}$tomorrowArea",
                            body = if (tomorrowDef.isWorkingShift) {
                                "${tomorrowDef.label} (${tomorrowDef.timeRangeFormatted()})$tomorrowArea"
                            } else {
                                "No duty scheduled tomorrow (${tomorrowDef.label})."
                            }
                        )
                    }
                }
            }
        }
    }

    fun scheduleMidnightWidgetRefresh(context: Context) {
        if (!ShiftWidgetProvider.hasActiveWidgets(context)) return
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val nextMidnight = LocalDate.now().plusDays(1).atStartOfDay().plusSeconds(5)
        val triggerAtMillis = nextMidnight.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

        val intent = Intent(context, ShiftWidgetProvider::class.java).apply {
            action = ShiftWidgetProvider.ACTION_REFRESH_WIDGET
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            WIDGET_MIDNIGHT_REQ_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        scheduleExactOrFallback(alarmManager, triggerAtMillis, pendingIntent)
    }

    fun cancelMidnightWidgetRefresh(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, ShiftWidgetProvider::class.java).apply {
            action = ShiftWidgetProvider.ACTION_REFRESH_WIDGET
        }
        val pi = PendingIntent.getBroadcast(
            context,
            WIDGET_MIDNIGHT_REQ_CODE,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            alarmManager.cancel(pi)
            pi.cancel()
        }
    }

    fun cancelAll(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        for (reqCode in (1000..1035) + (2000..2035)) {
            val intent = Intent(context, ShiftAlarmReceiver::class.java)
            val pi = PendingIntent.getBroadcast(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) {
                alarmManager.cancel(pi)
                pi.cancel()
            }
        }
    }

    fun sendImmediateTestNotification(context: Context, title: String, body: String) {
        ensureChannel(context)
        postNotification(context, 9999, title, body)
    }

    private fun scheduleSingleAlarm(
        context: Context,
        alarmManager: AlarmManager,
        requestCode: Int,
        triggerAtMillis: Long,
        title: String,
        body: String
    ) {
        val intent = Intent(context, ShiftAlarmReceiver::class.java).apply {
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_BODY, body)
            putExtra(EXTRA_NOTIF_ID, requestCode)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        scheduleExactOrFallback(alarmManager, triggerAtMillis, pendingIntent)
    }

    private fun scheduleExactOrFallback(
        alarmManager: AlarmManager,
        triggerAtMillis: Long,
        pendingIntent: PendingIntent
    ) {
        val canScheduleExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else true

        if (canScheduleExact) {
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                return
            } catch (_: SecurityException) {
                // Fall back gracefully if exact alarm permission was revoked mid-flight
            }
        }
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
    }

    internal fun postNotification(context: Context, id: Int, title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(
                context, id, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()

        NotificationManagerCompat.from(context).notify(id, notification)
    }
}

class ShiftAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ShiftReminderScheduler.ensureChannel(context)
        val title = intent.getStringExtra(ShiftReminderScheduler.EXTRA_TITLE) ?: "Upcoming Shift"
        val body = intent.getStringExtra(ShiftReminderScheduler.EXTRA_BODY) ?: "Check ShiftPulse for your schedule."
        val id = intent.getIntExtra(ShiftReminderScheduler.EXTRA_NOTIF_ID, 1001)
        ShiftReminderScheduler.postNotification(context, id, title, body)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            ShiftReminderScheduler.rescheduleAll(context)
        }
    }
}
