package dev.fidelco.guardrail

import dev.fidelco.guardrail.ServicePolicy.IncognitoMatch
import dev.fidelco.guardrail.ServicePolicy.OverlayAction
import dev.fidelco.guardrail.ServicePolicy.OverlayState
import dev.fidelco.guardrail.core.FocusPolicyEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServicePolicyTest {

    // ---- Incognito signals ----

    @Test
    fun incognitoBadgeViewIdIsTrusted() {
        assertEquals(
            IncognitoMatch(true, "id=com.android.chrome:id/incognito_badge"),
            ServicePolicy.isIncognitoSignal("com.android.chrome:id/incognito_badge", null)
        )
        assertEquals(
            IncognitoMatch(true, "id=com.android.chrome:id/incognito"),
            ServicePolicy.isIncognitoSignal("com.android.chrome:id/incognito", "New tab")
        )
    }

    @Test
    fun incognitoNewTabHeadingMatchesCurlyAndStraightApostrophe() {
        assertEquals(
            IncognitoMatch(true, "ntp"),
            ServicePolicy.isIncognitoSignal(null, "You\u2019ve gone Incognito")
        )
        assertEquals(
            IncognitoMatch(true, "ntp"),
            ServicePolicy.isIncognitoSignal(null, "You've gone incognito")
        )
        assertTrue(FocusPolicyEngine.isChromeIncognitoText("You\u2019ve gone Incognito"))
        assertTrue(FocusPolicyEngine.isChromeIncognitoText("You've gone Incognito"))
    }

    @Test
    fun contentDescriptionMenuTextAndActionIdsNeverMatch() {
        // The verified normal-Chrome false positive: pre-inflated overflow menu.
        assertFalse(FocusPolicyEngine.isChromeIncognitoText("New Incognito tab"))
        assertEquals(
            IncognitoMatch(false, null),
            ServicePolicy.isIncognitoSignal(null, "New Incognito tab")
        )
        assertEquals(
            IncognitoMatch(false, null),
            ServicePolicy.isIncognitoSignal("com.android.chrome:id/new_incognito_tab", null)
        )
        assertEquals(
            IncognitoMatch(false, null),
            ServicePolicy.isIncognitoSignal("com.android.chrome:id/menu_item_incognito", "New Incognito tab")
        )
        assertEquals(
            IncognitoMatch(false, null),
            ServicePolicy.isIncognitoSignal("com.android.chrome:id/shortcut_open_incognito_tab", null)
        )
        assertEquals(
            IncognitoMatch(false, null),
            ServicePolicy.isIncognitoSignal("com.android.chrome:id/open_incognito_tab", null)
        )
    }

    @Test
    fun nullsAndNormalChromeTextsDoNotMatch() {
        assertEquals(IncognitoMatch(false, null), ServicePolicy.isIncognitoSignal(null, null))
        assertEquals(IncognitoMatch(false, null), ServicePolicy.isIncognitoSignal("", ""))
        assertEquals(
            IncognitoMatch(false, null),
            ServicePolicy.isIncognitoSignal("com.android.chrome:id/toolbar", "Search or type web address")
        )
        assertEquals(
            IncognitoMatch(false, null),
            ServicePolicy.isIncognitoSignal(null, "New tab")
        )
    }

    // ---- Settings self-protection ----

    @Test
    fun accessibilitySettingsWithGuardrailTitleIsNotProtected() {
        assertFalse(
            ServicePolicy.shouldProtectSettingsScreen(
                "com.android.settings.SubSettings",
                listOf("Guardrail", "Use Guardrail", "Accessibility"),
                emptyList(),
                "Guardrail",
                "dev.fidelco.guardrail"
            )
        )
    }

    @Test
    fun installedAppDetailsAndColorOsSubSettingsAreProtected() {
        assertTrue(
            ServicePolicy.shouldProtectSettingsScreen(
                "com.android.settings.applications.InstalledAppDetails",
                listOf("Guardrail", "Force stop", "Uninstall"),
                emptyList(),
                "Guardrail",
                "dev.fidelco.guardrail"
            )
        )
        assertTrue(
            ServicePolicy.shouldProtectSettingsScreen(
                "com.android.settings.SubSettings",
                listOf("Guardrail"),
                listOf("Force stop", "Uninstall", "Guardrail"),
                "Guardrail",
                "dev.fidelco.guardrail"
            )
        )
    }

    @Test
    fun batterySettingsWithGuardrailLabelIsNotProtected() {
        assertFalse(
            ServicePolicy.shouldProtectSettingsScreen(
                "com.android.settings.SubSettings",
                listOf("Guardrail", "Battery"),
                emptyList(),
                "Guardrail",
                "dev.fidelco.guardrail"
            )
        )
    }

    // ---- Non-app system windows (lockdown exemptions) ----

    @Test
    fun systemFrameworkAndDialogPackagesAreExempt() {
        assertTrue(ServicePolicy.isNonAppSystemWindow("android"))
        assertTrue(ServicePolicy.isNonAppSystemWindow("com.android.systemui"))
        assertTrue(ServicePolicy.isNonAppSystemWindow("com.google.android.permissioncontroller"))
        assertTrue(ServicePolicy.isNonAppSystemWindow("com.android.permissioncontroller"))
        assertTrue(ServicePolicy.isNonAppSystemWindow("com.android.packageinstaller"))
        assertTrue(ServicePolicy.isNonAppSystemWindow("com.google.android.packageinstaller"))
        assertTrue(ServicePolicy.isNonAppSystemWindow("com.android.vpndialogs"))
    }

    @Test
    fun imeAndKeyboardPackagesAreExempt() {
        assertTrue(ServicePolicy.isNonAppSystemWindow("com.google.android.inputmethod.latin"))
        assertTrue(ServicePolicy.isNonAppSystemWindow("com.samsung.android.honeyboard"))
        assertTrue(ServicePolicy.isNonAppSystemWindow("com.example.custom.keyboard"))
        assertTrue(
            ServicePolicy.isNonAppSystemWindow(
                "com.example.swiftime",
                defaultImePackage = "com.example.swiftime"
            )
        )
        assertTrue(
            ServicePolicy.isNonAppSystemWindow(
                "com.touchtype.swiftkey",
                defaultImePackage = "com.touchtype.swiftkey"
            )
        )
        assertTrue(
            ServicePolicy.isNonAppSystemWindow(
                "com.example.custom.ime.provider",
                defaultImePackage = "com.example.custom.ime.provider"
            )
        )
    }

    @Test
    fun realUserAppsAndRecoveryPackagesAreNeverExempt() {
        val negatives = listOf(
            "com.google.android.youtube",
            "com.android.chrome",
            "com.android.settings",
            "app.olauncher",
            "dev.fidelco.guardrail",
            "com.instagram.android",
            "com.android.deskclock"
        )
        negatives.forEach { pkg ->
            assertFalse("unexpected exemption for $pkg", ServicePolicy.isNonAppSystemWindow(pkg))
        }
        assertFalse(
            ServicePolicy.isNonAppSystemWindow(
                "com.google.android.youtube",
                defaultImePackage = "com.google.android.inputmethod.latin"
            )
        )
    }

    // ---- Overlay lifecycle ----

    @Test
    fun clearingOverlayForHomeRecoveryAndOwnSettings() {
        val gated = "com.google.android.youtube"
        val home = "com.android.launcher3"
        assertTrue(
            ServicePolicy.shouldClearOverlayForForeground(
                home, gated, "window", gated
            )
        )
        assertTrue(
            ServicePolicy.shouldClearOverlayForForeground(
                "dev.fidelco.guardrail", gated, "window", gated
            )
        )
        assertFalse(
            ServicePolicy.shouldClearOverlayForForeground(
                gated, gated, "window", gated
            )
        )
        assertFalse(
            ServicePolicy.shouldClearOverlayForForeground(
                home, null, null, null
            )
        )
        assertTrue(
            ServicePolicy.shouldClearOverlayForForeground(
                gated, home, "window", gated
            )
        )
    }

    @Test
    fun gatedAppToRecoveryDismissesOverlayAndClearsForegroundGate() {
        val youtube = "com.google.android.youtube"
        val t = ServicePolicy.resolveOverlayTransition(
            OverlayState(youtube, youtube, "window"),
            pkg = "com.android.launcher3",
            gated = false,
            reason = null
        )
        assertEquals(OverlayAction.DISMISS, t.action)
        assertTrue(t.clearForegroundGate)
        assertNull(t.state.overlayTarget)
        assertNull(t.state.overlayReason)
        assertNull(t.state.foregroundGatedPackage)
    }

    @Test
    fun gatedAppToOwnGuardrailSettingsKeepsOverlayDismissed() {
        val youtube = "com.google.android.youtube"
        val t = ServicePolicy.resolveOverlayTransition(
            OverlayState(youtube, youtube, "window"),
            pkg = "dev.fidelco.guardrail",
            gated = false,
            reason = null
        )
        assertEquals(OverlayAction.DISMISS, t.action)
        assertTrue(t.clearForegroundGate)
        assertEquals(OverlayState(), t.state)
    }

    @Test
    fun switchingBetweenGatedAppsUpdatesOverlayTarget() {
        val a = "com.google.android.youtube"
        val b = "com.instagram.android"
        val t = ServicePolicy.resolveOverlayTransition(
            OverlayState(a, a, "window"),
            pkg = b,
            gated = true,
            reason = "window"
        )
        assertEquals(OverlayAction.SHOW, t.action)
        assertFalse(t.clearForegroundGate)
        assertEquals(OverlayState(b, b, "window"), t.state)
    }

    @Test
    fun timeLimitExpiryInsideForegroundAppReblocksWithNewReason() {
        val youtube = "com.google.android.youtube"
        val afterBypass = ServicePolicy.resolveOverlayTransition(
            OverlayState(youtube, null, null),
            pkg = youtube,
            gated = true,
            reason = "limit"
        )
        assertEquals(OverlayAction.SHOW, afterBypass.action)
        assertEquals(OverlayState(youtube, youtube, "limit"), afterBypass.state)

        val reasonChange = ServicePolicy.resolveOverlayTransition(
            OverlayState(youtube, youtube, "window"),
            pkg = youtube,
            gated = true,
            reason = "limit"
        )
        assertEquals(OverlayAction.SHOW, reasonChange.action)
        assertEquals(OverlayState(youtube, youtube, "limit"), reasonChange.state)
    }

    @Test
    fun recoveryPackageWithoutOverlayKeepsStateClean() {
        val t = ServicePolicy.resolveOverlayTransition(
            OverlayState(),
            pkg = "com.android.settings",
            gated = false,
            reason = null
        )
        assertEquals(OverlayAction.KEEP, t.action)
        assertEquals(OverlayState(), t.state)
    }
}
