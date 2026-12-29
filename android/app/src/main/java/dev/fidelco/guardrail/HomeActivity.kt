package dev.fidelco.guardrail

import android.animation.ValueAnimator
import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.app.WallpaperManager
import android.app.admin.DevicePolicyManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.AlarmClock
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.WindowCompat
import dev.fidelco.guardrail.core.AccessDecision
import dev.fidelco.guardrail.core.BlockReason
import dev.fidelco.guardrail.core.CatalogApp
import dev.fidelco.guardrail.core.FocusPolicyEngine
import dev.fidelco.guardrail.core.HomeEntry
import dev.fidelco.guardrail.core.LauncherCatalog
import dev.fidelco.guardrail.core.TextAlignMode
import dev.fidelco.guardrail.core.UsageAggregator
import dev.fidelco.guardrail.core.WallpaperPolicy
import java.time.LocalTime
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Free Olauncher-style minimalist home launcher integrated directly with
 * Guardrail's focus policy engine. Intercepts launches before startActivity()
 * so scheduling and mindful delays work even without Accessibility enabled.
 */
class HomeActivity : Activity() {

    private val prefs by lazy { getSharedPreferences(Blocked.PREFS_NAME, MODE_PRIVATE) }
    private val ui by lazy { Ui(this) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var rootFrame: FrameLayout
    private lateinit var wallpaperView: ImageView
    private lateinit var wallpaperScrim: View
    private var loadedWallpaperKey: String? = null
    private var wallpaperLoadSeq = 0
    private lateinit var homeView: LinearLayout
    private lateinit var clockView: TextClock
    private lateinit var dateView: TextClock
    private lateinit var glanceView: TextView
    private lateinit var favoritesBox: LinearLayout
    private lateinit var bottomBar: LinearLayout

    private lateinit var drawerOverlay: LinearLayout
    private lateinit var drawerSearch: EditText
    private lateinit var drawerList: LinearLayout
    private lateinit var hiddenToggle: TextView
    private var showHiddenInDrawer = false
    private var isResumedForAutoOpen = false
    private var pausedUnderKeyguard = false
    private var settingSearchText = false

    private val autoOpenRunnable = Runnable {
        if (isFinishing || isDestroyed || !isResumedForAutoOpen) return@Runnable
        if (drawerOverlay.visibility != View.VISIBLE) return@Runnable
        if (!Blocked.autoOpenSearch(prefs)) return@Runnable
        val query = drawerSearch.text?.toString()?.trim().orEmpty()
        if (query.isEmpty()) return@Runnable
        val matches = LauncherCatalog.buildDrawerApps(catalogApps, query, showHiddenInDrawer)
        if (matches.size == 1) {
            val match = matches.first()
            hideDrawer()
            launchWithGuard(match.packageName)
        }
    }

    private var gateOverlayView: View? = null
    private var cancelGateTimers: (() -> Unit)? = null

    private var catalogApps: List<CatalogApp> = emptyList()
    private var usageMap: Map<String, Long> = emptyMap()
    private var lastLoadedAt = 0L

    private lateinit var gestureDetector: GestureDetector
    private var launcherApps: LauncherApps? = null
    private val appsCallback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String?, user: UserHandle?) { refreshAsync() }
        override fun onPackageAdded(packageName: String?, user: UserHandle?) { refreshAsync() }
        override fun onPackageChanged(packageName: String?, user: UserHandle?) { refreshAsync() }
        override fun onPackagesAvailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) { refreshAsync() }
        override fun onPackagesUnavailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) { refreshAsync() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        gestureDetector = GestureDetector(this, HomeGestureListener())
        buildUi()
        setContentView(rootFrame)
        launcherApps = getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
        launcherApps?.registerCallback(appsCallback, mainHandler)
        refreshAsync()
    }

    override fun onDestroy() {
        cancelPendingAutoOpen()
        cancelGateTimers?.invoke()
        launcherApps?.unregisterCallback(appsCallback)
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        val keyguardLocked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        val justUnlocked = pausedUnderKeyguard && !keyguardLocked
        pausedUnderKeyguard = keyguardLocked
        isResumedForAutoOpen = true
        applyTheme()
        if (justUnlocked) animateClockAfterUnlock()
        Blocked.checkClockTamper(prefs)
        refreshAsync()
    }

    override fun onPause() {
        pausedUnderKeyguard = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        isResumedForAutoOpen = false
        cancelPendingAutoOpen()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        // Pressing Home returns cleanly to the calm home screen.
        dismissGateOverlay()
        hideDrawer()
        refreshAsync()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            gateOverlayView != null -> dismissGateOverlay()
            drawerOverlay.visibility == View.VISIBLE -> hideDrawer()
            else -> { /* Stay on Home — launchers never finish on Back. */ }
        }
    }

    private fun bgColor(): Int = if (Blocked.oledBlack(prefs)) Color.BLACK else Ui.C.BG

    private fun drawerBackgroundColor(): Int =
        if (Blocked.oledBlack(prefs) || !Blocked.wallpaperEnabled(prefs)) bgColor()
        else Color.argb(0x78, 15, 16, 19)

    /** A single native view animation on unlock; no timer or background work. */
    private fun animateClockAfterUnlock() {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        clockView.animate().cancel()
        dateView.animate().cancel()
        clockView.apply {
            alpha = 0f
            scaleX = 0.96f
            scaleY = 0.96f
            translationY = ui.dp(10).toFloat()
            animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(360L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }
        dateView.apply {
            alpha = 0f
            translationY = ui.dp(6).toFloat()
            animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(65L)
                .setDuration(280L)
                .setInterpolator(DecelerateInterpolator(1.4f))
                .start()
        }
    }

    private fun applyTheme() {
        val oled = Blocked.oledBlack(prefs)
        val bg = if (oled) Color.BLACK else Ui.C.BG
        val showWallpaper = !oled && Blocked.wallpaperEnabled(prefs)
        rootFrame.setBackgroundColor(bg)
        homeView.setBackgroundColor(if (showWallpaper) Color.TRANSPARENT else bg)
        drawerOverlay.setBackgroundColor(drawerBackgroundColor())
        gateOverlayView?.setBackgroundColor(bg)
        WindowCompat.setDecorFitsSystemWindows(window, !showWallpaper)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = !showWallpaper
            window.isNavigationBarContrastEnforced = !showWallpaper
        }
        window.statusBarColor = if (showWallpaper) Color.TRANSPARENT else bg
        window.navigationBarColor = if (showWallpaper) Color.TRANSPARENT else bg
        wallpaperView.visibility = if (showWallpaper) View.VISIBLE else View.GONE
        wallpaperScrim.visibility = if (showWallpaper) View.VISIBLE else View.GONE
        if (showWallpaper) {
            val file = WallpaperPolicy.fileName(Blocked.wallpaperIndex(prefs))
            val key = "$file:${resources.displayMetrics.widthPixels}x${resources.displayMetrics.heightPixels}"
            if (loadedWallpaperKey == key) {
                (wallpaperView.drawable as? BitmapDrawable)?.bitmap?.let { syncLockWallpaper(it, file) }
            } else loadDailyWallpaper()
        } else loadedWallpaperKey = null
    }

    /** Loads the bundled daily cappuccino image off the main thread; OLED wins. */
    private fun loadDailyWallpaper() {
        val file = WallpaperPolicy.fileName(Blocked.wallpaperIndex(prefs))
        val key = "$file:${resources.displayMetrics.widthPixels}x${resources.displayMetrics.heightPixels}"
        if (loadedWallpaperKey == key) return
        loadedWallpaperKey = key
        val seq = ++wallpaperLoadSeq
        executor.execute {
            val bitmap = try {
                assets.open("wallpapers/$file").use { BitmapFactory.decodeStream(it) }
            } catch (e: Exception) {
                android.util.Log.w("Guardrail", "wallpaper unavailable: $file", e)
                null
            }
            if (bitmap != null) syncLockWallpaper(bitmap, file)
            mainHandler.post {
                if (isFinishing || isDestroyed || seq != wallpaperLoadSeq) {
                    bitmap?.recycle()
                    return@post
                }
                wallpaperView.setImageBitmap(bitmap)
                wallpaperView.visibility = if (bitmap != null) View.VISIBLE else View.GONE
                wallpaperScrim.visibility = if (bitmap != null) View.VISIBLE else View.GONE
                if (bitmap == null) homeView.setBackgroundColor(bgColor())
            }
        }
    }

    private fun buildUi() {
        rootFrame = FrameLayout(this).apply { setBackgroundColor(bgColor()) }
        wallpaperView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        rootFrame.addView(wallpaperView, matchParent())
        wallpaperScrim = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xB30F1013.toInt(), 0x990F1013.toInt(), 0xCC0F1013.toInt())
            )
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        rootFrame.addView(wallpaperScrim, matchParent())

        // --- Home surface ---
        homeView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(28), ui.dp(56), ui.dp(28), ui.dp(28))
            isClickable = true
            setOnTouchListener { _, ev -> gestureDetector.onTouchEvent(ev) }
        }

        clockView = TextClock(this).apply {
            format12Hour = "h:mm"
            format24Hour = "HH:mm"
            textSize = 58f
            setTextColor(Ui.C.TEXT)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            fontFeatureSettings = "'tnum'"
            letterSpacing = 0.025f
            includeFontPadding = false
            setOnClickListener { openAlarms() }
        }
        dateView = TextClock(this).apply {
            format12Hour = "EEE, d MMM"
            format24Hour = "EEE, d MMM"
            textSize = 15f
            setTextColor(Ui.C.DIM)
            letterSpacing = 0.025f
            setOnClickListener { openCalendar() }
        }
        glanceView = ui.mono("", 12f, Ui.C.FAINT).apply {
            setPadding(0, ui.dp(8), 0, 0)
            setOnClickListener { openSettings() }
        }

        val headerBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(clockView)
            addView(dateView)
            addView(glanceView)
        }
        homeView.addView(headerBox)

        favoritesBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            setPadding(0, ui.dp(20), 0, ui.dp(20))
        }
        homeView.addView(favoritesBox)

        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@HomeActivity).apply {
                text = "\u2191 All apps"
                setTextColor(Ui.C.FAINT)
                textSize = 13f
                setPadding(0, ui.dp(10), ui.dp(16), ui.dp(10))
                setOnClickListener { showDrawer() }
            })
            addView(View(this@HomeActivity), LinearLayout.LayoutParams(0, 1, 1f))
            addView(TextView(this@HomeActivity).apply {
                text = "Guardrail"
                setTextColor(Ui.C.DIM)
                textSize = 13f
                setPadding(ui.dp(16), ui.dp(10), 0, ui.dp(10))
                setOnClickListener { openSettings() }
            })
        }
        homeView.addView(bottomBar)
        rootFrame.addView(homeView, matchParent())

        // --- App drawer overlay ---
        drawerOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(drawerBackgroundColor())
            setPadding(ui.dp(24), ui.dp(44), ui.dp(24), ui.dp(20))
            visibility = View.GONE
            isClickable = true
        }

        val drawerHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        drawerSearch = EditText(this).apply {
            hint = "Search apps\u2026"
            setHintTextColor(Ui.C.FAINT)
            setTextColor(Ui.C.TEXT)
            textSize = 18f
            background = ui.shape(Ui.C.SURFACE, ui.dp(12), Ui.C.BORDER)
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val query = s?.toString().orEmpty()
                    renderDrawer(query)
                    cancelPendingAutoOpen()
                    if (!settingSearchText &&
                        Blocked.autoOpenSearch(prefs) &&
                        drawerOverlay.visibility == View.VISIBLE &&
                        isResumedForAutoOpen &&
                        drawerSearch.hasFocus() &&
                        query.trim().isNotEmpty() &&
                        LauncherCatalog.buildDrawerApps(catalogApps, query, showHiddenInDrawer).size == 1
                    ) {
                        scheduleAutoOpen()
                    }
                }
            })
            setOnEditorActionListener { _, actionId, event ->
                when {
                    actionId == EditorInfo.IME_ACTION_GO -> launchTopDrawerMatch()
                    actionId == EditorInfo.IME_NULL -> {
                        val e = event
                        when {
                            e == null -> launchTopDrawerMatch()
                            (e.keyCode == KeyEvent.KEYCODE_ENTER || e.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                                e.action == KeyEvent.ACTION_DOWN -> true // consume; launch once on UP
                            (e.keyCode == KeyEvent.KEYCODE_ENTER || e.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                                e.action == KeyEvent.ACTION_UP -> launchTopDrawerMatch()
                            else -> false
                        }
                    }
                    else -> false
                }
            }
        }
        hiddenToggle = TextView(this).apply {
            textSize = 12.5f
            setPadding(ui.dp(12), ui.dp(10), ui.dp(4), ui.dp(10))
            setOnClickListener {
                showHiddenInDrawer = !showHiddenInDrawer
                updateHiddenToggle()
                renderDrawer(drawerSearch.text?.toString().orEmpty())
            }
        }
        updateHiddenToggle()
        drawerHeader.addView(drawerSearch)
        drawerHeader.addView(hiddenToggle)
        drawerOverlay.addView(drawerHeader)

        drawerList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, ui.dp(14), 0, ui.dp(24))
        }
        drawerOverlay.addView(
            ScrollView(this).apply {
                isFillViewport = true
                addView(drawerList)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = ui.dp(8)
            }
        )
        drawerOverlay.addView(ui.ghost("Back to home") { hideDrawer() })
        rootFrame.addView(drawerOverlay, matchParent())
    }

    private fun refreshAsync() {
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastLoadedAt < 250L && catalogApps.isNotEmpty()) {
            renderHome()
            if (drawerOverlay.visibility == View.VISIBLE) renderDrawer(drawerSearch.text?.toString().orEmpty())
            return
        }
        lastLoadedAt = nowMs
        executor.execute {
            val installed = AppCatalog.drawerApps(this)
            val restricted = Blocked.restrictedApps(prefs)
            Blocked.initializeRestrictedApps(
                prefs,
                AppCatalog.launchableApps(this).mapTo(mutableSetOf()) { it.packageName }
            )
            val usage = if (Usage.hasAccess(this)) Usage.todayPerApp(this) else emptyMap()
            val recovery = AppCatalog.protectedPackages(this)
            val hidden = Blocked.hiddenApps(prefs)
            val pinned = Blocked.pinnedApps(prefs)
            val lockdown = Blocked.isLockdown(prefs)
            val strict = Blocked.strictBypass(prefs)
            val hasUsage = Usage.hasAccess(this)
            val nowTime = LocalTime.now()

            val built = installed.map { app ->
                val isRestricted = app.packageName in restricted
                val windows = Blocked.windowsFor(app.packageName, prefs)
                val limit = Blocked.limitMinutes(app.packageName, prefs)
                val used = usage[app.packageName] ?: 0L
                val isHidden = app.packageName in hidden
                val decision = FocusPolicyEngine.evaluate(
                    packageName = app.packageName,
                    restrictedApps = restricted,
                    recoveryPackages = recovery,
                    windows = windows,
                    dailyLimitMinutes = limit,
                    usedTodayMs = used,
                    hasUsageAccess = hasUsage,
                    lockdownActive = lockdown,
                    strictMode = strict,
                    bypassActive = isBypassed(app.packageName),
                    mindfulDelaySeconds = 0,
                    now = nowTime,
                    includeMindfulDelay = false
                )
                val blockReason = (decision as? AccessDecision.Block)?.reason
                CatalogApp(
                    packageName = app.packageName,
                    label = app.label,
                    customLabel = Blocked.customLabel(prefs, app.packageName),
                    isPinned = pinned?.contains(app.packageName) == true,
                    isHidden = isHidden,
                    folderName = Blocked.folderFor(prefs, app.packageName),
                    isRestricted = isRestricted,
                    isBlockedNow = blockReason != null,
                    usageTodayMs = used,
                    dailyLimitMinutes = limit,
                    statusBadge = LauncherCatalog.formatBadge(
                        isBlockedNow = blockReason != null,
                        blockReason = blockReason,
                        usageTodayMs = used,
                        dailyLimitMinutes = limit,
                        isHidden = isHidden
                    )
                )
            }

            if (pinned == null && built.isNotEmpty()) {
                Blocked.setPinnedApps(prefs, LauncherCatalog.defaultPinned(built))
            }

            mainHandler.post {
                if (isDestroyed) return@post
                usageMap = usage
                catalogApps = built
                renderHome()
                if (drawerOverlay.visibility == View.VISIBLE) {
                    renderDrawer(drawerSearch.text?.toString().orEmpty())
                }
            }
        }
    }

    private fun renderHome() {
        val align = Blocked.textAlign(prefs)
        val sizeMode = Blocked.textSize(prefs)
        val gravityH = when (align) {
            TextAlignMode.LEFT -> Gravity.START
            TextAlignMode.CENTER -> Gravity.CENTER_HORIZONTAL
            TextAlignMode.RIGHT -> Gravity.END
        }

        (clockView.parent as? LinearLayout)?.gravity = gravityH
        clockView.gravity = gravityH
        dateView.gravity = gravityH
        dateView.visibility = if (Blocked.showDate(prefs)) View.VISIBLE else View.GONE
        glanceView.gravity = gravityH
        favoritesBox.gravity = Gravity.CENTER_VERTICAL or gravityH

        val lockdown = Blocked.isLockdown(prefs)
        val restrictedCount = catalogApps.count { it.isBlockedNow }
        val totalMs = usageMap.values.sum()
        val showUsage = Blocked.showUsageOnHome(prefs) && Usage.hasAccess(this)
        val glanceParts = mutableListOf<String>()
        if (lockdown) {
            glanceParts.add("LOCKDOWN ACTIVE")
            glanceView.setTextColor(Ui.C.DANGER)
        } else if (restrictedCount > 0) {
            glanceParts.add("$restrictedCount paused")
            glanceView.setTextColor(Ui.C.ACCENT)
        } else {
            glanceParts.add("Calm")
            glanceView.setTextColor(Ui.C.FAINT)
        }
        if (showUsage) glanceParts.add("${UsageAggregator.formatDuration(totalMs)} today")
        if (DnsVpnService.isActive(this)) glanceParts.add("DNS on")
        glanceView.text = glanceParts.joinToString(" \u00b7 ")

        favoritesBox.removeAllViews()
        val pinned = Blocked.pinnedApps(prefs).orEmpty()
        val entries = LauncherCatalog.buildHomeEntries(catalogApps, pinned)
        if (entries.isEmpty()) {
            favoritesBox.addView(ui.body("Tap \u2191 All apps to launch or long-press any app to pin it here.", 14f, Ui.C.FAINT))
            return
        }

        for (entry in entries) {
            when (entry) {
                is HomeEntry.Folder -> {
                    val lockedCount = entry.apps.count { it.isBlockedNow }
                    val meta = if (lockedCount > 0) "${entry.apps.size} \u00b7 $lockedCount paused" else "${entry.apps.size}"
                    favoritesBox.addView(homeRow(
                        label = "\u25B8 ${entry.name}",
                        meta = meta,
                        sizeSp = sizeMode.sp,
                        dimmed = false,
                        gravityH = gravityH,
                        onClick = { showFolderDialog(entry) },
                        onLongClick = { showFolderMenu(entry) }
                    ))
                }
                is HomeEntry.App -> {
                    val app = entry.app
                    val meta = when {
                        app.isBlockedNow -> app.statusBadge
                        showUsage && app.usageTodayMs >= 60_000L -> app.statusBadge
                        app.dailyLimitMinutes > 0 -> app.statusBadge
                        else -> null
                    }
                    favoritesBox.addView(homeRow(
                        label = app.displayLabel,
                        meta = meta,
                        sizeSp = sizeMode.sp,
                        dimmed = app.isBlockedNow,
                        gravityH = gravityH,
                        onClick = { launchWithGuard(app.packageName) },
                        onLongClick = { showAppMenu(app) }
                    ))
                }
            }
        }
    }

    private fun homeRow(
        label: String,
        meta: String?,
        sizeSp: Float,
        dimmed: Boolean,
        gravityH: Int,
        onClick: () -> Unit,
        onLongClick: () -> Unit
    ): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or gravityH
        setPadding(0, ui.dp(10), 0, ui.dp(10))
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        setOnLongClickListener { onLongClick(); true }

        addView(TextView(this@HomeActivity).apply {
            text = label
            textSize = sizeSp
            setTextColor(if (dimmed) Ui.C.FAINT else Ui.C.TEXT)
            typeface = Typeface.create(
                "sans-serif",
                if (Blocked.boldFont(prefs)) Typeface.BOLD else Typeface.NORMAL
            )
        })
        if (!meta.isNullOrBlank()) {
            addView(ui.mono(meta, 11.5f, if (dimmed) Ui.C.DANGER else Ui.C.FAINT).apply {
                setPadding(ui.dp(10), ui.dp(2), 0, 0)
            })
        }
    }

    private fun showDrawer() {
        cancelPendingAutoOpen()
        homeView.visibility = View.INVISIBLE
        drawerOverlay.visibility = View.VISIBLE
        settingSearchText = true
        drawerSearch.setText("")
        settingSearchText = false
        updateHiddenToggle()
        renderDrawer("")
        drawerSearch.requestFocus()
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(drawerSearch, InputMethodManager.SHOW_IMPLICIT)
        } catch (_: Exception) {
        }
    }

    private fun hideDrawer() {
        cancelPendingAutoOpen()
        drawerOverlay.visibility = View.GONE
        homeView.visibility = View.VISIBLE
        drawerSearch.clearFocus()
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(drawerSearch.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    private fun updateHiddenToggle() {
        hiddenToggle.text = if (showHiddenInDrawer) "Hidden: on" else "Hidden: off"
        hiddenToggle.setTextColor(if (showHiddenInDrawer) Ui.C.ACCENT else Ui.C.FAINT)
    }

    private fun scheduleAutoOpen() {
        mainHandler.removeCallbacks(autoOpenRunnable)
        mainHandler.postDelayed(autoOpenRunnable, AUTO_OPEN_DEBOUNCE_MS)
    }

    private fun cancelPendingAutoOpen() {
        mainHandler.removeCallbacks(autoOpenRunnable)
    }

    private fun launchTopDrawerMatch(): Boolean {
        val query = drawerSearch.text?.toString().orEmpty()
        if (query.trim().isEmpty()) return false
        val match = LauncherCatalog.buildDrawerApps(catalogApps, query, showHiddenInDrawer).firstOrNull()
            ?: return false
        cancelPendingAutoOpen()
        hideDrawer()
        launchWithGuard(match.packageName)
        return true
    }

    private fun renderDrawer(query: String) {
        drawerList.removeAllViews()
        val items = LauncherCatalog.buildDrawerApps(catalogApps, query, showHiddenInDrawer)
        if (items.isEmpty()) {
            drawerList.addView(ui.body("No apps found", 14f, Ui.C.FAINT).apply {
                setPadding(ui.dp(4), ui.dp(24), ui.dp(4), 0)
            })
            return
        }
        val sizeSp = Blocked.textSize(prefs).sp - 2f
        for (app in items) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ui.dp(4), ui.dp(12), ui.dp(4), ui.dp(12))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    hideDrawer()
                    launchWithGuard(app.packageName)
                }
                setOnLongClickListener {
                    showAppMenu(app)
                    true
                }
                addView(TextView(this@HomeActivity).apply {
                    text = app.displayLabel
                    textSize = sizeSp
                    setTextColor(if (app.isBlockedNow || app.isHidden) Ui.C.FAINT else Ui.C.TEXT)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (!app.statusBadge.isNullOrBlank()) {
                    addView(ui.mono(app.statusBadge, 11.5f, if (app.isBlockedNow) Ui.C.DANGER else Ui.C.FAINT))
                }
            }
            drawerList.addView(row)
        }
    }

    private fun showFolderDialog(folder: HomeEntry.Folder) {
        val labels = folder.apps.map { app ->
            if (app.statusBadge != null) "${app.displayLabel}  (${app.statusBadge})" else app.displayLabel
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(folder.name)
            .setItems(labels) { _, which ->
                launchWithGuard(folder.apps[which].packageName)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showFolderMenu(folder: HomeEntry.Folder) {
        val options = arrayOf("Open folder", "Dissolve folder")
        AlertDialog.Builder(this)
            .setTitle(folder.name)
            .setItems(options) { _, which ->
                if (which == 0) showFolderDialog(folder)
                else {
                    folder.apps.forEach { Blocked.setFolderFor(prefs, it.packageName, null) }
                    refreshAsync()
                }
            }
            .show()
    }

    private fun showAppMenu(app: CatalogApp) {
        val pinned = Blocked.pinnedApps(prefs).orEmpty()
        val isPinned = app.packageName in pinned
        val isRestricted = app.packageName in Blocked.restrictedApps(prefs)
        val actions = mutableListOf<Pair<String, () -> Unit>>()

        actions.add((if (isPinned) "Unpin from Home" else "Pin to Home") to {
            val current = Blocked.pinnedApps(prefs).orEmpty()
            if (app.packageName in current) {
                Blocked.setPinnedApps(prefs, current - app.packageName)
                refreshAsync()
            } else if (current.size >= LauncherCatalog.MAX_PINNED) {
                Toast.makeText(
                    this,
                    "Home is full (8 max) — unpin an app or use folders first",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Blocked.setPinnedApps(prefs, current + app.packageName)
                refreshAsync()
            }
        })

        if (isPinned) {
            actions.add("Move earlier" to { movePinned(app.packageName, -1) })
            actions.add("Move later" to { movePinned(app.packageName, 1) })
        }

        actions.add(
            (if (app.folderName.isNullOrBlank()) "Move to folder" else "Change / remove folder (${app.folderName})") to {
                showFolderPicker(app)
            }
        )
        actions.add("Rename" to { showRenameDialog(app) })
        actions.add((if (app.isHidden) "Unhide from drawer" else "Hide from drawer") to {
            Blocked.setHidden(prefs, app.packageName, !app.isHidden)
            refreshAsync()
        })
        actions.add((if (isRestricted) "Unrestrict focus rule" else "Restrict with focus rule") to {
            if (app.packageName in AppCatalog.protectedPackages(this)) {
                Toast.makeText(this, "System recovery apps stay available", Toast.LENGTH_SHORT).show()
            } else {
                val next = Blocked.restrictedApps(prefs).toMutableSet()
                if (isRestricted) next.remove(app.packageName) else next.add(app.packageName)
                Blocked.setRestrictedApps(prefs, next)
                FocusScheduler.schedule(this)
                refreshAsync()
            }
        })
        actions.add("App info" to { openAppInfo(app.packageName) })
        actions.add("Uninstall" to { requestUninstall(app.packageName) })

        AlertDialog.Builder(this)
            .setTitle(app.displayLabel)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second.invoke()
            }
            .show()
    }

    private fun movePinned(pkg: String, delta: Int) {
        val current = Blocked.pinnedApps(prefs).orEmpty().toMutableList()
        val index = current.indexOf(pkg)
        if (index < 0) return
        val target = (index + delta).coerceIn(0, current.lastIndex)
        if (target == index) return
        current.removeAt(index)
        current.add(target, pkg)
        Blocked.setPinnedApps(prefs, current)
        refreshAsync()
    }

    private fun showRenameDialog(app: CatalogApp) {
        val input = EditText(this).apply {
            setText(app.customLabel ?: app.label)
            isSingleLine = true
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Rename ${app.label}")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val value = input.text?.toString()?.trim().orEmpty()
                Blocked.setCustomLabel(prefs, app.packageName, if (value == app.label) null else value)
                refreshAsync()
            }
            .setNeutralButton("Reset") { _, _ ->
                Blocked.setCustomLabel(prefs, app.packageName, null)
                refreshAsync()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showFolderPicker(app: CatalogApp) {
        val existing = Blocked.allFolders(prefs)
        val options = existing + listOf("+ New folder", "Remove from folder")
        AlertDialog.Builder(this)
            .setTitle("Folder for ${app.displayLabel}")
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    existing.size -> {
                        val input = EditText(this).apply {
                            hint = "e.g. Work, Finance, Social"
                            isSingleLine = true
                        }
                        AlertDialog.Builder(this)
                            .setTitle("New folder")
                            .setView(input)
                            .setPositiveButton("Create") { _, _ ->
                                val name = input.text?.toString()?.trim().orEmpty()
                                if (name.isNotEmpty()) {
                                    Blocked.setFolderFor(prefs, app.packageName, name)
                                    refreshAsync()
                                }
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    existing.size + 1 -> {
                        Blocked.setFolderFor(prefs, app.packageName, null)
                        refreshAsync()
                    }
                    else -> {
                        Blocked.setFolderFor(prefs, app.packageName, existing[which])
                        refreshAsync()
                    }
                }
            }
            .show()
    }

    private fun showHomeMenu() {
        val items = mutableListOf("Guardrail settings", "Appearance & gestures")
        if (!AppCatalog.isDefaultLauncher(this)) items.add("Set as default launcher")
        items.add(if (showHiddenInDrawer) "Hide hidden apps in drawer" else "Show hidden apps in drawer")
        items.add("Next daily wallpaper")
        if (Blocked.wallpaperOverride(prefs) != null) items.add("Resume daily wallpaper rotation")
        AlertDialog.Builder(this)
            .setTitle("Home")
            .setItems(items.toTypedArray()) { _, which ->
                when (val choice = items[which]) {
                    "Guardrail settings" -> openSettings()
                    "Appearance & gestures" -> openSettings(openAppearance = true)
                    "Set as default launcher" -> requestDefaultLauncher()
                    "Show hidden apps in drawer", "Hide hidden apps in drawer" -> {
                        showHiddenInDrawer = !showHiddenInDrawer
                        updateHiddenToggle()
                        renderDrawer(drawerSearch.text?.toString().orEmpty())
                        Toast.makeText(
                            this,
                            if (showHiddenInDrawer) "Hidden apps visible in drawer" else "Hidden apps hidden",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    "Next daily wallpaper" -> {
                        val next = WallpaperPolicy.nextIndex(Blocked.wallpaperIndex(prefs))
                        Blocked.setWallpaperEnabled(prefs, true)
                        Blocked.setWallpaperOverride(prefs, next)
                        loadedWallpaperKey = null
                        applyTheme()
                        Toast.makeText(this, "${WallpaperPolicy.label(next)} pinned", Toast.LENGTH_SHORT).show()
                    }
                    "Resume daily wallpaper rotation" -> {
                        Blocked.setWallpaperOverride(prefs, null)
                        loadedWallpaperKey = null
                        applyTheme()
                        Toast.makeText(this, "Daily wallpaper rotation resumed", Toast.LENGTH_SHORT).show()
                    }
                    else -> Unit
                }
            }
            .show()
    }

    private fun launchWithGuard(pkg: String) {
        if (pkg == "com.android.chrome" && Blocked.chromeRecoveryActive(prefs)) {
            startAppNow(pkg)
            return
        }
        Blocked.checkClockTamper(prefs)
        val restricted = Blocked.restrictedApps(prefs)
        val recovery = AppCatalog.protectedPackages(this)
        val windows = Blocked.windowsFor(pkg, prefs)
        val limit = Blocked.limitMinutes(pkg, prefs)
        val hasUsage = Usage.hasAccess(this)
        val used = if (hasUsage) usageMap[pkg] ?: Usage.todayFor(this, pkg) else 0L
        val lockdown = Blocked.isLockdown(prefs)
        val strict = Blocked.strictBypass(prefs)
        val delaySec = Blocked.mindfulDelaySeconds(pkg, prefs)

        val decision = FocusPolicyEngine.evaluate(
            packageName = pkg,
            restrictedApps = restricted,
            recoveryPackages = recovery,
            windows = windows,
            dailyLimitMinutes = limit,
            usedTodayMs = used,
            hasUsageAccess = hasUsage,
            lockdownActive = lockdown,
            strictMode = strict,
            bypassActive = isBypassed(pkg),
            mindfulDelaySeconds = delaySec,
            now = LocalTime.now(),
            includeMindfulDelay = true
        )

        when (decision) {
            AccessDecision.Allow -> startAppNow(pkg)
            is AccessDecision.MindfulDelay -> {
                val label = catalogApps.firstOrNull { it.packageName == pkg }?.displayLabel ?: pkg
                val usageText = if (hasUsage && used >= 60_000L) UsageAggregator.formatDuration(used) else null
                val (view, cancel) = BlockScreen.createMindfulDelay(
                    ctx = this,
                    appLabel = label,
                    appIcon = appIcon(pkg),
                    seconds = decision.seconds,
                    usageSummary = usageText,
                    onCancel = { dismissGateOverlay() },
                    onProceed = {
                        dismissGateOverlay()
                        startAppNow(pkg)
                    }
                )
                showGateOverlay(view, cancel)
            }
            is AccessDecision.Block -> {
                val view = BlockScreen.create(
                    ctx = this,
                    appIcon = appIcon(pkg),
                    reason = decision.reason.code,
                    windowDescription = Blocked.describeWindow(pkg, prefs),
                    lockdown = lockdown,
                    strict = strict,
                    left = Blocked.emergenciesLeft(prefs),
                    isPreview = false,
                    onHome = { dismissGateOverlay() },
                    onOpen = {
                        if (Blocked.useEmergency(prefs)) {
                            grantBypass(pkg)
                            dismissGateOverlay()
                            startAppNow(pkg)
                            mainHandler.postDelayed({ refreshAsync() }, 2000L)
                        } else {
                            Toast.makeText(this, "No emergency unlocks left today", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
                showGateOverlay(view, null)
            }
        }
    }

    private fun showGateOverlay(view: View, onCancel: (() -> Unit)?) {
        dismissGateOverlay()
        view.setBackgroundColor(bgColor())
        gateOverlayView = view
        cancelGateTimers = onCancel
        rootFrame.addView(view, matchParent())
    }

    private fun dismissGateOverlay() {
        cancelGateTimers?.invoke()
        cancelGateTimers = null
        gateOverlayView?.let { rootFrame.removeView(it) }
        gateOverlayView = null
    }

    private fun startAppNow(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) {
            Toast.makeText(this, "Cannot launch $pkg", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(this, "Failed to open app: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun isBypassed(pkg: String): Boolean =
        !Blocked.isLockdown(prefs) && !Blocked.strictBypass(prefs) &&
            prefs.getLong(GuardrailAccessibilityService.BYPASS_PREFIX + pkg, 0L) > System.currentTimeMillis()

    private fun grantBypass(pkg: String) {
        prefs.edit().putLong(
            GuardrailAccessibilityService.BYPASS_PREFIX + pkg,
            System.currentTimeMillis() + Blocked.EMERGENCY_GRACE_MS
        ).commit()
    }

    private fun openSettings(openAppearance: Boolean = false) {
        startActivity(Intent(this, MainActivity::class.java).apply {
            if (openAppearance) putExtra(MainActivity.EXTRA_OPEN_APPEARANCE, true)
        })
    }

    private fun openAlarms() {
        try {
            startActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(this, "No clock app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openCalendar() {
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("content://com.android.calendar/time/${System.currentTimeMillis()}")
        )
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No calendar app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openAppInfo(pkg: String) {
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.parse("package:$pkg"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
        }
    }

    private fun requestUninstall(pkg: String) {
        try {
            startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")))
        } catch (_: Exception) {
        }
    }

    @Suppress("PrivateApi")
    private fun expandNotifications() {
        // On Android 15+ (API 35) hidden-API enforcement can silently no-op expandNotificationsPanel,
        // so prefer the accessibility global action there when the gate service is connected.
        if (Build.VERSION.SDK_INT >= 35 && openNotificationsViaAccessibility()) return
        var expanded = false
        try {
            val statusBarService = getSystemService("statusbar")
            if (statusBarService != null) {
                val statusBarManager = Class.forName("android.app.StatusBarManager")
                statusBarManager.getMethod("expandNotificationsPanel").invoke(statusBarService)
                expanded = true
            }
        } catch (_: Exception) {
            expanded = false
        }
        if (expanded) return
        if (openNotificationsViaAccessibility()) return
        Toast.makeText(this, "Swipe down from status bar for notifications", Toast.LENGTH_SHORT).show()
    }

    /** Pushes the same daily image to the system lock screen once per image. */
    private fun syncLockWallpaper(bitmap: android.graphics.Bitmap, file: String) {
        if (!Blocked.lockWallpaperEnabled(prefs) || !Blocked.shouldApplyLockWallpaper(prefs, file)) return
        try {
            val wm = getSystemService(Context.WALLPAPER_SERVICE) as? WallpaperManager ?: return
            wm.setBitmap(bitmap, null, true, WallpaperManager.FLAG_LOCK)
            Blocked.markLockWallpaperApplied(prefs, file)
        } catch (e: Exception) {
            android.util.Log.w("Guardrail", "lock wallpaper update unavailable", e)
        }
    }

    /** Double-tap Home to sleep: Device Owner first, else Guardrail Accessibility. */
    private fun lockScreen(): Boolean {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        if (dpm != null && dpm.isDeviceOwnerApp(packageName)) {
            try {
                dpm.lockNow()
                return true
            } catch (_: SecurityException) {
                // Fall through to the accessibility action.
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val service = GuardrailAccessibilityService.instance
            if (service != null) {
                try {
                    if (service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)) return true
                } catch (_: Exception) {
                    // Service may be tearing down; show the guidance toast below.
                }
            }
        }
        Toast.makeText(
            this,
            "Enable Guardrail Accessibility for double-tap to lock",
            Toast.LENGTH_SHORT
        ).show()
        return false
    }

    private fun openNotificationsViaAccessibility(): Boolean {
        val service = GuardrailAccessibilityService.instance ?: return false
        return try {
            service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
        } catch (_: Exception) {
            false
        }
    }

    private fun requestDefaultLauncher() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), REQ_ROLE_HOME)
                return
            }
        }
        try {
            val fake = ComponentName(this, FakeHomeActivity::class.java)
            packageManager.setComponentEnabledSetting(
                fake,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            packageManager.setComponentEnabledSetting(
                fake,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        }
    }

    private fun appIcon(pkg: String): Drawable = try {
        packageManager.getApplicationIcon(pkg)
    } catch (_: PackageManager.NameNotFoundException) {
        packageManager.defaultActivityIcon
    }

    private fun matchParent() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )

    private inner class HomeGestureListener : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (!Blocked.doubleTapLock(prefs)) return false
            if (drawerOverlay.visibility == View.VISIBLE || gateOverlayView != null) return false
            return lockScreen()
        }

        override fun onLongPress(e: MotionEvent) {
            if (drawerOverlay.visibility == View.VISIBLE || gateOverlayView != null) return
            showHomeMenu()
        }

        override fun onFling(
            e1: MotionEvent?,
            e2: MotionEvent,
            velocityX: Float,
            velocityY: Float
        ): Boolean {
            if (e1 == null) return false
            val dx = e2.x - e1.x
            val dy = e2.y - e1.y
            val threshold = ui.dp(60)
            if (abs(dy) > abs(dx) && abs(dy) > threshold) {
                if (dy < 0) showDrawer() else expandNotifications()
                return true
            }
            if (abs(dx) > threshold) {
                val target = if (dx < 0) {
                    Blocked.swipeLeftApp(prefs) ?: AppCatalog.cameraPackage(this@HomeActivity)
                } else {
                    Blocked.swipeRightApp(prefs) ?: AppCatalog.dialerPackage(this@HomeActivity)
                }
                if (target != null) launchWithGuard(target)
                return true
            }
            return false
        }
    }

    companion object {
        private const val REQ_ROLE_HOME = 1001
        private const val AUTO_OPEN_DEBOUNCE_MS = 600L
    }
}
