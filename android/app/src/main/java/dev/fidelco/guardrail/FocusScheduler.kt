package dev.fidelco.guardrail

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.fidelco.guardrail.core.FocusPolicyEngine
import java.time.LocalDateTime
import java.time.ZoneId

object FocusScheduler {

    private const val CHANNEL = "focus"
    private const val REQ_REFRESH = 1
    private const val NOTIF_ID = 2

    fun schedule(ctx: Context) {
        ensureChannel(ctx)
        val now = LocalDateTime.now()
        val prefs = ctx.getSharedPreferences(Blocked.PREFS_NAME, Context.MODE_PRIVATE)
        val apps = Blocked.restrictedApps(prefs)
        val next = FocusPolicyEngine.nextTransition(apps.map { Blocked.windowsFor(it, prefs) }, now)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (next == null) am.cancel(alarm(ctx))
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis(next), alarm(ctx))

        val lockdown = Blocked.isLockdown(prefs)
        val activeWindow = apps.any { Blocked.windowActive(it, prefs, now.toLocalTime()) }
        val enforced = gateActive(ctx) || AppCatalog.isDefaultLauncher(ctx)
        if ((lockdown || activeWindow) && enforced) {
            show(ctx, lockdown)
        } else {
            cancel(ctx)
        }
    }

    fun show(ctx: Context, lockdown: Boolean = false) {
        ensureChannel(ctx)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val content = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (lockdown) "Lockdown active" else "Restrictions active"
        val text = if (lockdown) {
            "Clock tamper detected \u00b7 tap to review"
        } else {
            "A scheduled app restriction is active \u00b7 tap to manage"
        }
        val notification = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(content)
            .setOngoing(true)
            .build()
        nm.notify(NOTIF_ID, notification)
    }

    fun cancel(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIF_ID)
    }

    private fun alarm(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx,
            REQ_REFRESH,
            Intent(ctx, WindowAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    fun gateActive(ctx: Context): Boolean {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        return am.getEnabledAccessibilityServiceList(
            android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        ).any {
            it.resolveInfo.serviceInfo.packageName == ctx.packageName &&
                it.resolveInfo.serviceInfo.name == GuardrailAccessibilityService::class.java.name
        }
    }

    private fun millis(ldt: LocalDateTime): Long =
        ldt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Focus window", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shows while the focus window is active"
                }
            )
        }
    }
}
