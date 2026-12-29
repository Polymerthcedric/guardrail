package dev.fidelco.guardrail

import android.accessibilityservice.AccessibilityService
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import dev.fidelco.guardrail.core.AccessDecision
import dev.fidelco.guardrail.core.BlockReason
import dev.fidelco.guardrail.core.FocusPolicyEngine
import java.time.LocalTime
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class GuardrailAccessibilityService : AccessibilityService() {

    private val prefs by lazy { getSharedPreferences(Blocked.PREFS_NAME, MODE_PRIVATE) }
    private var recoveryPackages = emptySet<String>()
    private var settingsPackages = emptySet<String>()
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Blocked.KEY_RESTRICTED_APPS || key == Blocked.KEY_LOCKDOWN) {
            updateEventPackageFilter()
            refreshBackgroundStateAsync(force = true)
            if (key == Blocked.KEY_LOCKDOWN) {
                dismissOverlay()
                foregroundPackage?.let { pkg ->
                    limitHandler.removeCallbacks(limitCheck)
                    if (shouldGateNow(pkg, Blocked.isLockdown(prefs))) {
                        val reason = blockReason(pkg)
                        if (reason != null) {
                            showOverlay(pkg, reason)
                            limitHandler.postDelayed(limitCheck, LIMIT_RECHECK_MS)
                        } else {
                            clearForegroundGate()
                        }
                    } else {
                        clearForegroundGate()
                    }
                }
            }
        }
    }
    private var overlay: BlockOverlay? = null
    private var lastIncognitoBlock = 0L
    private var lastIncognitoScan = 0L
    private var lastSettingsDeepScan = 0L
    private var foregroundPackage: String? = null
    private var overlayTarget: String? = null
    private var overlayReason: String? = null

    private val limitHandler = Handler(Looper.getMainLooper())
    private val usageExecutor = Executors.newSingleThreadExecutor()
    private val backgroundRefreshQueued = AtomicBoolean(false)
    @Volatile
    private var usageSnapshot: Map<String, Long> = emptyMap()
    @Volatile
    private var launchablePackages: Set<String> = emptySet()
    @Volatile
    private var defaultImePkg: String? = null
    @Volatile
    private var lastBackgroundRefreshMs = 0L

    private val isServiceUsable: Boolean get() = instance === this

    private val limitCheck = object : Runnable {
        override fun run() {
            if (!isServiceUsable) return
            val pkg = foregroundPackage ?: return
            try {
                refreshBackgroundStateAsync()
                if (!shouldGateNow(pkg, Blocked.isLockdown(prefs))) {
                    dismissOverlay()
                    return
                }
                val reason = blockReason(pkg)
                if (reason != null) showOverlay(pkg, reason) else dismissOverlay()
                limitHandler.postDelayed(this, LIMIT_RECHECK_MS)
            } catch (e: Exception) {
                Log.w(TAG, "limit check failed: ${e.message}")
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        updateEventPackageFilter()
        refreshBackgroundStateAsync(force = true)
        Log.i(TAG, "connected")
    }

    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        limitHandler.removeCallbacks(limitCheck)
        dismissOverlay()
        foregroundPackage = null
        usageExecutor.shutdownNow()
        if (instance === this) instance = null
        Log.i(TAG, "destroyed")
        super.onDestroy()
    }

    private fun updateEventPackageFilter() {
        recoveryPackages = AppCatalog.protectedPackages(this)
        settingsPackages = AppCatalog.settingsPackages(this)
        val info = serviceInfo ?: return
        val filter = packagesToObserve(
            Blocked.restrictedApps(prefs),
            recoveryPackages,
            BROWSERS,
            lockdownActive = Blocked.isLockdown(prefs)
        )
        info.packageNames = filter?.toTypedArray()
        setServiceInfo(info)
    }

    /**
     * Refreshes today's usage, launchable packages, and default IME off the main
     * thread. PackageManager queries and Settings.Secure reads never run on the
     * Accessibility event path. Coalesces overlapping requests.
     */
    private fun refreshBackgroundStateAsync(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastBackgroundRefreshMs < BACKGROUND_REFRESH_INTERVAL_MS) return
        if (!backgroundRefreshQueued.compareAndSet(false, true)) return
        try {
            usageExecutor.execute {
                try {
                    if (!isServiceUsable) return@execute
                    val currentPrefs = getSharedPreferences(Blocked.PREFS_NAME, MODE_PRIVATE)
                    launchablePackages = AppCatalog.drawerApps(this).map { it.packageName }.toSet() +
                        Blocked.restrictedApps(currentPrefs)
                    defaultImePkg = Settings.Secure.getString(
                        contentResolver,
                        Settings.Secure.DEFAULT_INPUT_METHOD
                    )?.substringBefore('/')
                    usageSnapshot = if (Usage.hasAccess(this)) Usage.todayPerApp(this) else emptyMap()
                    lastBackgroundRefreshMs = System.currentTimeMillis()
                } catch (e: Exception) {
                    Log.w(TAG, "background state refresh failed: ${e.message}")
                } finally {
                    backgroundRefreshQueued.set(false)
                }
            }
        } catch (e: Exception) {
            backgroundRefreshQueued.set(false)
            Log.w(TAG, "background state refresh submit failed: ${e.message}")
        }
    }

    /**
     * Single gate predicate for events, periodic checks, and [blockReason].
     * SystemUI, framework dialogs, IMEs, and permission/VPN/installer dialogs
     * are never gated; during lockdown every real launchable app is gated.
     */
    private fun shouldGateNow(pkg: String, lockdownActive: Boolean): Boolean {
        if (ServicePolicy.isNonAppSystemWindow(pkg, defaultImePkg)) return false
        if (pkg == CHROME_PACKAGE && Blocked.chromeRecoveryActive(prefs)) return false
        val restricted = Blocked.restrictedApps(prefs)
        if (!lockdownActive) return shouldGatePackage(pkg, restricted, false, recoveryPackages)
        if (pkg in recoveryPackages) return false
        return pkg in restricted || pkg in launchablePackages
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return
        if (Log.isLoggable(TAG, Log.VERBOSE)) {
            Log.v(TAG, "evt pkg=${event.packageName} cls=${event.className} text=${event.text}")
        }

        val wasLockdown = Blocked.isLockdown(prefs)
        val nowLockdown = Blocked.checkClockTamper(prefs)
        if (wasLockdown != nowLockdown) updateEventPackageFilter()

        val pkg = event.packageName?.toString() ?: return
        if (pkg in settingsPackages && isGuardrailAppInfo(event)) {
            Log.w(TAG, "app info opened on guardrail \u2014 kicking home")
            performGlobalAction(GLOBAL_ACTION_HOME)
            return
        }
        if (pkg == packageName) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                clearForegroundGate()
            }
            return
        }
        // Status bar, keyguard, keyboards, and consent/installer dialogs never
        // change foreground tracking or dismiss an active gate.
        if (ServicePolicy.isNonAppSystemWindow(pkg, defaultImePkg)) return
        if (pkg == CHROME_PACKAGE) {
            val marker = incognitoMarker()
            if (marker != null) {
                blockIncognito(pkg, marker)
                return
            }
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (!shouldGateNow(pkg, nowLockdown)) {
                clearForegroundGate()
                return
            }
            foregroundPackage = pkg
            limitHandler.removeCallbacks(limitCheck)
            refreshBackgroundStateAsync()
            limitHandler.postDelayed(limitCheck, LIMIT_RECHECK_MS)
        } else if (pkg != foregroundPackage) return

        val reason = blockReason(pkg)
        if (reason == null || !shouldGateNow(pkg, nowLockdown)) {
            dismissOverlay()
            return
        }
        Log.i(TAG, "gate $pkg reason=$reason")
        showOverlay(pkg, reason)
    }

    private fun isGuardrailAppInfo(event: AccessibilityEvent): Boolean {
        val eventTexts = ArrayList<String>()
        event.text.forEach { eventTexts.add(it.toString()) }
        event.contentDescription?.toString()?.let { eventTexts.add(it) }
        val cls = event.className?.toString()
        if (ServicePolicy.shouldProtectSettingsScreen(cls, eventTexts, emptyList(), appLabel, packageName)) {
            return true
        }
        // Deep window walk only for likely App Info classes, and rate-limited so
        // scrolling through Settings cannot stall the Accessibility thread.
        val lowerCls = cls?.lowercase().orEmpty()
        val looksLikeAppDetails = lowerCls.contains("subsettings") ||
            lowerCls.contains("installedappdetails") ||
            lowerCls.contains("appinfo") ||
            lowerCls.contains("applicationdetails")
        if (!looksLikeAppDetails) return false
        val now = System.currentTimeMillis()
        if (now - lastSettingsDeepScan < SETTINGS_DEEP_SCAN_MS) return false
        lastSettingsDeepScan = now
        val root = rootInActiveWindow ?: return false
        try {
            val rootPkg = root.packageName?.toString()
            if (rootPkg != null && rootPkg !in settingsPackages) return false
            val rootTexts = ArrayList<String>()
            collectTexts(root, 0, rootTexts)
            return ServicePolicy.shouldProtectSettingsScreen(cls, eventTexts, rootTexts, appLabel, packageName)
        } finally {
            recycleCompat(root)
        }
    }

    private fun collectTexts(node: AccessibilityNodeInfo, depth: Int, out: MutableList<String>) {
        if (depth > 16 || out.size > 120) return
        if (node.isVisibleToUser) {
            node.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
            node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                collectTexts(child, depth + 1, out)
            } finally {
                recycleCompat(child)
            }
        }
    }

    private fun incognitoMarker(): String? {
        val now = System.currentTimeMillis()
        if (now - lastIncognitoScan < 250) return null
        lastIncognitoScan = now
        val root = rootInActiveWindow ?: return null
        try {
            val debug = debugIncognito()
            if (root.packageName?.toString() != CHROME_PACKAGE) {
                if (debug) Log.w(TAG, "incognito debug: rootInActiveWindow is ${root.packageName}, not Chrome")
                return null
            }
            val candidates: MutableList<String>? = if (debug) ArrayList() else null
            val strong = findIncognito(root, 0, candidates)
            if (debug) {
                Log.i(
                    TAG,
                    "incognito debug scan: rootPkg=${root.packageName} cls=${root.className} candidates=${candidates?.size} strong=$strong"
                )
                if (!candidates.isNullOrEmpty()) Log.i(TAG, "incognito candidates: $candidates")
                return null
            }
            return strong
        } finally {
            recycleCompat(root)
        }
    }

    private fun findIncognito(node: AccessibilityNodeInfo, depth: Int, candidates: MutableList<String>?): String? {
        if (depth > 40) return null
        if (node.isVisibleToUser) {
            val id = node.viewIdResourceName
            val desc = node.contentDescription?.toString()
            val text = node.text?.toString()
            val mentions = id?.contains("incognito", true) == true ||
                desc?.contains("incognito", true) == true ||
                text?.contains("incognito", true) == true
            if (mentions) {
                // contentDescription is logged for on-device debugging only;
                // ServicePolicy never uses it as a positive signal.
                candidates?.add("id=$id desc=$desc text=$text")
                val match = ServicePolicy.isIncognitoSignal(id, text)
                if (match.matched) return match.marker
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                findIncognito(child, depth + 1, candidates)?.let { return it }
            } finally {
                recycleCompat(child)
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun recycleCompat(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            runCatching { node.recycle() }
        }
    }

    private fun debugIncognito(): Boolean =
        try {
            Settings.Global.getInt(contentResolver, "guardrail_debug", 0) == 1
        } catch (_: Exception) {
            false
        }

    /**
     * Incognito is a transient Home kick with a Toast, never a persistent
     * overlay: an accessibility overlay left over Home would stay stuck until
     * the user touched or scrolled the launcher.
     */
    private fun blockIncognito(pkg: String, marker: String) {
        val now = System.currentTimeMillis()
        if (now - lastIncognitoBlock < INCOGNITO_KICK_COOLDOWN_MS) return
        // Let Chrome reopen so the user can close the Incognito tab or switch
        // to a normal tab. HomeActivity uses the same short recovery window.
        if (Blocked.chromeRecoveryActive(prefs, now)) return
        lastIncognitoBlock = now
        Blocked.allowChromeRecovery(prefs, now + INCOGNITO_REOPEN_GRACE_MS)
        foregroundPackage = null
        limitHandler.removeCallbacks(limitCheck)
        dismissOverlay()
        Log.i(TAG, "incognito detected in $pkg ($marker) \u2014 kicking home")
        performGlobalAction(GLOBAL_ACTION_HOME)
        limitHandler.post {
            Toast.makeText(this, R.string.incognito_blocked_toast, Toast.LENGTH_SHORT).show()
        }
    }

    private val appLabel: String by lazy {
        try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
        } catch (_: Exception) {
            "guardrail"
        }
    }

    private fun blockReason(pkg: String): String? {
        if (!shouldGateNow(pkg, Blocked.isLockdown(prefs))) return null
        val limit = Blocked.limitMinutes(pkg, prefs)
        val hasUsage = Usage.hasAccess(this)
        val used = if (limit > 0 && hasUsage) usageSnapshot[pkg] ?: 0L else 0L
        val decision = FocusPolicyEngine.evaluate(
            packageName = pkg,
            restrictedApps = Blocked.restrictedApps(prefs),
            recoveryPackages = recoveryPackages,
            windows = Blocked.windowsFor(pkg, prefs),
            dailyLimitMinutes = limit,
            usedTodayMs = used,
            hasUsageAccess = hasUsage,
            lockdownActive = Blocked.isLockdown(prefs),
            strictMode = Blocked.strictBypass(prefs),
            bypassActive = bypassed(pkg),
            mindfulDelaySeconds = 0,
            now = LocalTime.now(),
            includeMindfulDelay = false
        )
        return (decision as? AccessDecision.Block)?.reason?.code
    }

    private fun clearForegroundGate() {
        foregroundPackage = null
        limitHandler.removeCallbacks(limitCheck)
        dismissOverlay()
    }

    override fun onInterrupt() {}

    private fun bypassed(pkg: String): Boolean =
        !Blocked.isLockdown(prefs) && !Blocked.strictBypass(prefs) &&
            prefs.getLong(BYPASS_PREFIX + pkg, 0L) > System.currentTimeMillis()

    fun grantBypass(pkg: String) {
        prefs.edit().putLong(BYPASS_PREFIX + pkg, System.currentTimeMillis() + Blocked.EMERGENCY_GRACE_MS).commit()
        Log.i(TAG, "bypass granted for $pkg")
    }

    private fun showOverlay(pkg: String, reason: String) {
        try {
            overlayTarget = pkg
            overlayReason = reason
            (overlay ?: BlockOverlay(this).also { overlay = it }).show(pkg, reason)
        } catch (e: Exception) {
            Log.w(TAG, "overlay failed: ${e.message}")
        }
    }

    private fun dismissOverlay() {
        overlayReason = null
        overlayTarget = null
        overlay?.dismiss()
    }

    companion object {
        private const val TAG = "Guardrail"
        const val BYPASS_PREFIX = "bypass_"
        val REASON_WINDOW = BlockReason.WINDOW.code
        val REASON_LIMIT = BlockReason.LIMIT.code
        val REASON_LOCKDOWN = BlockReason.LOCKDOWN.code
        val REASON_INCOGNITO = BlockReason.INCOGNITO.code
        val REASON_USAGE_ACCESS = BlockReason.USAGE_ACCESS.code
        private const val LIMIT_RECHECK_MS = 5_000L
        private const val BACKGROUND_REFRESH_INTERVAL_MS = 60_000L
        private const val INCOGNITO_KICK_COOLDOWN_MS = 2_500L
        private const val INCOGNITO_REOPEN_GRACE_MS = 30_000L
        private const val SETTINGS_DEEP_SCAN_MS = 300L
        private const val CHROME_PACKAGE = "com.android.chrome"
        private val BROWSERS = setOf(CHROME_PACKAGE)
        @Volatile
        var instance: GuardrailAccessibilityService? = null
            private set
    }
}
