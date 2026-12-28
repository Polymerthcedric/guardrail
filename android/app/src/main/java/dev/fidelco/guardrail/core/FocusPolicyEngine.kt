package dev.fidelco.guardrail.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale
import kotlin.math.abs

data class TimeWindow(val start: Int, val end: Int) {
    fun contains(minuteOfDay: Int): Boolean =
        if (end > start) {
            minuteOfDay >= start && minuteOfDay < end
        } else {
            minuteOfDay >= start || minuteOfDay < end
        }
}

enum class FocusPreset(
    val id: String,
    val title: String,
    val subtitle: String,
    val windows: List<TimeWindow>,
    val clearsLimits: Boolean = false
) {
    FOCUS("focus", "Focus", "Every day 7:00\u201319:00", listOf(TimeWindow(7 * 60, 19 * 60))),
    DEEP_WORK("deep_work", "Deep work", "Every day 8:00\u201318:00", listOf(TimeWindow(8 * 60, 18 * 60))),
    FAMILY("family", "Family time", "Every day 18:00\u201321:00", listOf(TimeWindow(18 * 60, 21 * 60))),
    WIND_DOWN("wind_down", "Wind-down", "Overnight 22:00\u20137:00", listOf(TimeWindow(22 * 60, 7 * 60))),
    UNBLOCK_ALL("unblock", "Unblock everything", "Clears all windows and daily limits", emptyList(), clearsLimits = true)
}

enum class BlockReason(val code: String) {
    LOCKDOWN("lockdown"),
    WINDOW("window"),
    USAGE_ACCESS("usage_access"),
    LIMIT("limit"),
    INCOGNITO("incognito");

    companion object {
        fun fromCode(code: String?): BlockReason? = entries.firstOrNull { it.code == code }
    }
}

sealed class AccessDecision {
    data object Allow : AccessDecision()
    data class MindfulDelay(val seconds: Int) : AccessDecision()
    data class Block(val reason: BlockReason) : AccessDecision()
}

data class ClockTamperState(
    val anchorWall: Long?,
    val anchorUptime: Long?,
    val lockdown: Boolean,
    val lockdownSinceMs: Long?
)

data class EmergencyState(
    val savedDay: String?,
    val left: Int
)

object FocusPolicyEngine {

    const val START_HOUR = 7
    const val END_HOUR = 19
    const val WIN_DEFAULT = ""
    const val WIN_OFF = "OFF"
    const val EMERGENCY_DAILY = 3
    const val EMERGENCY_GRACE_MS = 120_000L
    const val CLOCK_TAMPER_MS = 90_000L
    const val LOCKDOWN_MANUAL_COOLDOWN_MS = 5 * 60_000L

    val DEFAULT_DOMAINS = linkedSetOf(
        "youtube.com", "m.youtube.com", "youtu.be",
        "pornhub.com", "xvideos.com", "xnxx.com",
        "facebook.com", "instagram.com", "tiktok.com",
        "reddit.com", "twitter.com", "x.com",
        "netflix.com", "twitch.tv", "snapchat.com",
        "primevideo.com", "9gag.com", "buzzfeed.com"
    )

    val DEFAULT_WINDOWS: List<TimeWindow> = listOf(TimeWindow(START_HOUR * 60, END_HOUR * 60))

    fun shouldGatePackage(
        packageName: String,
        restrictedApps: Set<String>,
        lockdownActive: Boolean,
        recoveryPackages: Set<String> = emptySet()
    ): Boolean {
        if (packageName in recoveryPackages) return false
        return lockdownActive || packageName in restrictedApps
    }

    /**
     * Returns the AccessibilityService package filter, or null to observe all
     * packages when lockdown is active so non-restricted apps cannot slip through.
     */
    fun packagesToObserve(
        restrictedApps: Set<String>,
        recoveryPackages: Set<String>,
        browserPackages: Set<String>,
        lockdownActive: Boolean = false
    ): Set<String>? = if (lockdownActive) null else (restrictedApps + recoveryPackages + browserPackages)

    fun parseWindows(raw: String?): List<TimeWindow> {
        val value = raw ?: WIN_DEFAULT
        return when (value) {
            WIN_DEFAULT -> DEFAULT_WINDOWS
            WIN_OFF -> emptyList()
            else -> value.split(",").mapNotNull { spec ->
                val parts = spec.trim().split("-")
                val s = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
                val e = parts.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
                if (s !in 0..1439 || e !in 0..1439 || e == s) null else TimeWindow(s, e)
            }
        }
    }

    fun serializeWindows(windows: List<TimeWindow>): String {
        val clean = windows.distinct()
            .filter { it.end != it.start && it.start in 0..1439 && it.end in 0..1439 }
        return when {
            clean.isEmpty() -> WIN_OFF
            clean == DEFAULT_WINDOWS -> WIN_DEFAULT
            else -> clean.joinToString(",") { "${it.start}-${it.end}" }
        }
    }

    fun describeWindows(windows: List<TimeWindow>): String = when {
        windows.isEmpty() -> "disabled"
        windows == DEFAULT_WINDOWS -> "every day 7:00\u201319:00"
        else -> windows.joinToString(", ") { w ->
            val start = LocalTime.MIN.plusMinutes(w.start.toLong())
            val end = LocalTime.MIN.plusMinutes(w.end.toLong())
            "${formatHhMm(start)}\u2013${formatHhMm(end)}"
        }
    }

    private fun formatHhMm(t: LocalTime): String =
        String.format(Locale.US, "%02d:%02d", t.hour, t.minute).replaceFirst(Regex("^0"), "")

    fun isWindowActive(windows: List<TimeWindow>, now: LocalTime): Boolean {
        val m = now.hour * 60 + now.minute
        return windows.any { it.contains(m) }
    }

    fun evaluate(
        packageName: String,
        restrictedApps: Set<String>,
        recoveryPackages: Set<String>,
        windows: List<TimeWindow>,
        dailyLimitMinutes: Int,
        usedTodayMs: Long,
        hasUsageAccess: Boolean,
        lockdownActive: Boolean,
        strictMode: Boolean,
        bypassActive: Boolean,
        mindfulDelaySeconds: Int,
        now: LocalTime,
        includeMindfulDelay: Boolean = false
    ): AccessDecision {
        if (!shouldGatePackage(packageName, restrictedApps, lockdownActive, recoveryPackages)) {
            return if (includeMindfulDelay && mindfulDelaySeconds > 0 && packageName !in recoveryPackages) {
                AccessDecision.MindfulDelay(mindfulDelaySeconds)
            } else {
                AccessDecision.Allow
            }
        }
        val activeBypass = !lockdownActive && !strictMode && bypassActive
        if (activeBypass) return AccessDecision.Allow

        if (lockdownActive) return AccessDecision.Block(BlockReason.LOCKDOWN)
        if (isWindowActive(windows, now)) return AccessDecision.Block(BlockReason.WINDOW)
        if (dailyLimitMinutes > 0 && !hasUsageAccess) return AccessDecision.Block(BlockReason.USAGE_ACCESS)
        if (dailyLimitMinutes > 0 && usedTodayMs >= dailyLimitMinutes * 60_000L) {
            return AccessDecision.Block(BlockReason.LIMIT)
        }
        if (includeMindfulDelay && mindfulDelaySeconds > 0 && packageName !in recoveryPackages) {
            return AccessDecision.MindfulDelay(mindfulDelaySeconds)
        }
        return AccessDecision.Allow
    }

    fun nextTransition(windowsList: List<List<TimeWindow>>, now: LocalDateTime): LocalDateTime? =
        windowsList.flatten()
            .flatMap { listOf(it.start, it.end) }
            .distinct()
            .map { minute ->
                val target = now.toLocalDate().atStartOfDay().plusMinutes(minute.toLong())
                if (target.isAfter(now)) target else target.plusDays(1)
            }
            .minOrNull()

    fun domainBlocked(host: String, domains: Set<String>): Boolean {
        val h = host.lowercase(Locale.US).trimEnd('.')
        if (h.isEmpty()) return false
        return domains.any { raw ->
            val d = raw.lowercase(Locale.US).trimEnd('.')
            d.isNotEmpty() && (h == d || h.endsWith(".$d"))
        }
    }

    fun parseDomainList(raw: String): Set<String> =
        raw.lineSequence()
            .map { it.substringBefore('#').trim().lowercase(Locale.US).trimEnd('.') }
            .filter { it.isNotEmpty() && !it.contains(' ') }
            .toCollection(LinkedHashSet())

    fun serializeDomainList(domains: Set<String>): String =
        domains.map { it.trim().lowercase(Locale.US).trimEnd('.') }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .joinToString("\n")

    fun reconcileEmergencies(state: EmergencyState, today: LocalDate, maxDaily: Int = EMERGENCY_DAILY): EmergencyState {
        val savedDate = state.savedDay?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        return if (savedDate == null || today.isAfter(savedDate)) {
            EmergencyState(today.toString(), maxDaily)
        } else {
            state
        }
    }

    fun consumeEmergency(state: EmergencyState, today: LocalDate, maxDaily: Int = EMERGENCY_DAILY): Pair<EmergencyState, Boolean> {
        val current = reconcileEmergencies(state, today, maxDaily)
        return if (current.left <= 0) {
            current to false
        } else {
            current.copy(left = current.left - 1) to true
        }
    }

    fun evaluateClockTamper(
        current: ClockTamperState,
        nowWall: Long,
        nowUptime: Long,
        toleranceMs: Long = CLOCK_TAMPER_MS
    ): ClockTamperState {
        val wall = current.anchorWall
        val up = current.anchorUptime
        if (wall == null || up == null) {
            return current.copy(anchorWall = nowWall, anchorUptime = nowUptime)
        }
        if (up > nowUptime) {
            // Device rebooted: re-anchor uptime without clearing an existing lockdown.
            return current.copy(anchorWall = nowWall, anchorUptime = nowUptime)
        }
        val expected = wall + (nowUptime - up)
        return if (abs(nowWall - expected) > toleranceMs) {
            ClockTamperState(
                anchorWall = wall,
                anchorUptime = up,
                lockdown = true,
                lockdownSinceMs = current.lockdownSinceMs ?: nowWall
            )
        } else {
            // Back in sync: auto-clear lockdown and advance anchor.
            ClockTamperState(
                anchorWall = nowWall,
                anchorUptime = nowUptime,
                lockdown = false,
                lockdownSinceMs = null
            )
        }
    }

    fun manualClearCooldownRemainingMs(
        lockdownSinceMs: Long?,
        nowWallMs: Long,
        cooldownMs: Long = LOCKDOWN_MANUAL_COOLDOWN_MS
    ): Long {
        if (lockdownSinceMs == null) return 0L
        val elapsed = (nowWallMs - lockdownSinceMs).coerceAtLeast(0L)
        return (cooldownMs - elapsed).coerceAtLeast(0L)
    }

    fun isChromeIncognitoText(text: String?): Boolean {
        val normalized = text?.lowercase(Locale.US)?.replace('\u2019', '\'')?.trim() ?: return false
        return normalized == "you've gone incognito"
    }

    fun isAppInfoScreen(
        className: String?,
        texts: List<String>,
        appLabel: String,
        packageName: String
    ): Boolean {
        val cls = className?.lowercase(Locale.US).orEmpty()
        val label = appLabel.lowercase(Locale.US)
        val mentionsSelf = texts.any {
            val t = it.lowercase(Locale.US)
            t == label || t == packageName.lowercase(Locale.US)
        }
        if (!mentionsSelf) return false
        val isExplicitAppInfo = cls.contains("installedappdetails") ||
            cls.contains("appinfo") ||
            cls.contains("applicationdetails")
        if (isExplicitAppInfo) return true
        // Fallback: require "force stop" AND "uninstall" to be visible alongside the app label
        // so Accessibility / Usage Access / Battery / Notification settings are never false-positives.
        val hasForceStop = texts.any { it.contains("force stop", ignoreCase = true) }
        val hasUninstall = texts.any { it.contains("uninstall", ignoreCase = true) || it.contains("disable", ignoreCase = true) }
        return hasForceStop && hasUninstall
    }
}
