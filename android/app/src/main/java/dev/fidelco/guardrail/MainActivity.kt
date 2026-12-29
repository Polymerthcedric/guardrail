package dev.fidelco.guardrail

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.app.admin.DevicePolicyManager
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.NumberPicker
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SearchView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.fidelco.guardrail.core.FocusMode
import dev.fidelco.guardrail.core.FocusModes
import dev.fidelco.guardrail.core.FocusPolicyEngine
import dev.fidelco.guardrail.core.FocusPreset
import dev.fidelco.guardrail.core.TextAlignMode
import dev.fidelco.guardrail.core.TextSizeMode
import dev.fidelco.guardrail.core.TimeWindow
import dev.fidelco.guardrail.core.WallpaperPolicy
import java.time.LocalTime
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private val prefs by lazy { getSharedPreferences(Blocked.PREFS_NAME, MODE_PRIVATE) }
    private val ui by lazy { Ui(this) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var focusDot: View
    private lateinit var focusState: TextView
    private lateinit var focusMeta: TextView
    private lateinit var launcherCell: Cell
    private lateinit var gateCell: Cell
    private lateinit var vpnCell: Cell
    private lateinit var ownerCell: Cell

    private lateinit var launcherStatusSub: TextView
    private lateinit var dnsSwitch: Switch
    private lateinit var dnsScheduleSwitch: Switch
    private var updatingDnsSwitch = false

    private lateinit var noticeContainer: LinearLayout
    private lateinit var strictSwitch: Switch
    private lateinit var strictCard: View
    private lateinit var strictSub: TextView
    private var updatingStrictSwitch = false
    private lateinit var gateSetupTitle: TextView
    private lateinit var gateSetupSub: TextView
    private lateinit var notificationSetupTitle: TextView
    private lateinit var notificationSetupSub: TextView
    private var perAppMap: Map<String, Long> = emptyMap()
    private lateinit var screenTimeBox: LinearLayout
    private lateinit var scheduleBox: LinearLayout

    private val lockdownTicker = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            if (!Blocked.isLockdown(prefs)) return
            Blocked.checkClockTamper(prefs)
            if (!Blocked.isLockdown(prefs)) {
                refresh()
                FocusScheduler.schedule(this@MainActivity)
                return
            }
            rebuildNoticeCard(lockdown = true)
            focusMeta.text = LOCKDOWN_META_TEXT
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private class Cell(val dot: View, val value: TextView)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Blocked.initializeRestrictedApps(
            prefs,
            AppCatalog.launchableApps(this).mapTo(mutableSetOf()) { it.packageName }
        )
        window.statusBarColor = Ui.C.BG
        window.navigationBarColor = Ui.C.BG

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(48))
            layoutParams = LinearLayout.LayoutParams(ui.contentWidth(), ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        // Header
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(this@MainActivity).apply {
                setImageDrawable(iconOfSelf())
                clipToOutline = true
                background = ui.shape(Ui.C.SURFACE2, ui.dp(11), Ui.C.BORDER)
                setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
                layoutParams = LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)).apply { marginEnd = ui.dp(12) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(ui.heading("Guardrail", 20f))
                addView(ui.body("Minimalist launcher \u00b7 focus windows \u00b7 DNS", 12.5f).apply {
                    setPadding(0, ui.dp(2), 0, 0)
                })
            })
        })

        // Hero focus status
        val focusCard = ui.card()
        focusCard.addView(ui.eyebrow("Status"))
        focusDot = ui.dot(Ui.C.FAINT, 10)
        focusState = ui.heading("", 21f)
        focusCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(focusDot, LinearLayout.LayoutParams(ui.dp(10), ui.dp(10)).apply { marginEnd = ui.dp(10) })
            addView(focusState)
        }, lpTop(ui.dp(12)))
        focusMeta = ui.mono("", 12.5f, Ui.C.DIM)
        focusCard.addView(focusMeta, lpTop(ui.dp(6)))
        column.addView(focusCard, topMargin(ui.dp(22)))

        // Capability strip
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        launcherCell = statusCell(statusRow, "Home", first = true)
        gateCell = statusCell(statusRow, "Gate", first = false)
        vpnCell = statusCell(statusRow, "DNS", first = false)
        ownerCell = statusCell(statusRow, "Owner", first = false)
        column.addView(ui.card().apply {
            setPadding(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(2))
            addView(statusRow)
        }, topMargin(ui.dp(12)))

        // Lockdown notice container (rebuilt dynamically for cooldown countdown)
        noticeContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(noticeContainer, topMargin(ui.dp(12)))

        // Minimalist Launcher card
        column.addView(ui.eyebrow("Minimalist launcher"), topMargin(ui.dp(24)))
        val launcherCard = ui.card().apply { setPadding(0, 0, 0, 0) }
        launcherStatusSub = ui.body("", 12.5f).apply { setPadding(0, ui.dp(2), 0, 0) }
        launcherCard.addView(ui.row().apply {
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(ui.heading("Set as default home launcher", 15f))
                addView(launcherStatusSub)
            })
            addView(ui.chevron())
            setOnClickListener { requestDefaultLauncher() }
        })
        launcherCard.addView(ui.hairline())
        launcherCard.addView(navRow(null, "Open minimalist home", "Text-only apps, folders, drawer & mindful delay") {
            startActivity(Intent(this, HomeActivity::class.java))
        })
        launcherCard.addView(ui.hairline())
        launcherCard.addView(navRow(null, "Appearance & gestures", "Alignment, font size, OLED black, swipes, mindful delay") {
            showAppearanceDialog()
        })
        column.addView(launcherCard, topMargin(ui.dp(11)))

        // DNS filter card
        dnsSwitch = toggle()
        dnsSwitch.setOnCheckedChangeListener { _, checked ->
            if (updatingDnsSwitch) return@setOnCheckedChangeListener
            if (checked) startDns() else stopDns()
        }
        dnsScheduleSwitch = toggle()
        dnsScheduleSwitch.setOnCheckedChangeListener { _, checked ->
            if (updatingDnsSwitch) return@setOnCheckedChangeListener
            Blocked.setDnsFollowSchedule(prefs, checked)
            FocusScheduler.schedule(this)
            Toast.makeText(
                this,
                if (checked) "DNS filters only during active focus windows or lockdown, while DNS filter is on"
                else "DNS filters continuously while DNS filter is on",
                Toast.LENGTH_LONG
            ).show()
        }
        column.addView(ui.eyebrow("DNS filter"), topMargin(ui.dp(24)))
        column.addView(ui.card().apply {
            setPadding(0, 0, 0, 0)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14))
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(ui.heading("Enable DNS filter", 15f))
                    addView(ui.body("Blocks listed domains locally via split-tunnel VPN.", 12.5f).apply {
                        setPadding(0, ui.dp(2), 0, 0)
                    })
                })
                addView(dnsSwitch)
            })
            addView(ui.hairline())
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(ui.heading("Follow focus schedule", 14.5f))
                    addView(ui.body("Filter during focus windows or lockdown while DNS filter is on", 12.5f).apply {
                        setPadding(0, ui.dp(2), 0, 0)
                    })
                })
                addView(dnsScheduleSwitch)
            })
            addView(ui.hairline())
            addView(navRow(null, "Edit blocked domains", "Customize domains blocked by Guardrail DNS") {
                showDomainEditor()
            })
        }, topMargin(ui.dp(11)))

        // Screen time
        column.addView(ui.eyebrow("Screen time"), topMargin(ui.dp(26)))
        screenTimeBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(screenTimeBox, topMargin(ui.dp(11)))

        // Timetable
        column.addView(ui.eyebrow("Timetable"), topMargin(ui.dp(26)))
        scheduleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(scheduleBox, topMargin(ui.dp(11)))

        // Protection setup
        column.addView(ui.eyebrow("Protection setup"), topMargin(ui.dp(26)))
        val setupCard = ui.card().apply { setPadding(0, 0, 0, 0) }
        setupCard.addView(gateAccessRow())
        setupCard.addView(ui.hairline())
        setupCard.addView(notificationAccessRow())
        setupCard.addView(ui.hairline())
        setupCard.addView(navRow("03", "Optional device-owner lock", "Advanced hardening; uninstall lock & time lock") { hardMode() })
        setupCard.addView(ui.hairline())
        setupCard.addView(navRow("04", "Focus modes", "Built-in & custom schedules for chosen apps") { showFocusModes() })
        setupCard.addView(ui.hairline())
        setupCard.addView(navRow("05", "Focus preview", "Read-only preview (uses no emergency unlocks)") {
            startActivity(
                Intent(this, BlockedAppActivity::class.java)
                    .putExtra(BlockedAppActivity.EXTRA_PKG, "com.google.android.youtube")
                    .putExtra(BlockedAppActivity.EXTRA_PREVIEW, true)
            )
        })
        column.addView(setupCard, topMargin(ui.dp(11)))
        column.addView(ui.body(
            "Android 8.0+ (API 26). Launcher mode blocks scheduled apps without Accessibility. " +
                "Accessibility adds hard gating for Recents, notifications & Incognito.",
            12.5f
        ), topMargin(ui.dp(9)))

        // Strict mode — always visible so enforcement never hides behind Device Owner status.
        strictSwitch = toggle()
        strictSwitch.setOnCheckedChangeListener { _, checked ->
            if (updatingStrictSwitch) return@setOnCheckedChangeListener
            Blocked.setStrictBypass(prefs, checked)
            FocusScheduler.schedule(this)
            refresh()
        }
        strictSub = ui.body("", 12.5f).apply {
            setPadding(0, ui.dp(2), 0, 0)
        }
        strictCard = ui.card().apply {
            visibility = View.VISIBLE
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(ui.heading("Strict mode", 15f))
                    addView(strictSub)
                })
                addView(strictSwitch)
            })
        }
        column.addView(strictCard, topMargin(ui.dp(12)))

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Ui.C.BG)
            isFillViewport = true
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_HORIZONTAL
                addView(column)
            }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })

        if (intent?.getBooleanExtra(EXTRA_OPEN_APPEARANCE, false) == true) {
            mainHandler.post { showAppearanceDialog() }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_OPEN_APPEARANCE, false) == true) {
            mainHandler.post {
                if (!isFinishing && !isDestroyed) showAppearanceDialog()
            }
        }
    }

    override fun onPause() {
        mainHandler.removeCallbacks(lockdownTicker)
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(lockdownTicker)
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        FocusScheduler.schedule(this)
        startLockdownTicker()
    }

    private fun startLockdownTicker() {
        mainHandler.removeCallbacks(lockdownTicker)
        if (Blocked.isLockdown(prefs)) {
            mainHandler.postDelayed(lockdownTicker, 1000L)
        }
    }

    private fun refresh() {
        Blocked.checkClockTamper(prefs)
        val lockdown = Blocked.isLockdown(prefs)
        val now = LocalTime.now()
        val restrictedApps = Blocked.restrictedApps(prefs)
        val activeApps = restrictedApps.filter { Blocked.windowActive(it, prefs, now) }
        val isLauncher = AppCatalog.isDefaultLauncher(this)
        val gateEnabled = FocusScheduler.gateActive(this)
        val enforced = isLauncher || gateEnabled

        when {
            lockdown -> {
                focusState.text = getString(R.string.focus_lockdown)
                focusState.setTextColor(Ui.C.DANGER)
                focusMeta.text = LOCKDOWN_META_TEXT
                focusDot.background = ui.circle(Ui.C.DANGER)
            }
            activeApps.isNotEmpty() && enforced -> {
                focusState.text = getString(R.string.focus_active)
                focusState.setTextColor(Ui.C.ACCENT)
                focusMeta.text = resources.getQuantityString(
                    R.plurals.restricted_apps_active,
                    activeApps.size,
                    activeApps.size
                )
                focusDot.background = ui.circle(Ui.C.ACCENT)
            }
            activeApps.isNotEmpty() -> {
                focusState.text = getString(R.string.focus_not_enforced)
                focusState.setTextColor(Ui.C.DIM)
                focusMeta.text = getString(R.string.focus_not_enforced_meta)
                focusDot.background = ui.circle(Ui.C.FAINT)
            }
            else -> {
                focusState.text = getString(R.string.focus_inactive)
                focusState.setTextColor(Ui.C.TEXT)
                focusMeta.text = getString(R.string.focus_schedules_below)
                focusDot.background = ui.circle(Ui.C.FAINT)
            }
        }

        setCell(launcherCell, isLauncher)
        setCell(gateCell, gateEnabled)
        setCell(vpnCell, DnsVpnService.isActive(this))
        setCell(ownerCell, ownerEnabled())

        launcherStatusSub.text = if (isLauncher) {
            "Active as your default home screen"
        } else {
            "Replace your home screen with a calm, distraction-free list"
        }

        gateSetupTitle.text = getString(if (gateEnabled) R.string.gate_enabled else R.string.gate_enable)
        gateSetupSub.text = getString(if (gateEnabled) R.string.gate_enabled_summary else R.string.gate_disabled_summary)

        val notificationsEnabled = notificationsEnabled()
        notificationSetupTitle.text = getString(
            if (notificationsEnabled) R.string.notifications_enabled else R.string.notifications_enable
        )
        notificationSetupSub.text = getString(
            if (notificationsEnabled) R.string.notifications_enabled_summary else R.string.notifications_disabled_summary
        )

        updatingDnsSwitch = true
        dnsSwitch.isChecked = DnsVpnService.isActive(this)
        dnsScheduleSwitch.isChecked = Blocked.dnsFollowSchedule(prefs)
        updatingDnsSwitch = false

        rebuildNoticeCard(lockdown)

        // Always show strict mode — enforcement honors strict_no_bypass even without Device Owner.
        val strictOn = Blocked.strictBypass(prefs)
        strictCard.visibility = View.VISIBLE
        strictSwitch.isEnabled = true
        strictSwitch.alpha = 1f
        strictSub.text = "No emergency unlocks or 2-min bypass while on. Active immediately even without Device Owner." +
            if (ownerEnabled()) " (Device Owner active)" else ""
        updatingStrictSwitch = true
        strictSwitch.isChecked = strictOn
        updatingStrictSwitch = false

        rebuildSchedule()
        loadUsageAsync()
    }

    private fun rebuildNoticeCard(lockdown: Boolean) {
        noticeContainer.removeAllViews()
        if (!lockdown) return
        val remainingMs = Blocked.manualClearCooldownRemainingMs(prefs)
        val remainingSec = ((remainingMs + 999L) / 1000L).toInt()
        val actionText = if (remainingMs > 0L) {
            "Manual clear available in ${remainingSec / 60}:${String.format(Locale.US, "%02d", remainingSec % 60)}"
        } else {
            "Clear lockdown"
        }
        val bodyText = "The clock moved out of sync. Sync your time automatically to clear lockdown immediately, " +
            "or wait out the 5-minute cooldown for a manual clear."
        noticeContainer.addView(
            ui.noticeCard("Lockdown", "Clock tamper detected", bodyText, actionText) {
                if (Blocked.clearLockdown(prefs)) {
                    mainHandler.removeCallbacks(lockdownTicker)
                    refresh()
                    FocusScheduler.schedule(this)
                } else {
                    Toast.makeText(this, "Restore automatic time or wait for the cooldown", Toast.LENGTH_SHORT).show()
                    refresh()
                }
            }
        )
    }

    private fun loadUsageAsync() {
        if (!Usage.hasAccess(this)) {
            perAppMap = emptyMap()
            rebuildScreenTime()
            return
        }
        executor.execute {
            val loaded = Usage.todayPerApp(this)
            mainHandler.post {
                if (isDestroyed) return@post
                perAppMap = loaded
                rebuildScreenTime()
                rebuildSchedule()
            }
        }
    }

    private fun setCell(cell: Cell, on: Boolean) {
        cell.dot.background = ui.circle(if (on) Ui.C.ACCENT else Ui.C.FAINT)
        cell.value.text = if (on) "on" else "off"
        cell.value.setTextColor(if (on) Ui.C.ACCENT else Ui.C.DIM)
    }

    private fun rebuildScreenTime() {
        screenTimeBox.removeAllViews()
        if (!Usage.hasAccess(this)) {
            screenTimeBox.addView(ui.body("Let the phone read its own usage. Nothing leaves the device.", 13f))
            screenTimeBox.addView(navRow(null, "Enable usage access", "Opens Settings \u2192 Usage access") {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }, topMargin(ui.dp(10)))
            return
        }
        val perApp = perAppMap.toList().sortedByDescending { it.second }
        val total = perApp.sumOf { it.second }
        val restrictedApps = Blocked.restrictedApps(prefs)
        val blockedUse = perAppMap.filterKeys { it in restrictedApps }.values.sum()
        val summary = "today \u00b7 ${perApp.size} apps" +
            if (blockedUse > 0) " \u00b7 ${Usage.mmss(blockedUse)} in restricted apps" else ""
        screenTimeBox.addView(ui.heading(Usage.mmss(total), 26f))
        screenTimeBox.addView(ui.body(summary, 12.5f).apply { setPadding(0, ui.dp(3), 0, 0) })
        val card = ui.card().apply { setPadding(0, 0, 0, 0) }
        perApp.take(7).forEachIndexed { i, (pkg, ms) ->
            if (i > 0) card.addView(ui.hairline())
            card.addView(metricRow(appIcon(pkg), appLabel(pkg), Usage.mmss(ms)))
        }
        screenTimeBox.addView(card, topMargin(ui.dp(14)))
    }

    private fun rebuildSchedule() {
        scheduleBox.removeAllViews()
        val card = ui.card().apply { setPadding(0, 0, 0, 0) }
        val usageAccess = Usage.hasAccess(this)
        val restrictedApps = Blocked.restrictedApps(prefs).sortedBy { appLabel(it).lowercase() }
        if (restrictedApps.isEmpty()) {
            card.addView(ui.body("No apps selected yet. Choose installed apps to start a focus schedule.", 13f).apply {
                setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14))
            })
        }
        restrictedApps.forEachIndexed { i, pkg ->
            val installed = isInstalled(pkg)
            val limit = Blocked.limitMinutes(pkg, prefs)
            val delay = Blocked.mindfulDelaySeconds(pkg, prefs)
            val used = if (usageAccess) perAppMap[pkg] ?: 0L else 0L
            val progress = if (limit > 0 && usageAccess) (used.toFloat() / (limit * 60_000f)).coerceIn(0f, 1f) else null
            val sub = if (!installed) "Not installed" else buildString {
                append(Blocked.describeWindow(pkg, prefs))
                if (limit > 0) {
                    append(
                        if (usageAccess) " \u00b7 ${limit}m/day \u00b7 ${Usage.mmss(used)} used"
                        else " \u00b7 ${limit}m/day \u00b7 Usage access needed"
                    )
                }
                if (delay > 0) append(" \u00b7 ${delay}s pause")
            }
            if (i > 0) card.addView(ui.hairline())
            card.addView(appRow(appIcon(pkg), appLabel(pkg), sub, installed, progress) {
                if (installed) editAppDialog(pkg)
            })
        }
        scheduleBox.addView(card)
        scheduleBox.addView(ui.body("Tap an installed app to set windows, daily limit, or mindful pause.", 12.5f).apply {
            setPadding(0, ui.dp(10), 0, 0)
        })
        scheduleBox.addView(navRow(null, "Choose apps to restrict", "${restrictedApps.size} selected \u00b7 add or remove installed apps") {
            showAppPicker()
        }, topMargin(ui.dp(10)))
    }

    private fun statusCell(parent: LinearLayout, label: String, first: Boolean): Cell {
        if (!first) parent.addView(vline())
        val dot = ui.dot(Ui.C.FAINT, 7)
        val value = ui.mono("\u2014", 12f, Ui.C.DIM)
        parent.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(10), ui.dp(12), ui.dp(10), ui.dp(12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(ui.eyebrow(label))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, ui.dp(6), 0, 0)
                addView(dot, LinearLayout.LayoutParams(ui.dp(7), ui.dp(7)).apply { marginEnd = ui.dp(6) })
                addView(value)
            })
        })
        return Cell(dot, value)
    }

    private fun metricRow(icon: Drawable, name: String, value: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(16), ui.dp(11), ui.dp(16), ui.dp(11))
            addView(ImageView(this@MainActivity).apply {
                setImageDrawable(icon)
                contentDescription = name
                layoutParams = LinearLayout.LayoutParams(ui.dp(30), ui.dp(30)).apply { marginEnd = ui.dp(14) }
            })
            addView(ui.heading(name, 14.5f).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(ui.mono(value, 13f, Ui.C.DIM))
        }

    private fun navRow(index: String?, title: String, sub: String, onClick: () -> Unit): LinearLayout =
        ui.row().apply {
            if (index != null) addView(ui.mono(index, 12f, Ui.C.FAINT).apply {
                layoutParams = LinearLayout.LayoutParams(ui.dp(28), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(ui.heading(title, 15f))
                addView(ui.body(sub, 12.5f).apply { setPadding(0, ui.dp(2), 0, 0) })
            })
            addView(ui.chevron())
            setOnClickListener { onClick() }
        }

    private fun gateAccessRow(): LinearLayout {
        gateSetupTitle = ui.heading(getString(R.string.gate_enable), 15f)
        gateSetupSub = ui.body(getString(R.string.gate_disabled_summary), 12.5f).apply { setPadding(0, ui.dp(2), 0, 0) }
        return ui.row().apply {
            addView(ui.mono("01", 12f, Ui.C.FAINT).apply {
                layoutParams = LinearLayout.LayoutParams(ui.dp(28), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(gateSetupTitle)
                addView(gateSetupSub)
            })
            addView(ui.chevron())
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(R.string.accessibility_disclosure_title)
                    .setMessage(R.string.accessibility_disclosure_message)
                    .setNegativeButton(R.string.not_now, null)
                    .setPositiveButton(R.string.continue_to_settings) { _, _ ->
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    .show()
            }
        }
    }

    private fun notificationAccessRow(): LinearLayout {
        notificationSetupTitle = ui.heading(getString(R.string.notifications_enable), 15f)
        notificationSetupSub = ui.body(getString(R.string.notifications_disabled_summary), 12.5f).apply {
            setPadding(0, ui.dp(2), 0, 0)
        }
        return ui.row().apply {
            addView(ui.mono("02", 12f, Ui.C.FAINT).apply {
                layoutParams = LinearLayout.LayoutParams(ui.dp(28), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(notificationSetupTitle)
                addView(notificationSetupSub)
            })
            addView(ui.chevron())
            setOnClickListener { manageNotifications() }
        }
    }

    private fun appRow(icon: Drawable, name: String, sub: String, enabled: Boolean, progress: Float?, onClick: () -> Unit): LinearLayout =
        ui.row().apply {
            addView(ImageView(this@MainActivity).apply {
                setImageDrawable(icon)
                alpha = if (enabled) 1f else 0.35f
                contentDescription = name
                layoutParams = LinearLayout.LayoutParams(ui.dp(34), ui.dp(34)).apply { marginEnd = ui.dp(14) }
            })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(ui.heading(name, 15f).apply { setTextColor(if (enabled) Ui.C.TEXT else Ui.C.DIM) })
                addView(ui.body(sub, 12.5f).apply { setPadding(0, ui.dp(2), 0, 0) })
                if (progress != null) addView(ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 1000
                    this.progress = (progress * max).toInt()
                    isIndeterminate = false
                    progressTintList = ColorStateList.valueOf(Ui.C.ACCENT)
                    progressBackgroundTintList = ColorStateList.valueOf(Ui.C.SURFACE2)
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(4)).apply {
                        topMargin = ui.dp(8)
                    }
                })
            })
            if (enabled) addView(ui.chevron())
            isEnabled = enabled
            if (enabled) setOnClickListener { onClick() } else background = null
        }

    // ---- dialogs ----

    private fun showAppearanceDialog() {
        val pinnedWallpaper = Blocked.wallpaperOverride(prefs)
        val wallpaperChoice = if (pinnedWallpaper == null) {
            "Rotates daily (${WallpaperPolicy.label(Blocked.wallpaperIndex(prefs))})"
        } else WallpaperPolicy.label(pinnedWallpaper)
        val options = arrayOf(
            "Text alignment: ${Blocked.textAlign(prefs).label}",
            "Text size: ${Blocked.textSize(prefs).label}",
            "Pure OLED black (hides wallpaper): ${if (Blocked.oledBlack(prefs)) "On" else "Off"}",
            "Daily cappuccino wallpapers: ${if (Blocked.wallpaperEnabled(prefs)) "On" else "Off"}",
            "Rotate lock screen wallpaper too: ${if (Blocked.lockWallpaperEnabled(prefs)) "On" else "Off"}",
            "Home wallpaper: $wallpaperChoice",
            "Double-tap Home to lock: ${if (Blocked.doubleTapLock(prefs)) "On" else "Off"}",
            "Bold app labels: ${if (Blocked.boldFont(prefs)) "On" else "Off"}",
            "Show date on Home: ${if (Blocked.showDate(prefs)) "On" else "Off"}",
            "Show screen time on Home: ${if (Blocked.showUsageOnHome(prefs)) "On" else "Off"}",
            "Auto-open single search match: ${if (Blocked.autoOpenSearch(prefs)) "On" else "Off"}",
            "Default mindful pause: ${Blocked.defaultMindfulDelaySeconds(prefs)}s",
            "Swipe left app: ${Blocked.swipeLeftApp(prefs)?.let { appLabel(it) } ?: "Camera (default)"}",
            "Swipe right app: ${Blocked.swipeRightApp(prefs)?.let { appLabel(it) } ?: "Phone (default)"}"
        )
        AlertDialog.Builder(this)
            .setTitle("Appearance & gestures")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val modes = TextAlignMode.entries
                        AlertDialog.Builder(this)
                            .setTitle("Text alignment")
                            .setItems(modes.map { it.label }.toTypedArray()) { _, i ->
                                Blocked.setTextAlign(prefs, modes[i])
                                showAppearanceDialog()
                            }.show()
                    }
                    1 -> {
                        val modes = TextSizeMode.entries
                        AlertDialog.Builder(this)
                            .setTitle("Text size")
                            .setItems(modes.map { it.label }.toTypedArray()) { _, i ->
                                Blocked.setTextSize(prefs, modes[i])
                                showAppearanceDialog()
                            }.show()
                    }
                    2 -> { Blocked.setOledBlack(prefs, !Blocked.oledBlack(prefs)); showAppearanceDialog() }
                    3 -> { Blocked.setWallpaperEnabled(prefs, !Blocked.wallpaperEnabled(prefs)); showAppearanceDialog() }
                    4 -> { Blocked.setLockWallpaperEnabled(prefs, !Blocked.lockWallpaperEnabled(prefs)); showAppearanceDialog() }
                    5 -> {
                        val choices = listOf(null) + (0 until WallpaperPolicy.COUNT).toList()
                        val labels = choices.map {
                            if (it == null) "Follow daily rotation" else WallpaperPolicy.label(it)
                        }
                        AlertDialog.Builder(this)
                            .setTitle("Home wallpaper")
                            .setItems(labels.toTypedArray()) { _, i ->
                                Blocked.setWallpaperOverride(prefs, choices[i])
                                showAppearanceDialog()
                            }.show()
                    }
                    6 -> { Blocked.setDoubleTapLock(prefs, !Blocked.doubleTapLock(prefs)); showAppearanceDialog() }
                    7 -> { Blocked.setBoldFont(prefs, !Blocked.boldFont(prefs)); showAppearanceDialog() }
                    8 -> { Blocked.setShowDate(prefs, !Blocked.showDate(prefs)); showAppearanceDialog() }
                    9 -> { Blocked.setShowUsageOnHome(prefs, !Blocked.showUsageOnHome(prefs)); showAppearanceDialog() }
                    10 -> { Blocked.setAutoOpenSearch(prefs, !Blocked.autoOpenSearch(prefs)); showAppearanceDialog() }
                    11 -> {
                        val choices = listOf(0, 5, 10, 15, 30)
                        AlertDialog.Builder(this)
                            .setTitle("Default mindful pause before launching apps")
                            .setItems(choices.map { if (it == 0) "Off" else "${it}s" }.toTypedArray()) { _, i ->
                                Blocked.setDefaultMindfulDelaySeconds(prefs, choices[i])
                                showAppearanceDialog()
                            }.show()
                    }
                    12 -> pickSwipeApp("Swipe left app") { Blocked.setSwipeLeftApp(prefs, it); showAppearanceDialog() }
                    13 -> pickSwipeApp("Swipe right app") { Blocked.setSwipeRightApp(prefs, it); showAppearanceDialog() }
                }
            }
            .setPositiveButton("Done", null)
            .show()
    }

    private fun pickSwipeApp(title: String, onPick: (String?) -> Unit) {
        val apps = AppCatalog.drawerApps(this)
        val labels = (listOf("Default") + apps.map { it.label }).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels) { _, i ->
                onPick(if (i == 0) null else apps[i - 1].packageName)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showDomainEditor() {
        val current = FocusPolicyEngine.serializeDomainList(Blocked.customDomains(prefs))
        val input = EditText(this).apply {
            setText(current)
            hint = "One domain per line (e.g. youtube.com)"
            setTextColor(Ui.C.TEXT)
            setHintTextColor(Ui.C.FAINT)
            minLines = 8
            gravity = Gravity.TOP or Gravity.START
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Blocked domains")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val parsed = FocusPolicyEngine.parseDomainList(input.text?.toString().orEmpty())
                Blocked.setCustomDomains(prefs, parsed)
                FocusScheduler.schedule(this)
                Toast.makeText(this, "${parsed.size} domains saved \u00b7 applies immediately", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Reset defaults") { _, _ ->
                Blocked.resetDomainsToDefault(prefs)
                Toast.makeText(this, "Default blocklist restored \u00b7 applies immediately", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showFocusModes() {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        FocusPreset.entries.forEach { preset ->
            actions += "${preset.title} \u2014 ${preset.subtitle}" to {
                Blocked.setActiveFocusModeId(prefs, null)
                Blocked.restrictedApps(prefs).forEach { pkg ->
                    Blocked.setCustomWindows(pkg, prefs, preset.windows)
                    if (preset.clearsLimits) Blocked.setLimitMinutes(pkg, prefs, 0)
                }
                FocusScheduler.schedule(this)
                Toast.makeText(this, "${preset.title} applied", Toast.LENGTH_SHORT).show()
                refresh()
            }
        }
        val custom = Blocked.focusModes(prefs)
        val activeId = Blocked.activeFocusModeId(prefs)
        custom.forEach { mode ->
            val mark = if (mode.id == activeId) " \u25cf" else ""
            actions += "${FocusModes.describe(mode)}$mark" to {
                applyFocusMode(mode)
            }
        }
        actions += "Create custom focus mode\u2026" to { createFocusMode() }
        if (custom.isNotEmpty()) actions += "Delete custom focus mode\u2026" to { deleteFocusMode() }
        AlertDialog.Builder(this)
            .setTitle("Focus modes")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun applyFocusMode(mode: FocusMode) {
        Blocked.applyFocusMode(prefs, mode)
        FocusScheduler.schedule(this)
        Toast.makeText(this, "${mode.name} active", Toast.LENGTH_SHORT).show()
        refresh()
    }

    private fun deleteFocusMode() {
        val modes = Blocked.focusModes(prefs)
        if (modes.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Delete custom mode")
            .setItems(modes.map { mode -> FocusModes.describe(mode) }.toTypedArray()) { _, which ->
                val removed = modes[which]
                Blocked.setFocusModes(prefs, modes.filterNot { it.id == removed.id })
                if (Blocked.activeFocusModeId(prefs) == removed.id) Blocked.setActiveFocusModeId(prefs, null)
                Toast.makeText(this, "${removed.name} deleted", Toast.LENGTH_SHORT).show()
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun createFocusMode() {
        val input = EditText(this).apply {
            hint = "Mode name (e.g. Study block)"
            isSingleLine = true
            setTextColor(Ui.C.TEXT)
            setHintTextColor(Ui.C.FAINT)
            setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("New focus mode")
            .setView(input)
            .setPositiveButton("Set hours") { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty().take(40)
                if (name.isEmpty()) {
                    Toast.makeText(this, "Give the mode a name", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                TimePickerDialog(this, { _, sh, sm ->
                    val start = sh * 60 + sm
                    TimePickerDialog(this, { _, eh, em ->
                        val end = eh * 60 + em
                        if (end == start) {
                            Toast.makeText(this, "Start and end times must differ", Toast.LENGTH_SHORT).show()
                            return@TimePickerDialog
                        }
                        pickModeApps(name, start, end)
                    }, 17, 0, true).show()
                }, 9, 0, true).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickModeApps(name: String, start: Int, end: Int) {
        val apps = AppCatalog.launchableApps(this)
        if (apps.isEmpty()) {
            Toast.makeText(this, "No launchable apps were found", Toast.LENGTH_SHORT).show()
            return
        }
        val restricted = Blocked.restrictedApps(prefs)
        val checked = BooleanArray(apps.size) { apps[it].packageName in restricted }
        AlertDialog.Builder(this)
            .setTitle("Apps blocked in $name")
            .setMultiChoiceItems(
                apps.map { it.label }.toTypedArray(), checked
            ) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Save & apply") { _, _ ->
                val chosen = apps.filterIndexed { i, _ -> checked[i] }.map { it.packageName }.toSet()
                if (chosen.isEmpty()) {
                    Toast.makeText(this, "Select at least one app", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val existing = Blocked.focusModes(prefs)
                val mode = FocusMode("custom_${System.currentTimeMillis()}", name, start, end, chosen)
                Blocked.setFocusModes(prefs, (existing + mode).takeLast(12))
                applyFocusMode(mode)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAppPicker() {
        val apps = AppCatalog.launchableApps(this)
        if (apps.isEmpty()) {
            Toast.makeText(this, "No launchable apps were found", Toast.LENGTH_LONG).show()
            return
        }
        val selectablePackages = apps.mapTo(mutableSetOf()) { it.packageName }
        val selected = Blocked.restrictedApps(prefs).filter { it in selectablePackages }.toMutableSet()
        val visibleApps = apps.toMutableList()
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, visibleApps.map { it.label })
        val appList = ListView(this).apply {
            choiceMode = ListView.CHOICE_MODE_MULTIPLE
            this.adapter = adapter
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(360))
        }
        visibleApps.forEachIndexed { index, app -> appList.setItemChecked(index, app.packageName in selected) }
        val selectionCount = ui.body(
            resources.getQuantityString(R.plurals.selected_apps_count, selected.size, selected.size),
            12.5f
        )
        fun updateResults(query: String) {
            visibleApps.clear()
            visibleApps.addAll(apps.filter { it.label.contains(query, ignoreCase = true) })
            adapter.clear()
            adapter.addAll(visibleApps.map { it.label })
            appList.clearChoices()
            visibleApps.forEachIndexed { index, app -> appList.setItemChecked(index, app.packageName in selected) }
        }
        appList.setOnItemClickListener { _, _, position, _ ->
            val packageName = visibleApps[position].packageName
            if (appList.isItemChecked(position)) selected.add(packageName) else selected.remove(packageName)
            selectionCount.text = resources.getQuantityString(R.plurals.selected_apps_count, selected.size, selected.size)
        }
        val search = SearchView(this).apply {
            isIconifiedByDefault = false
            queryHint = "Search installed apps"
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String?): Boolean = false
                override fun onQueryTextChange(newText: String?): Boolean {
                    updateResults(newText.orEmpty())
                    return true
                }
            })
        }
        val pickerContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), 0, ui.dp(20), 0)
            addView(search)
            addView(ui.body(
                "Home, Settings, the default Phone app, and Guardrail remain available during lockdown for recovery.",
                12.5f
            ).apply { setPadding(0, ui.dp(8), 0, ui.dp(8)) })
            addView(selectionCount)
            addView(appList)
        }
        AlertDialog.Builder(this)
            .setTitle("Choose restricted apps")
            .setView(pickerContent)
            .setPositiveButton("Save") { _, _ ->
                Blocked.setRestrictedApps(prefs, selected)
                FocusScheduler.schedule(this)
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun editAppDialog(pkg: String) {
        data class EditableWindow(var start: Int, var end: Int)
        // Preserve empty windows list so opening a disabled app does NOT silently re-add 07:00-19:00.
        val windows = Blocked.windowsFor(pkg, prefs)
            .map { EditableWindow(it.start, it.end) }
            .toMutableList()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(4), ui.dp(20), 0)
        }
        val windowContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun renderWindows() {
            windowContainer.removeAllViews()
            if (windows.isEmpty()) {
                windowContainer.addView(ui.body("No time windows \u00b7 daily limit & mindful pause still apply", 12.5f))
            }
            windows.forEachIndexed { index, window ->
                val panel = ui.card().apply { setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10)) }
                panel.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(ui.heading("Window ${index + 1}", 14f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(ui.ghost("Remove") {
                        windows.removeAt(index)
                        renderWindows()
                    }.apply { textSize = 12f }, LinearLayout.LayoutParams(ui.dp(88), ui.dp(42)))
                })
                val startButton = ui.ghost("Start ${hhmm(window.start)}") {
                    TimePickerDialog(this, { _, hour, minute ->
                        window.start = hour * 60 + minute
                        renderWindows()
                    }, window.start / 60, window.start % 60, true).show()
                }
                val endButton = ui.ghost("End ${hhmm(window.end)}") {
                    TimePickerDialog(this, { _, hour, minute ->
                        window.end = hour * 60 + minute
                        renderWindows()
                    }, window.end / 60, window.end % 60, true).show()
                }
                panel.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(startButton, LinearLayout.LayoutParams(0, ui.dp(44), 1f).apply { marginEnd = ui.dp(6) })
                    addView(endButton, LinearLayout.LayoutParams(0, ui.dp(44), 1f).apply { marginStart = ui.dp(6) })
                }, topMargin(ui.dp(8)))
                windowContainer.addView(panel, topMargin(ui.dp(8)))
            }
        }
        renderWindows()
        box.addView(windowContainer)
        box.addView(ui.ghost("Add time window") {
            val start = windows.lastOrNull()?.end ?: Blocked.START_HOUR * 60
            windows.add(EditableWindow(start, (start + 60) % (24 * 60)))
            renderWindows()
        }, topMargin(ui.dp(8)))

        box.addView(ui.body("Daily limit \u00b7 minutes, 0 for none", 12.5f).apply { setPadding(0, ui.dp(14), 0, ui.dp(6)) })
        val limitPicker = NumberPicker(this).apply {
            minValue = 0
            maxValue = 1440
            value = Blocked.limitMinutes(pkg, prefs)
        }
        box.addView(limitPicker)

        box.addView(ui.body("Mindful pause before launch (seconds, 0 for none)", 12.5f).apply { setPadding(0, ui.dp(14), 0, ui.dp(6)) })
        val delayPicker = NumberPicker(this).apply {
            minValue = 0
            maxValue = 60
            value = Blocked.mindfulDelaySeconds(pkg, prefs)
        }
        box.addView(delayPicker)

        val dialog = AlertDialog.Builder(this)
            .setTitle(appLabel(pkg))
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save", null)
            .setNeutralButton("Disable") { _, _ ->
                Blocked.setCustomWindows(pkg, prefs, emptyList())
                Blocked.setLimitMinutes(pkg, prefs, 0)
                Blocked.clearMindfulDelayOverride(pkg, prefs)
                FocusScheduler.schedule(this)
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            limitPicker.clearFocus()
            delayPicker.clearFocus()
            val invalid = windows.filter { it.start == it.end }
            if (invalid.isNotEmpty()) {
                Toast.makeText(this, "A window's start and end time can't be identical", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            Blocked.setCustomWindows(pkg, prefs, windows.map { TimeWindow(it.start, it.end) })
            Blocked.setLimitMinutes(pkg, prefs, limitPicker.value)
            Blocked.setMindfulDelaySeconds(pkg, prefs, delayPicker.value)
            FocusScheduler.schedule(this)
            refresh()
            dialog.dismiss()
        }
    }

    private fun hhmm(m: Int): String {
        val t = LocalTime.MIN.plusMinutes(m.coerceAtLeast(0).toLong())
        return String.format(Locale.US, "%02d:%02d", t.hour, t.minute)
    }

    // ---- platform ----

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
                fake, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP
            )
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            packageManager.setComponentEnabledSetting(
                fake, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        }
    }

    private fun hardMode() {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (dpm.isDeviceOwnerApp(packageName)) {
            val cn = ComponentName(this, GuardrailAdminReceiver::class.java)
            GuardrailAdminReceiver.applyOwnerHardening(dpm, cn, packageName)
            Toast.makeText(this, "Device owner hardened (auto-time locked)", Toast.LENGTH_SHORT).show()
        } else {
            val command = "adb shell dpm set-device-owner $packageName/.GuardrailAdminReceiver"
            AlertDialog.Builder(this)
                .setTitle("Optional device-owner lock")
                .setMessage(
                    "This advanced feature is not needed for launcher or app blocking. Android only allows device-owner " +
                        "provisioning on a newly set up or factory-reset device. Copy the ADB command:\n\n$command"
                )
                .setNegativeButton("Not now", null)
                .setPositiveButton("Copy ADB command") { _, _ ->
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Guardrail device-owner command", command))
                    Toast.makeText(this, "Command copied", Toast.LENGTH_SHORT).show()
                }
                .show()
        }
        refresh()
    }

    private fun manageNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean(PREFS_ASKED_NOTIF, false)
        ) {
            prefs.edit().putBoolean(PREFS_ASKED_NOTIF, true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        } else {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            startActivity(intent)
        }
    }

    private fun notificationsEnabled(): Boolean =
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).areNotificationsEnabled()

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN && resultCode == RESULT_OK) startVpn()
        if (requestCode == REQ_ROLE_HOME) refresh()
    }

    private fun startVpn() {
        try {
            startForegroundService(Intent(this, DnsVpnService::class.java))
        } catch (e: Exception) {
            Toast.makeText(this, e.message, Toast.LENGTH_LONG).show()
        }
        mainHandler.postDelayed({ refresh() }, 500)
    }

    private fun startDns() {
        val intent = VpnService.prepare(this)
        if (intent != null) startActivityForResult(intent, REQ_VPN) else startVpn()
    }

    private fun stopDns() {
        startService(Intent(this, DnsVpnService::class.java).setAction(DnsVpnService.ACTION_STOP))
        mainHandler.postDelayed({ refresh() }, 500)
    }

    private fun iconOfSelf(): Drawable = try {
        packageManager.getApplicationIcon(packageName)
    } catch (_: PackageManager.NameNotFoundException) {
        ui.shape(Ui.C.ACCENT, ui.dp(11))
    }

    private fun ownerEnabled(): Boolean =
        (getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager).isDeviceOwnerApp(packageName)

    private fun isInstalled(pkg: String): Boolean = try {
        packageManager.getApplicationInfo(pkg, 0); true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun appIcon(pkg: String): Drawable = try {
        packageManager.getApplicationIcon(pkg)
    } catch (_: PackageManager.NameNotFoundException) {
        packageManager.defaultActivityIcon
    }

    private fun appLabel(pkg: String): String = Blocked.customLabel(prefs, pkg) ?: try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            .takeUnless { it == pkg } ?: packageNameFallback(pkg)
    } catch (_: PackageManager.NameNotFoundException) {
        packageNameFallback(pkg)
    }

    private fun packageNameFallback(pkg: String): String = when (pkg) {
        "com.android.launcher3" -> "Home screen"
        "com.android.systemui" -> "System UI"
        "com.google.android.captiveportallogin" -> "Network sign-in"
        else -> pkg.substringAfterLast('.').replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    private fun lpTop(margin: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = margin }

    private fun topMargin(margin: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = margin }

    private fun vline(): View = View(this).apply {
        setBackgroundColor(Ui.C.BORDER)
        layoutParams = LinearLayout.LayoutParams(ui.dp(1), ui.dp(34)).apply { gravity = Gravity.CENTER_VERTICAL }
    }

    private fun toggle(): Switch = Switch(this).apply {
        thumbTintList = tint(Ui.C.ACCENT, Ui.C.FAINT)
        trackTintList = tint(Ui.C.a(Ui.C.ACCENT, 0.45f), Ui.C.BORDER)
    }

    private fun tint(on: Int, off: Int): ColorStateList =
        ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(on, off))

    companion object {
        const val EXTRA_OPEN_APPEARANCE = "open_appearance"
        private const val LOCKDOWN_META_TEXT =
            "Clock out of sync \u00b7 syncs to network time or manual clear after cooldown"
        private const val REQ_VPN = 100
        private const val REQ_NOTIF = 200
        private const val REQ_ROLE_HOME = 300
        private const val PREFS_ASKED_NOTIF = "asked_notif"
    }
}
