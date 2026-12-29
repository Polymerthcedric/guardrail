package dev.fidelco.guardrail

import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import dev.fidelco.guardrail.core.ClockTamperState
import dev.fidelco.guardrail.core.EmergencyState
import dev.fidelco.guardrail.core.FocusMode
import dev.fidelco.guardrail.core.FocusModeBaseline
import dev.fidelco.guardrail.core.FocusModes
import dev.fidelco.guardrail.core.FocusPolicyEngine
import dev.fidelco.guardrail.core.TextAlignMode
import dev.fidelco.guardrail.core.TextSizeMode
import dev.fidelco.guardrail.core.TimeWindow
import dev.fidelco.guardrail.core.WallpaperPolicy
import java.time.LocalDate
import java.time.LocalTime

object Blocked {

    private const val TAG = "Guardrail"
    const val PREFS_NAME = "guardrail"

    private val defaultRestrictedApps = setOf(
        "com.google.android.youtube",
        "com.zhiliaoapp.musically",
        "com.instagram.android",
        "com.facebook.katana",
        "com.twitter.android",
        "com.reddit.frontpage",
        "com.netflix.mediaclient",
        "tv.twitch.android.app",
        "com.snapchat.android",
        "com.pinterest"
    )

    const val KEY_RESTRICTED_APPS = "restricted_apps"
    const val KEY_LOCKDOWN = "clock_lockdown"
    const val KEY_LOCKDOWN_SINCE = "clock_lockdown_since"
    const val KEY_STRICT = "strict_no_bypass"
    const val KEY_DNS_DOMAINS = "dns_domains"
    const val KEY_DNS_FOLLOW_SCHEDULE = "dns_follow_schedule"
    const val KEY_DEFAULT_DELAY_SEC = "launcher_default_delay_sec"
    private const val KEY_FOCUS_MODES = "focus_modes"
    private const val KEY_ACTIVE_MODE = "focus_active_mode"
    private const val KEY_FOCUS_MODE_BASELINE = "focus_mode_baseline"

    private const val KEY_EMERG_DAY = "emerg_day"
    private const val KEY_EMERG_LEFT = "emerg_left"
    private const val KEY_ANCH_WALL = "clock_anchor_wall"
    private const val KEY_ANCH_UPTIME = "clock_anchor_uptime"

    // Launcher customization keys
    private const val KEY_PINNED = "launcher_pinned"
    private const val KEY_HIDDEN = "launcher_hidden"
    private const val KEY_RENAME_PREFIX = "launcher_rename_"
    private const val KEY_FOLDER_PREFIX = "launcher_folder_"
    private const val KEY_ALIGN = "launcher_align"
    private const val KEY_TEXT_SIZE = "launcher_text_size"
    private const val KEY_OLED = "launcher_oled"
    private const val KEY_SWIPE_LEFT = "launcher_swipe_left"
    private const val KEY_SWIPE_RIGHT = "launcher_swipe_right"
    private const val KEY_AUTO_OPEN_SEARCH = "launcher_auto_open"
    private const val KEY_SHOW_USAGE_HOME = "launcher_show_usage"
    private const val KEY_WALLPAPER = "launcher_wallpaper"
    private const val KEY_WALLPAPER_INDEX = "launcher_wallpaper_index"
    private const val KEY_LOCK_WALLPAPER = "launcher_lock_wallpaper"
    private const val KEY_LOCK_WALLPAPER_APPLIED = "launcher_lock_wallpaper_applied"
    private const val KEY_CHROME_RECOVERY_UNTIL = "chrome_recovery_until"
    private const val KEY_DOUBLE_TAP_LOCK = "launcher_double_tap_lock"
    private const val KEY_BOLD_FONT = "launcher_bold_font"
    private const val KEY_SHOW_DATE = "launcher_show_date"
    private const val KEY_DELAY_PREFIX = "delay_"

    val START_HOUR = FocusPolicyEngine.START_HOUR
    val END_HOUR = FocusPolicyEngine.END_HOUR
    val EMERGENCY_DAILY = FocusPolicyEngine.EMERGENCY_DAILY
    val EMERGENCY_GRACE_MS = FocusPolicyEngine.EMERGENCY_GRACE_MS
    val CLOCK_TAMPER_MS = FocusPolicyEngine.CLOCK_TAMPER_MS

    val domains: Set<String>
        get() = FocusPolicyEngine.DEFAULT_DOMAINS

    fun restrictedApps(prefs: SharedPreferences): Set<String> =
        prefs.getStringSet(KEY_RESTRICTED_APPS, null)?.toSet() ?: defaultRestrictedApps

    fun initializeRestrictedApps(prefs: SharedPreferences, installedPackages: Set<String>) {
        if (!prefs.contains(KEY_RESTRICTED_APPS)) {
            setRestrictedApps(prefs, defaultRestrictedApps.intersect(installedPackages))
        }
    }

    fun setRestrictedApps(prefs: SharedPreferences, packages: Set<String>) {
        prefs.edit().putStringSet(KEY_RESTRICTED_APPS, packages.toSet()).apply()
    }

    fun customDomains(prefs: SharedPreferences): Set<String> {
        val raw = prefs.getString(KEY_DNS_DOMAINS, null) ?: return FocusPolicyEngine.DEFAULT_DOMAINS
        val parsed = FocusPolicyEngine.parseDomainList(raw)
        return parsed.ifEmpty { emptySet() }
    }

    fun setCustomDomains(prefs: SharedPreferences, domains: Set<String>) {
        prefs.edit().putString(KEY_DNS_DOMAINS, FocusPolicyEngine.serializeDomainList(domains)).apply()
    }

    fun resetDomainsToDefault(prefs: SharedPreferences) {
        prefs.edit().remove(KEY_DNS_DOMAINS).apply()
    }

    fun dnsFollowSchedule(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_DNS_FOLLOW_SCHEDULE, false)

    fun setDnsFollowSchedule(prefs: SharedPreferences, follow: Boolean) {
        prefs.edit().putBoolean(KEY_DNS_FOLLOW_SCHEDULE, follow).apply()
    }

    fun shouldFilterDnsNow(prefs: SharedPreferences, now: LocalTime = LocalTime.now()): Boolean {
        if (!dnsFollowSchedule(prefs)) return true
        if (isLockdown(prefs)) return true
        return restrictedApps(prefs).any { windowActive(it, prefs, now) }
    }

    fun domainBlocked(host: String, prefs: SharedPreferences? = null): Boolean {
        val list = if (prefs != null) customDomains(prefs) else FocusPolicyEngine.DEFAULT_DOMAINS
        return FocusPolicyEngine.domainBlocked(host, list)
    }

    fun windowActive(pkg: String, prefs: SharedPreferences, now: LocalTime = LocalTime.now()): Boolean =
        FocusPolicyEngine.isWindowActive(windowsFor(pkg, prefs), now)

    fun windowsFor(pkg: String, prefs: SharedPreferences): List<TimeWindow> =
        FocusPolicyEngine.parseWindows(prefs.getString(keyWin(pkg), FocusPolicyEngine.WIN_DEFAULT))

    fun setCustomWindows(pkg: String, prefs: SharedPreferences, windows: List<TimeWindow>) {
        prefs.edit().putString(keyWin(pkg), FocusPolicyEngine.serializeWindows(windows)).apply()
    }

    fun focusModes(prefs: SharedPreferences): List<FocusMode> =
        FocusModes.parse(prefs.getString(KEY_FOCUS_MODES, null))

    fun setFocusModes(prefs: SharedPreferences, modes: List<FocusMode>) {
        prefs.edit().putString(KEY_FOCUS_MODES, FocusModes.serialize(modes)).apply()
    }

    fun deleteFocusMode(prefs: SharedPreferences, id: String): Boolean {
        val modes = focusModes(prefs)
        if (modes.none { it.id == id }) return false
        val wasActive = FocusModes.shouldRestoreBaselineOnDelete(activeFocusModeId(prefs), id)
        if (wasActive) restoreFocusModeBaseline(prefs)
        setFocusModes(prefs, modes.filterNot { it.id == id })
        return wasActive
    }

    /** Restore the per-app schedules and restricted set from before custom modes were applied. */
    fun restoreFocusModeBaseline(prefs: SharedPreferences) {
        val baseline = FocusModes.parseBaseline(prefs.getString(KEY_FOCUS_MODE_BASELINE, null))
        val activeId = activeFocusModeId(prefs)
        val legacyCustomModeActive = baseline == null && activeId != null &&
            focusModes(prefs).any { it.id == activeId }
        val editor = prefs.edit().remove(KEY_FOCUS_MODE_BASELINE).remove(KEY_ACTIVE_MODE)
        if (baseline != null) {
            editor.putStringSet(KEY_RESTRICTED_APPS, baseline.restrictedPackages.toMutableSet())
            baseline.rawWindows.forEach { (pkg, raw) ->
                val key = keyWin(pkg)
                if (raw == null) editor.remove(key) else editor.putString(key, raw)
            }
        } else if (legacyCustomModeActive) {
            restrictedApps(prefs).forEach { pkg ->
                editor.putString(keyWin(pkg), FocusPolicyEngine.WIN_DEFAULT)
            }
        }
        editor.apply()
    }

    fun activeFocusModeId(prefs: SharedPreferences): String? =
        prefs.getString(KEY_ACTIVE_MODE, null)?.takeIf { it.isNotBlank() }

    fun setActiveFocusModeId(prefs: SharedPreferences, id: String?) {
        val editor = prefs.edit()
        if (id.isNullOrBlank()) editor.remove(KEY_ACTIVE_MODE) else editor.putString(KEY_ACTIVE_MODE, id)
        editor.apply()
    }

    fun applyFocusMode(prefs: SharedPreferences, mode: FocusMode) {
        val restricted = restrictedApps(prefs)
        val affected = restricted + mode.packages
        val currentWindows = affected.associateWith { pkg ->
            if (prefs.contains(keyWin(pkg))) prefs.getString(keyWin(pkg), "") else null
        }
        val baseline = FocusModes.parseBaseline(prefs.getString(KEY_FOCUS_MODE_BASELINE, null))
            ?.let { FocusModes.extendBaseline(it, currentWindows) }
            ?: FocusModeBaseline(restricted, currentWindows)
        prefs.edit().putString(KEY_FOCUS_MODE_BASELINE, FocusModes.serializeBaseline(baseline)).apply()
        // Newly chosen packages must be restricted so the policy engine evaluates them.
        val expanded = affected
        if (expanded != restricted) setRestrictedApps(prefs, expanded)
        val editor = prefs.edit()
        FocusModes.windowsForMode(mode, expanded).forEach { (pkg, windows) ->
            editor.putString(keyWin(pkg), FocusPolicyEngine.serializeWindows(windows))
        }
        editor.putString(KEY_ACTIVE_MODE, mode.id)
        editor.commit()
    }

    fun describeWindow(pkg: String, prefs: SharedPreferences): String =
        FocusPolicyEngine.describeWindows(windowsFor(pkg, prefs))

    fun limitMinutes(pkg: String, prefs: SharedPreferences): Int =
        prefs.getInt(keyLimit(pkg), 0)

    fun setLimitMinutes(pkg: String, prefs: SharedPreferences, minutes: Int) {
        prefs.edit().putInt(keyLimit(pkg), minutes.coerceIn(0, 1440)).apply()
    }

    fun mindfulDelaySeconds(pkg: String, prefs: SharedPreferences): Int {
        val perApp = prefs.getInt(KEY_DELAY_PREFIX + pkg, -1)
        return if (perApp >= 0) perApp else defaultMindfulDelaySeconds(prefs)
    }

    fun setMindfulDelaySeconds(pkg: String, prefs: SharedPreferences, seconds: Int) {
        prefs.edit().putInt(KEY_DELAY_PREFIX + pkg, seconds.coerceIn(0, 60)).apply()
    }

    fun clearMindfulDelayOverride(pkg: String, prefs: SharedPreferences) {
        prefs.edit().remove(KEY_DELAY_PREFIX + pkg).apply()
    }

    fun hasMindfulDelayOverride(pkg: String, prefs: SharedPreferences): Boolean =
        prefs.contains(KEY_DELAY_PREFIX + pkg)

    fun defaultMindfulDelaySeconds(prefs: SharedPreferences): Int =
        prefs.getInt(KEY_DEFAULT_DELAY_SEC, 0)

    fun setDefaultMindfulDelaySeconds(prefs: SharedPreferences, seconds: Int) {
        prefs.edit().putInt(KEY_DEFAULT_DELAY_SEC, seconds.coerceIn(0, 60)).apply()
    }

    fun emergenciesLeft(prefs: SharedPreferences): Int {
        val today = LocalDate.now()
        val prev = EmergencyState(
            savedDay = prefs.getString(KEY_EMERG_DAY, null),
            left = prefs.getInt(KEY_EMERG_LEFT, FocusPolicyEngine.EMERGENCY_DAILY)
        )
        val next = FocusPolicyEngine.reconcileEmergencies(prev, today)
        if (next != prev) {
            prefs.edit()
                .putString(KEY_EMERG_DAY, next.savedDay)
                .putInt(KEY_EMERG_LEFT, next.left)
                .commit()
        }
        return next.left
    }

    fun useEmergency(prefs: SharedPreferences): Boolean {
        val today = LocalDate.now()
        val prev = EmergencyState(
            savedDay = prefs.getString(KEY_EMERG_DAY, null),
            left = prefs.getInt(KEY_EMERG_LEFT, FocusPolicyEngine.EMERGENCY_DAILY)
        )
        val (next, granted) = FocusPolicyEngine.consumeEmergency(prev, today)
        prefs.edit()
            .putString(KEY_EMERG_DAY, next.savedDay)
            .putInt(KEY_EMERG_LEFT, next.left)
            .commit()
        return granted
    }

    fun strictBypass(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_STRICT, false)

    fun setStrictBypass(prefs: SharedPreferences, strict: Boolean) {
        prefs.edit().putBoolean(KEY_STRICT, strict).commit()
    }

    // ---- Clock tamper guard ----

    fun isLockdown(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_LOCKDOWN, false)

    fun lockdownSinceMs(prefs: SharedPreferences): Long? =
        if (prefs.contains(KEY_LOCKDOWN_SINCE)) prefs.getLong(KEY_LOCKDOWN_SINCE, 0L) else null

    fun manualClearCooldownRemainingMs(prefs: SharedPreferences, nowWall: Long = System.currentTimeMillis()): Long =
        FocusPolicyEngine.manualClearCooldownRemainingMs(lockdownSinceMs(prefs), nowWall)

    fun checkClockTamper(
        prefs: SharedPreferences,
        nowWall: Long = System.currentTimeMillis(),
        nowUptime: Long = SystemClock.elapsedRealtime()
    ): Boolean {
        val prev = ClockTamperState(
            anchorWall = if (prefs.contains(KEY_ANCH_WALL)) prefs.getLong(KEY_ANCH_WALL, 0L) else null,
            anchorUptime = if (prefs.contains(KEY_ANCH_UPTIME)) prefs.getLong(KEY_ANCH_UPTIME, 0L) else null,
            lockdown = prefs.getBoolean(KEY_LOCKDOWN, false),
            lockdownSinceMs = lockdownSinceMs(prefs)
        )
        val next = FocusPolicyEngine.evaluateClockTamper(prev, nowWall, nowUptime)
        if (next != prev) {
            val editor = prefs.edit().putBoolean(KEY_LOCKDOWN, next.lockdown)
            if (next.anchorWall != null) editor.putLong(KEY_ANCH_WALL, next.anchorWall) else editor.remove(KEY_ANCH_WALL)
            if (next.anchorUptime != null) editor.putLong(KEY_ANCH_UPTIME, next.anchorUptime) else editor.remove(KEY_ANCH_UPTIME)
            if (next.lockdownSinceMs != null) editor.putLong(KEY_LOCKDOWN_SINCE, next.lockdownSinceMs) else editor.remove(KEY_LOCKDOWN_SINCE)
            if (next.lockdown != prev.lockdown) {
                editor.commit()
                if (next.lockdown) Log.w(TAG, "clock tamper detected: wall=$nowWall")
                else Log.i(TAG, "clock back in sync; lockdown cleared")
            } else {
                editor.apply()
            }
        }
        return next.lockdown
    }

    fun clearLockdown(prefs: SharedPreferences, force: Boolean = false): Boolean {
        if (!force && manualClearCooldownRemainingMs(prefs) > 0L) return false
        prefs.edit()
            .putBoolean(KEY_LOCKDOWN, false)
            .remove(KEY_LOCKDOWN_SINCE)
            .remove(KEY_ANCH_WALL)
            .remove(KEY_ANCH_UPTIME)
            .commit()
        return true
    }

    // ---- Launcher state ----

    fun pinnedApps(prefs: SharedPreferences): List<String>? {
        val raw = prefs.getString(KEY_PINNED, null) ?: return null
        return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun setPinnedApps(prefs: SharedPreferences, packages: List<String>) {
        prefs.edit().putString(KEY_PINNED, packages.distinct().joinToString(",")).apply()
    }

    fun hiddenApps(prefs: SharedPreferences): Set<String> =
        prefs.getStringSet(KEY_HIDDEN, emptySet())?.toSet() ?: emptySet()

    fun setHidden(prefs: SharedPreferences, pkg: String, hidden: Boolean) {
        val next = hiddenApps(prefs).toMutableSet()
        if (hidden) next.add(pkg) else next.remove(pkg)
        prefs.edit().putStringSet(KEY_HIDDEN, next).apply()
    }

    fun customLabel(prefs: SharedPreferences, pkg: String): String? =
        prefs.getString(KEY_RENAME_PREFIX + pkg, null)?.takeIf { it.isNotBlank() }

    fun setCustomLabel(prefs: SharedPreferences, pkg: String, label: String?) {
        val trimmed = label?.trim().orEmpty()
        if (trimmed.isEmpty()) prefs.edit().remove(KEY_RENAME_PREFIX + pkg).apply()
        else prefs.edit().putString(KEY_RENAME_PREFIX + pkg, trimmed).apply()
    }

    fun folderFor(prefs: SharedPreferences, pkg: String): String? =
        prefs.getString(KEY_FOLDER_PREFIX + pkg, null)?.takeIf { it.isNotBlank() }

    fun setFolderFor(prefs: SharedPreferences, pkg: String, folder: String?) {
        val trimmed = folder?.trim().orEmpty()
        if (trimmed.isEmpty()) prefs.edit().remove(KEY_FOLDER_PREFIX + pkg).apply()
        else prefs.edit().putString(KEY_FOLDER_PREFIX + pkg, trimmed).apply()
    }

    fun allFolders(prefs: SharedPreferences): List<String> =
        prefs.all.entries
            .filter { it.key.startsWith(KEY_FOLDER_PREFIX) }
            .mapNotNull { (it.value as? String)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .distinct()
            .sortedBy { it.lowercase() }

    fun textAlign(prefs: SharedPreferences): TextAlignMode =
        TextAlignMode.fromCode(prefs.getString(KEY_ALIGN, null))

    fun setTextAlign(prefs: SharedPreferences, mode: TextAlignMode) {
        prefs.edit().putString(KEY_ALIGN, mode.code).apply()
    }

    fun textSize(prefs: SharedPreferences): TextSizeMode =
        TextSizeMode.fromCode(prefs.getString(KEY_TEXT_SIZE, null))

    fun setTextSize(prefs: SharedPreferences, mode: TextSizeMode) {
        prefs.edit().putString(KEY_TEXT_SIZE, mode.code).apply()
    }

    fun oledBlack(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_OLED, false)

    fun setOledBlack(prefs: SharedPreferences, oled: Boolean) {
        prefs.edit().putBoolean(KEY_OLED, oled).apply()
    }

    fun swipeLeftApp(prefs: SharedPreferences): String? =
        prefs.getString(KEY_SWIPE_LEFT, null)?.takeIf { it.isNotBlank() }

    fun setSwipeLeftApp(prefs: SharedPreferences, pkg: String?) {
        if (pkg.isNullOrBlank()) prefs.edit().remove(KEY_SWIPE_LEFT).apply()
        else prefs.edit().putString(KEY_SWIPE_LEFT, pkg).apply()
    }

    fun swipeRightApp(prefs: SharedPreferences): String? =
        prefs.getString(KEY_SWIPE_RIGHT, null)?.takeIf { it.isNotBlank() }

    fun setSwipeRightApp(prefs: SharedPreferences, pkg: String?) {
        if (pkg.isNullOrBlank()) prefs.edit().remove(KEY_SWIPE_RIGHT).apply()
        else prefs.edit().putString(KEY_SWIPE_RIGHT, pkg).apply()
    }

    fun autoOpenSearch(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_AUTO_OPEN_SEARCH, true)

    fun setAutoOpenSearch(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_OPEN_SEARCH, enabled).apply()
    }

    fun showUsageOnHome(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_SHOW_USAGE_HOME, true)

    fun setShowUsageOnHome(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_USAGE_HOME, enabled).apply()
    }

    /** Daily cappuccino wallpapers are on by default; OLED black takes precedence. */
    fun wallpaperEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_WALLPAPER, true)

    fun setWallpaperEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WALLPAPER, enabled).apply()
    }

    /** Null means follow the daily rotation; a non-null index pins one image. */
    fun wallpaperOverride(prefs: SharedPreferences): Int? =
        if (prefs.contains(KEY_WALLPAPER_INDEX)) {
            prefs.getInt(KEY_WALLPAPER_INDEX, -1).takeIf { it in 0 until WallpaperPolicy.COUNT }
        } else null

    fun setWallpaperOverride(prefs: SharedPreferences, index: Int?) {
        val editor = prefs.edit()
        if (index == null) editor.remove(KEY_WALLPAPER_INDEX)
        else editor.putInt(KEY_WALLPAPER_INDEX, index.coerceIn(0, WallpaperPolicy.COUNT - 1))
        editor.apply()
    }

    fun wallpaperIndex(prefs: SharedPreferences, day: LocalDate = LocalDate.now()): Int =
        WallpaperPolicy.effectiveIndex(wallpaperOverride(prefs), day)

    /** Temporarily lets Chrome reopen after an Incognito kick so its tab can be closed. */
    fun allowChromeRecovery(prefs: SharedPreferences, untilMs: Long) {
        prefs.edit().putLong(KEY_CHROME_RECOVERY_UNTIL, untilMs).apply()
    }

    fun chromeRecoveryActive(prefs: SharedPreferences, nowMs: Long = System.currentTimeMillis()): Boolean =
        prefs.getLong(KEY_CHROME_RECOVERY_UNTIL, 0L) > nowMs

    fun lockWallpaperEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_LOCK_WALLPAPER, true)

    fun setLockWallpaperEnabled(prefs: SharedPreferences, enabled: Boolean) {
        val editor = prefs.edit().putBoolean(KEY_LOCK_WALLPAPER, enabled)
        if (enabled) editor.remove(KEY_LOCK_WALLPAPER_APPLIED)
        editor.apply()
    }

    /** True when this image has not yet been pushed to the system lock screen. */
    fun shouldApplyLockWallpaper(prefs: SharedPreferences, file: String): Boolean =
        prefs.getString(KEY_LOCK_WALLPAPER_APPLIED, null) != file

    fun markLockWallpaperApplied(prefs: SharedPreferences, file: String) {
        prefs.edit().putString(KEY_LOCK_WALLPAPER_APPLIED, file).commit()
    }

    /** Olauncher-style double-tap Home to turn off the screen (default on). */
    fun doubleTapLock(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_DOUBLE_TAP_LOCK, true)

    fun setDoubleTapLock(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DOUBLE_TAP_LOCK, enabled).apply()
    }

    fun boldFont(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_BOLD_FONT, false)

    fun setBoldFont(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BOLD_FONT, enabled).apply()
    }

    fun showDate(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_SHOW_DATE, true)

    fun setShowDate(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_DATE, enabled).apply()
    }

    private fun keyWin(pkg: String) = "win_$pkg"
    private fun keyLimit(pkg: String) = "limit_$pkg"
}
