package dev.fidelco.guardrail

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.Log
import android.widget.Toast

/**
 * Full-screen block screen activity used for read-only "Focus preview"
 * (and optional standalone barrier). Preview mode never consumes real
 * emergency unlocks.
 */
class BlockedAppActivity : Activity() {

    private var isPreview = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pkg = intent.getStringExtra(EXTRA_PKG) ?: run { finish(); return }
        val reason = intent.getStringExtra(EXTRA_REASON) ?: GuardrailAccessibilityService.REASON_WINDOW
        isPreview = intent.getBooleanExtra(EXTRA_PREVIEW, true)
        val prefs = getSharedPreferences(Blocked.PREFS_NAME, MODE_PRIVATE)

        Blocked.checkClockTamper(prefs)
        val lockdown = Blocked.isLockdown(prefs)
        val strict = Blocked.strictBypass(prefs)
        val left = Blocked.emergenciesLeft(prefs)

        setContentView(
            BlockScreen.create(
                ctx = this,
                appIcon = appIcon(pkg),
                reason = reason,
                windowDescription = Blocked.describeWindow(pkg, prefs),
                lockdown = lockdown,
                strict = strict,
                left = left,
                isPreview = isPreview,
                onHome = {
                    if (isPreview) {
                        finish()
                    } else {
                        val ok = GuardrailAccessibilityService.instance
                            ?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) == true
                        if (!ok) moveTaskToBack(true)
                        Log.i(TAG, "went home")
                        finish()
                    }
                },
                onOpen = {
                    if (isPreview) {
                        Toast.makeText(this, "Preview only \u2014 no emergency unlock used", Toast.LENGTH_SHORT).show()
                        finish()
                    } else if (Blocked.useEmergency(prefs)) {
                        GuardrailAccessibilityService.instance?.grantBypass(pkg)
                        Log.i(TAG, "emergency used: $pkg left=${Blocked.emergenciesLeft(prefs)}")
                        finish()
                    } else {
                        Toast.makeText(this, R.string.no_emergency_unlocks_left, Toast.LENGTH_SHORT).show()
                    }
                }
            )
        )
    }

    @Suppress("MissingSuperCall", "DEPRECATION")
    override fun onBackPressed() {
        if (isPreview) {
            super.onBackPressed()
        } else {
            val ok = GuardrailAccessibilityService.instance
                ?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) == true
            if (!ok) moveTaskToBack(true)
            finish()
        }
    }

    private fun appIcon(pkg: String): Drawable = try {
        packageManager.getApplicationIcon(pkg)
    } catch (_: PackageManager.NameNotFoundException) {
        packageManager.defaultActivityIcon
    }

    companion object {
        private const val TAG = "Guardrail"
        const val EXTRA_PKG = "pkg"
        const val EXTRA_REASON = "reason"
        const val EXTRA_PREVIEW = "preview"
    }
}
