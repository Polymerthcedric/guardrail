package dev.fidelco.guardrail

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import dev.fidelco.guardrail.core.RawUsageEvent
import dev.fidelco.guardrail.core.UsageAggregator
import java.util.Calendar

object Usage {

    private const val CACHE_TTL_MS = 5_000L
    private const val LOOKBACK_MS = 24L * 60L * 60L * 1_000L

    private val SYSTEM_EXCLUDE = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.launcher3",
        "com.android.deskclock",
        "com.android.soundrecorder",
        "com.google.android.captiveportallogin"
    )

    private val cacheLock = Any()
    private var cacheDayStart = 0L
    private var cacheTime = 0L
    private var cacheResult: Map<String, Long>? = null

    fun invalidate() {
        synchronized(cacheLock) {
            cacheResult = null
            cacheTime = 0L
            cacheDayStart = 0L
        }
    }

    @Suppress("DEPRECATION")
    fun hasAccess(ctx: Context): Boolean {
        val appOps = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                ctx.packageName
            )
        } else {
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                ctx.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun todayBegin(): Long = Calendar.getInstance().run {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        timeInMillis
    }

    @Suppress("DEPRECATION")
    fun todayPerApp(ctx: Context): Map<String, Long> {
        if (!hasAccess(ctx)) return emptyMap()
        val now = System.currentTimeMillis()
        val dayStart = todayBegin()
        synchronized(cacheLock) {
            if (cacheDayStart == dayStart && now - cacheTime < CACHE_TTL_MS && cacheResult != null) {
                return cacheResult!!
            }
        }
        val excluded = excluded(ctx)
        return try {
            val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val queryStart = dayStart - LOOKBACK_MS
            val events = usm.queryEvents(queryStart, now)
            val raw = ArrayList<RawUsageEvent>()
            val e = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                val pkg = e.packageName ?: continue
                if (pkg in excluded) continue
                val isFg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    when (e.eventType) {
                        UsageEvents.Event.ACTIVITY_RESUMED -> true
                        UsageEvents.Event.ACTIVITY_PAUSED -> false
                        else -> continue
                    }
                } else {
                    when (e.eventType) {
                        UsageEvents.Event.MOVE_TO_FOREGROUND -> true
                        UsageEvents.Event.MOVE_TO_BACKGROUND -> false
                        else -> continue
                    }
                }
                raw.add(RawUsageEvent(pkg, e.className, e.timeStamp, isFg))
            }
            val result = UsageAggregator.aggregate(raw, dayStart, now, excluded)
            synchronized(cacheLock) {
                cacheResult = result
                cacheTime = now
                cacheDayStart = dayStart
            }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun excluded(ctx: Context): Set<String> {
        val out = HashSet<String>()
        out.add(ctx.packageName)
        out.addAll(SYSTEM_EXCLUDE)
        out.addAll(AppCatalog.settingsPackages(ctx))
        out.addAll(AppCatalog.homePackages(ctx))
        return out
    }

    fun todayFor(ctx: Context, pkg: String): Long =
        todayPerApp(ctx)[pkg] ?: 0L

    fun todayTotal(ctx: Context): Long =
        todayPerApp(ctx).values.sum()

    fun mmss(ms: Long): String = UsageAggregator.formatDuration(ms)
}
