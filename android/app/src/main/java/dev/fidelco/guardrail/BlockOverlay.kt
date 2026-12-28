package dev.fidelco.guardrail

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast

/**
 * The block barrier as an accessibility overlay window. realme UI T (RMX3834,
 * Android 15) aborts background startActivity() from a service, while
 * accessibility overlay windows are exempt.
 */
class BlockOverlay(private val service: AccessibilityService) {

    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var busy = false
    private var visibleKey: String? = null

    fun isShowing(): Boolean = view != null

    fun show(pkg: String, reason: String) {
        main.post {
            if (busy) return@post
            busy = true
            try {
                val prefs = service.getSharedPreferences(Blocked.PREFS_NAME, Context.MODE_PRIVATE)
                Blocked.checkClockTamper(prefs)
                val lockdown = Blocked.isLockdown(prefs)
                val strict = Blocked.strictBypass(prefs)
                val left = Blocked.emergenciesLeft(prefs)
                val stateKey = "$pkg|$reason|$lockdown|$strict|$left"
                if (view != null && visibleKey == stateKey) return@post

                val content = BlockScreen.create(
                    ctx = service,
                    appIcon = appIcon(pkg),
                    reason = reason,
                    windowDescription = Blocked.describeWindow(pkg, prefs),
                    lockdown = lockdown,
                    strict = strict,
                    left = left,
                    isPreview = false,
                    onHome = {
                        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                        Log.i(TAG, "went home")
                        dismiss()
                    },
                    onOpen = {
                        if (Blocked.useEmergency(prefs)) {
                            (service as? GuardrailAccessibilityService)?.grantBypass(pkg)
                            Log.i(TAG, "emergency used: $pkg left=${Blocked.emergenciesLeft(prefs)}")
                            dismiss()
                        } else {
                            Toast.makeText(
                                service,
                                R.string.no_emergency_unlocks_left,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                ).apply {
                    fitsSystemWindows = true
                    isFocusable = true
                    isFocusableInTouchMode = true
                    setOnApplyWindowInsetsListener { v, insets ->
                        val pad = Ui(service).dp(28)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            val bars = insets.getInsets(
                                android.view.WindowInsets.Type.systemBars() or
                                    android.view.WindowInsets.Type.displayCutout()
                            )
                            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
                        } else {
                            @Suppress("DEPRECATION")
                            v.setPadding(
                                pad + insets.systemWindowInsetLeft,
                                pad + insets.systemWindowInsetTop,
                                pad + insets.systemWindowInsetRight,
                                pad + insets.systemWindowInsetBottom
                            )
                        }
                        insets
                    }
                    // Consume ACTION_DOWN as well as ACTION_UP, otherwise Android
                    // never delivers ACTION_UP and Back falls through to the app.
                    setOnKeyListener { _, keyCode, event ->
                        if (keyCode == KeyEvent.KEYCODE_BACK) {
                            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                                dismiss()
                            }
                            true
                        } else {
                            false
                        }
                    }
                }

                view?.let { runCatching { wm.removeView(it) } }
                wm.addView(content, layoutParams())
                content.requestFocus()
                view = content
                visibleKey = stateKey
                Log.i(TAG, "overlay shown pkg=$pkg reason=$reason lockdown=$lockdown")
            } catch (e: Exception) {
                Log.w(TAG, "overlay failed: ${e.message}")
            } finally {
                busy = false
            }
        }
    }

    fun dismiss() {
        main.post {
            val hadView = view != null
            view?.let { runCatching { wm.removeView(it) } }
            view = null
            visibleKey = null
            if (hadView) Log.i(TAG, "overlay dismissed")
        }
    }

    private fun layoutParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.OPAQUE
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Root view has an opaque Ui.C.BG background and FLAG_LAYOUT_IN_SCREEN
            // covers the full display including cutout/system-bar areas, so no
            // app chrome (e.g. Chrome's blue toolbar) bleeds around the edges.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            setTitle("GuardrailBlock")
        }

    private fun appIcon(pkg: String): Drawable = try {
        service.packageManager.getApplicationIcon(pkg)
    } catch (_: PackageManager.NameNotFoundException) {
        service.packageManager.defaultActivityIcon
    }

    companion object {
        private const val TAG = "Guardrail"
    }
}
