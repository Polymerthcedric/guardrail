package dev.fidelco.guardrail

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * Shared barrier UI used for:
 *  - Accessibility overlay blocks
 *  - In-app read-only Focus preview (never consumes real emergency unlocks)
 *  - Minimalist launcher pre-launch mindful delay countdown
 */
object BlockScreen {

    private val AFFIRMATIONS = listOf(
        "The urge passes in about ninety seconds.",
        "This is the part that counts.",
        "Nothing here is urgent.",
        "Finish the thing you came to do."
    )

    fun create(
        ctx: Context,
        appIcon: Drawable,
        reason: String,
        windowDescription: String,
        lockdown: Boolean,
        strict: Boolean,
        left: Int,
        isPreview: Boolean = false,
        onHome: () -> Unit,
        onOpen: () -> Unit
    ): View {
        val ui = Ui(ctx)
        fun dp(n: Int) = ui.dp(n)

        val incognito = reason == GuardrailAccessibilityService.REASON_INCOGNITO
        val usageAccess = reason == GuardrailAccessibilityService.REASON_USAGE_ACCESS

        val badge = ImageView(ctx).apply {
            setImageDrawable(appIcon)
            background = ui.shape(Ui.C.SURFACE2, dp(20), Ui.C.BORDER)
            clipToOutline = true
            setPadding(dp(15), dp(15), dp(15), dp(15))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val eyebrow = ui.eyebrow(
            when {
                isPreview -> "Preview"
                lockdown -> "Lockdown"
                incognito -> "Private mode"
                reason == GuardrailAccessibilityService.REASON_LIMIT -> "Daily limit"
                usageAccess -> "Setup needed"
                else -> "Focus window"
            },
            if (lockdown) Ui.C.DANGER else Ui.C.FAINT
        )

        val headline = ui.heading(
            when {
                lockdown -> "Clock tamper detected"
                incognito -> "Incognito is off"
                usageAccess -> "Usage access is off"
                reason == GuardrailAccessibilityService.REASON_LIMIT -> "Daily limit reached"
                reason == GuardrailAccessibilityService.REASON_WINDOW -> "Focus time"
                else -> "Focus time"
            },
            size = 24f
        ).apply {
            gravity = Gravity.CENTER
            maxWidth = dp(320)
        }

        val bodyText = when {
            lockdown ->
                "The clock moved out of sync, so apps stay locked. " +
                    "Home, Settings, Phone, and Guardrail remain available for recovery."
            incognito ->
                "Private tabs open a blank space with no filter. It stays off " +
                    "so browsing can't slip past the fence."
            usageAccess ->
                "A daily limit is configured for this app, but Guardrail can't read screen time. " +
                    "Enable Usage access in Guardrail settings to continue."
            reason == GuardrailAccessibilityService.REASON_LIMIT ->
                "You've reached today's limit for this app. It resets at midnight."
            else ->
                "Restricted during your focus window ($windowDescription)."
        }
        val body = ui.body(bodyText).apply {
            gravity = Gravity.CENTER
            maxWidth = dp(320)
            setPadding(0, dp(10), 0, 0)
        }

        val affirmation = ui.body(
            AFFIRMATIONS[Math.floorMod(bodyText.hashCode(), AFFIRMATIONS.size)],
            size = 12.5f, color = Ui.C.FAINT
        ).apply {
            typeface = Typeface.create("sans-serif", Typeface.ITALIC)
            gravity = Gravity.CENTER
            maxWidth = dp(320)
            setPadding(0, dp(16), 0, 0)
        }

        val goHome = ui.primary(if (isPreview) "Close preview" else "Go to my home screen", onHome)

        val bypassReady = !lockdown && !strict && !incognito && !usageAccess && left > 0
        val bypassLabel = when {
            isPreview && bypassReady -> "Open anyway \u00b7 2 min (preview)"
            lockdown -> "No bypass while locked"
            incognito -> "Incognito stays off"
            usageAccess -> "Enable Usage access first"
            strict -> "Bypass locked (strict mode)"
            left <= 0 -> "No emergency unlocks left"
            else -> "Open anyway \u00b7 2 min ($left left)"
        }
        val open: View = if (bypassReady) ui.ghost(bypassLabel, onOpen) else ui.ghostDisabled(bypassLabel)

        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.C.BG)
            setPadding(dp(28), dp(28), dp(28), dp(28))
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            addView(badge, box(dp(72), dp(72)))
            addView(eyebrow, wrap(dp(22)))
            addView(headline, wrap(dp(8)))
            addView(body)
            addView(affirmation)
            addView(goHome, full(dp(28)))
            addView(open, full(dp(12)))
        }
    }

    /**
     * Calm pre-launch breathing pause used by the minimalist launcher before opening
     * an app with a mindful delay configured. Returns the view and a cleanup callback.
     */
    fun createMindfulDelay(
        ctx: Context,
        appLabel: String,
        appIcon: Drawable,
        seconds: Int,
        usageSummary: String?,
        onCancel: () -> Unit,
        onProceed: () -> Unit
    ): Pair<View, () -> Unit> {
        val ui = Ui(ctx)
        fun dp(n: Int) = ui.dp(n)
        val handler = Handler(Looper.getMainLooper())
        var remaining = seconds.coerceAtLeast(1)
        var cancelled = false

        val badge = ImageView(ctx).apply {
            setImageDrawable(appIcon)
            background = ui.shape(Ui.C.SURFACE2, dp(20), Ui.C.BORDER)
            clipToOutline = true
            setPadding(dp(15), dp(15), dp(15), dp(15))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val eyebrow = ui.eyebrow("Take a breath", Ui.C.ACCENT)
        val headline = ui.heading("Open $appLabel?", size = 24f).apply {
            gravity = Gravity.CENTER
            maxWidth = dp(320)
        }
        val subtitle = buildString {
            append("Pause for a moment before switching apps.")
            if (!usageSummary.isNullOrBlank()) append("\nToday: $usageSummary")
        }
        val body = ui.body(subtitle).apply {
            gravity = Gravity.CENTER
            maxWidth = dp(320)
            setPadding(0, dp(10), 0, 0)
        }

        val countdown = ui.mono("${remaining}s", size = 34f, color = Ui.C.TEXT).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, 0)
        }

        val cancelBtn = ui.primary("Stay focused") {
            cancelled = true
            handler.removeCallbacksAndMessages(null)
            onCancel()
        }

        val proceedBtn = ui.ghostDisabled("Continue in ${remaining}s")
        val proceedContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(proceedBtn, full(0))
        }

        val tick = object : Runnable {
            override fun run() {
                if (cancelled) return
                remaining -= 1
                if (remaining <= 0) {
                    countdown.text = "Ready"
                    countdown.setTextColor(Ui.C.ACCENT)
                    proceedContainer.removeAllViews()
                    proceedContainer.addView(
                        ui.ghost("Open $appLabel") {
                            cancelled = true
                            handler.removeCallbacksAndMessages(null)
                            onProceed()
                        },
                        full(0)
                    )
                } else {
                    countdown.text = "${remaining}s"
                    proceedContainer.removeAllViews()
                    proceedContainer.addView(ui.ghostDisabled("Continue in ${remaining}s"), full(0))
                    handler.postDelayed(this, 1000L)
                }
            }
        }
        handler.postDelayed(tick, 1000L)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.C.BG)
            setPadding(dp(28), dp(28), dp(28), dp(28))
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            addView(badge, box(dp(72), dp(72)))
            addView(eyebrow, wrap(dp(22)))
            addView(headline, wrap(dp(8)))
            addView(body)
            addView(countdown)
            addView(cancelBtn, full(dp(28)))
            addView(proceedContainer, full(dp(12)))
        }
        val cancelTimers = {
            cancelled = true
            handler.removeCallbacksAndMessages(null)
        }
        return root to cancelTimers
    }

    private fun box(w: Int, h: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, h)

    private fun wrap(top: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = top }

    private fun full(top: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = top }
}
