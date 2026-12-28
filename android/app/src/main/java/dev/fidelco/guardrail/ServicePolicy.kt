package dev.fidelco.guardrail

import dev.fidelco.guardrail.core.FocusPolicyEngine

/**
 * Pure policy helpers shared by the Accessibility service and unit tests.
 * No Android dependencies so the gating and overlay state machine is testable
 * on the JVM.
 */
object ServicePolicy {

    data class IncognitoMatch(val matched: Boolean, val marker: String? = null)

    data class OverlayState(
        val foregroundGatedPackage: String? = null,
        val overlayTarget: String? = null,
        val overlayReason: String? = null
    )

    enum class OverlayAction { SHOW, DISMISS, KEEP }

    data class OverlayTransition(
        val action: OverlayAction,
        val state: OverlayState,
        val clearForegroundGate: Boolean = false
    )

    private const val GUARDRAIL_PACKAGE = "dev.fidelco.guardrail"

    // Chrome's pre-inflated overflow menu and shortcuts expose Incognito view ids
    // that are "open a private tab" actions rather than an active private session.
    private val MENU_ACTION_ID_MARKERS = listOf(
        "new_incognito",
        "menu_item",
        "shortcut",
        "open_incognito"
    )

    private val SYSTEM_WINDOW_MARKERS = listOf(
        "permissioncontroller",
        "packageinstaller",
        "vpndialogs",
        "inputmethod"
    )

    private val IME_WINDOW_MARKERS = listOf(
        "inputmethod",
        "keyboard",
        ".ime",
        "honeyboard",
        "swiftkey"
    )

    /**
     * Returns a trusted Incognito signal from Chrome's visible view id or text.
     *
     * [viewId] and [text] must come from distinct node fields: callers deliberately
     * never pass `contentDescription` as [text], because normal Chrome keeps a
     * visible node with content-description "New Incognito tab" (its pre-inflated
     * overflow menu). Only an incognito mode view id or the incognito new-tab-page
     * heading are trusted.
     */
    fun isIncognitoSignal(viewId: String?, text: String?): IncognitoMatch {
        val id = viewId?.lowercase()
        if (id != null && id.contains("incognito") && MENU_ACTION_ID_MARKERS.none { id.contains(it) }) {
            return IncognitoMatch(true, "id=$viewId")
        }
        if (FocusPolicyEngine.isChromeIncognitoText(text)) return IncognitoMatch(true, "ntp")
        return IncognitoMatch(false, null)
    }

    /**
     * True for framework/SystemUI/IME/consent dialog windows that must never be
     * covered by a Guardrail overlay — even during lockdown, the user needs the
     * shade, keyguard, keyboards, and VPN/permission/installer dialogs to work.
     */
    fun isNonAppSystemWindow(pkg: String, defaultImePackage: String? = null): Boolean {
        val lower = pkg.lowercase()
        if (lower == "android" || lower == "com.android.systemui") return true
        val ime = defaultImePackage?.lowercase()
        if (ime != null && ime.isNotEmpty() && lower == ime) return true
        if (SYSTEM_WINDOW_MARKERS.any { lower.contains(it) }) return true
        return IME_WINDOW_MARKERS.any { lower.contains(it) }
    }

    /** True only for Guardrail's own App Info details screen, never other Settings pages. */
    fun shouldProtectSettingsScreen(
        className: String?,
        eventTexts: List<String>,
        windowTexts: List<String>,
        appLabel: String,
        packageName: String
    ): Boolean = FocusPolicyEngine.isAppInfoScreen(
        className,
        eventTexts + windowTexts,
        appLabel,
        packageName
    )

    /** Fast predicate for clearing overlay state when foreground moves to [pkg]. */
    fun shouldClearOverlayForForeground(
        pkg: String,
        foregroundGatedPackage: String?,
        overlayReason: String?,
        overlayTarget: String?,
        guardrailPackage: String = GUARDRAIL_PACKAGE
    ): Boolean {
        if (pkg == guardrailPackage) return true
        if (overlayTarget != null && overlayTarget != pkg) return true
        return overlayReason != null && overlayTarget == pkg && foregroundGatedPackage != pkg
    }

    /**
     * Pure transition for the service's overlay state machine (Incognito is a
     * transient Home kick + Toast and never shown as an overlay).
     */
    fun resolveOverlayTransition(
        state: OverlayState,
        pkg: String,
        gated: Boolean,
        reason: String?,
        guardrailPackage: String = GUARDRAIL_PACKAGE
    ): OverlayTransition = when {
        pkg == guardrailPackage -> OverlayTransition(
            action = OverlayAction.DISMISS,
            state = OverlayState(),
            clearForegroundGate = true
        )
        gated && reason != null -> OverlayTransition(
            action = OverlayAction.SHOW,
            state = OverlayState(pkg, pkg, reason)
        )
        state.overlayTarget != null -> OverlayTransition(
            action = OverlayAction.DISMISS,
            state = OverlayState(foregroundGatedPackage = if (gated) pkg else null),
            clearForegroundGate = !gated
        )
        else -> OverlayTransition(
            action = OverlayAction.KEEP,
            state = OverlayState(foregroundGatedPackage = if (gated) pkg else null)
        )
    }
}
