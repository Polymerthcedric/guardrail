package dev.fidelco.guardrail

import dev.fidelco.guardrail.core.AccessDecision
import dev.fidelco.guardrail.core.BlockReason
import dev.fidelco.guardrail.core.ClockTamperState
import dev.fidelco.guardrail.core.EmergencyState
import dev.fidelco.guardrail.core.FocusPolicyEngine
import dev.fidelco.guardrail.core.TimeWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class FocusPolicyEngineTest {

    @Test
    fun lockdownObservesAllPackages() {
        val restricted = setOf("com.google.android.youtube")
        val recovery = setOf("com.android.settings")
        val browsers = setOf("com.android.chrome")
        assertNull(FocusPolicyEngine.packagesToObserve(restricted, recovery, browsers, lockdownActive = true))
        assertEquals(
            restricted + recovery + browsers,
            FocusPolicyEngine.packagesToObserve(restricted, recovery, browsers, lockdownActive = false)
        )
    }

    @Test
    fun overnightWindowWrapsAroundMidnight() {
        val windDown = listOf(TimeWindow(22 * 60, 7 * 60))
        assertTrue(FocusPolicyEngine.isWindowActive(windDown, LocalTime.of(23, 30)))
        assertTrue(FocusPolicyEngine.isWindowActive(windDown, LocalTime.of(6, 59)))
        assertFalse(FocusPolicyEngine.isWindowActive(windDown, LocalTime.of(7, 0)))
        assertFalse(FocusPolicyEngine.isWindowActive(windDown, LocalTime.of(15, 0)))
    }

    @Test
    fun windowSerializationRoundTripsAndPreservesOff() {
        assertEquals(FocusPolicyEngine.WIN_OFF, FocusPolicyEngine.serializeWindows(emptyList()))
        assertTrue(FocusPolicyEngine.parseWindows(FocusPolicyEngine.WIN_OFF).isEmpty())
        assertEquals(FocusPolicyEngine.DEFAULT_WINDOWS, FocusPolicyEngine.parseWindows(null))
        val custom = listOf(TimeWindow(8 * 60, 12 * 60), TimeWindow(22 * 60, 6 * 60))
        val encoded = FocusPolicyEngine.serializeWindows(custom)
        assertEquals(custom, FocusPolicyEngine.parseWindows(encoded))
        assertTrue(FocusPolicyEngine.parseWindows("bad,1500-100,60-60").isEmpty())
    }

    @Test
    fun serializeWindowsStartEqualsEndOnlyProducesOffNotDefault() {
        val encoded = FocusPolicyEngine.serializeWindows(listOf(TimeWindow(100, 100)))
        assertEquals(FocusPolicyEngine.WIN_OFF, encoded)
        assertTrue(FocusPolicyEngine.parseWindows(encoded).isEmpty())
    }

    @Test
    fun serializeWindowsOutOfRangeProducesOffNotDefault() {
        val invalid = listOf(
            TimeWindow(-1, 50),
            TimeWindow(60, 1440),
            TimeWindow(1440, 1500),
            TimeWindow(-20, -5),
            TimeWindow(2000, 2100)
        )
        assertEquals(FocusPolicyEngine.WIN_OFF, FocusPolicyEngine.serializeWindows(invalid))
        assertTrue(FocusPolicyEngine.parseWindows(FocusPolicyEngine.serializeWindows(invalid)).isEmpty())
    }

    @Test
    fun serializeWindowsMixedValidAndInvalidKeepsOnlyValidWindows() {
        val mixed = listOf(
            TimeWindow(100, 100),
            TimeWindow(-5, 60),
            TimeWindow(600, 720),
            TimeWindow(2000, 100),
            TimeWindow(600, 720), // duplicate
            TimeWindow(1320, 30)
        )
        val encoded = FocusPolicyEngine.serializeWindows(mixed)
        assertEquals("600-720,1320-30", encoded)
        assertEquals(
            listOf(TimeWindow(600, 720), TimeWindow(1320, 30)),
            FocusPolicyEngine.parseWindows(encoded)
        )
    }

    @Test
    fun serializeWindowsRoundTripsDefaultCustomAndMixedDefault() {
        assertEquals(
            FocusPolicyEngine.DEFAULT_WINDOWS,
            FocusPolicyEngine.parseWindows(FocusPolicyEngine.serializeWindows(FocusPolicyEngine.DEFAULT_WINDOWS))
        )
        assertEquals(
            FocusPolicyEngine.WIN_DEFAULT,
            FocusPolicyEngine.serializeWindows(listOf(TimeWindow(100, 100), TimeWindow(420, 1140)))
        )
        assertEquals(
            FocusPolicyEngine.DEFAULT_WINDOWS,
            FocusPolicyEngine.parseWindows(FocusPolicyEngine.serializeWindows(listOf(TimeWindow(100, 100), TimeWindow(420, 1140))))
        )
        val custom = listOf(TimeWindow(22 * 60, 7 * 60), TimeWindow(8 * 60, 9 * 60))
        assertEquals(custom, FocusPolicyEngine.parseWindows(FocusPolicyEngine.serializeWindows(custom)))
    }

    @Test
    fun evaluatePrioritizesLockdownWindowUsageLimitAndDelay() {
        val recovery = setOf("com.android.settings")
        val restricted = setOf("com.google.android.youtube")
        val defaultWin = FocusPolicyEngine.DEFAULT_WINDOWS

        // Recovery package is always allowed even during lockdown.
        assertEquals(
            AccessDecision.Allow,
            FocusPolicyEngine.evaluate(
                "com.android.settings", restricted, recovery, defaultWin, 0, 0, true,
                lockdownActive = true, strictMode = true, bypassActive = false,
                mindfulDelaySeconds = 10, now = LocalTime.of(10, 0), includeMindfulDelay = true
            )
        )

        // Lockdown blocks non-restricted app even with bypass flag set.
        assertEquals(
            AccessDecision.Block(BlockReason.LOCKDOWN),
            FocusPolicyEngine.evaluate(
                "com.example.game", restricted, recovery, emptyList(), 0, 0, true,
                lockdownActive = true, strictMode = false, bypassActive = true,
                mindfulDelaySeconds = 0, now = LocalTime.of(10, 0)
            )
        )

        // Bypass allows restricted app during window when not strict/lockdown.
        assertEquals(
            AccessDecision.Allow,
            FocusPolicyEngine.evaluate(
                "com.google.android.youtube", restricted, recovery, defaultWin, 0, 0, true,
                lockdownActive = false, strictMode = false, bypassActive = true,
                mindfulDelaySeconds = 10, now = LocalTime.of(10, 0), includeMindfulDelay = true
            )
        )

        // Usage limit without usage access returns USAGE_ACCESS.
        assertEquals(
            AccessDecision.Block(BlockReason.USAGE_ACCESS),
            FocusPolicyEngine.evaluate(
                "com.google.android.youtube", restricted, recovery, emptyList(), 30, 0, false,
                lockdownActive = false, strictMode = false, bypassActive = false,
                mindfulDelaySeconds = 0, now = LocalTime.of(20, 0)
            )
        )

        // Mindful delay fires in launcher mode when allowed otherwise.
        assertEquals(
            AccessDecision.MindfulDelay(10),
            FocusPolicyEngine.evaluate(
                "com.google.android.youtube", restricted, recovery, emptyList(), 30, 10 * 60_000L, true,
                lockdownActive = false, strictMode = false, bypassActive = false,
                mindfulDelaySeconds = 10, now = LocalTime.of(20, 0), includeMindfulDelay = true
            )
        )
    }

    @Test
    fun domainMatchingRespectsBoundariesAndParsesComments() {
        val list = FocusPolicyEngine.parseDomainList(
            """
            # comment line
            YouTube.com.
            reddit.com # inline comment
            invalid line with spaces
            """.trimIndent()
        )
        assertEquals(setOf("youtube.com", "reddit.com"), list)
        assertTrue(FocusPolicyEngine.domainBlocked("m.youtube.com.", list))
        assertTrue(FocusPolicyEngine.domainBlocked("YOUTUBE.COM", list))
        assertFalse(FocusPolicyEngine.domainBlocked("notyoutube.com", list))
    }

    @Test
    fun emergencyBudgetDoesNotRefillOnBackwardDateShift() {
        val day2 = LocalDate.of(2026, 12, 28)
        val day1 = LocalDate.of(2026, 12, 27)
        val day3 = LocalDate.of(2026, 12, 29)
        val initial = EmergencyState(day2.toString(), 1)

        // Moving clock backward to day1 keeps budget at 1.
        assertEquals(1, FocusPolicyEngine.reconcileEmergencies(initial, day1).left)
        val (afterConsume, ok) = FocusPolicyEngine.consumeEmergency(initial, day1)
        assertTrue(ok)
        assertEquals(0, afterConsume.left)
        assertFalse(FocusPolicyEngine.consumeEmergency(afterConsume, day1).second)

        // Advancing past day2 refills to max daily.
        assertEquals(FocusPolicyEngine.EMERGENCY_DAILY, FocusPolicyEngine.reconcileEmergencies(afterConsume, day3).left)
    }

    @Test
    fun clockTamperLocksAutoHealsAndEnforcesManualCooldown() {
        val t0 = 1_000_000_000L
        val u0 = 10_000L
        val anchored = FocusPolicyEngine.evaluateClockTamper(ClockTamperState(null, null, false, null), t0, u0)
        assertFalse(anchored.lockdown)

        // Jump wall clock forward 5 minutes -> lockdown triggered.
        val tampered = FocusPolicyEngine.evaluateClockTamper(anchored, t0 + 300_000L, u0 + 1_000L)
        assertTrue(tampered.lockdown)
        assertTrue(FocusPolicyEngine.manualClearCooldownRemainingMs(tampered.lockdownSinceMs, t0 + 360_000L) > 0L)
        assertEquals(0L, FocusPolicyEngine.manualClearCooldownRemainingMs(tampered.lockdownSinceMs, t0 + 700_000L))

        // Clock restored back in sync -> auto-clears lockdown.
        val healed = FocusPolicyEngine.evaluateClockTamper(tampered, t0 + 5_000L, u0 + 5_000L)
        assertFalse(healed.lockdown)
        assertNull(healed.lockdownSinceMs)

        // Reboot while locked preserves lockdown.
        val afterReboot = FocusPolicyEngine.evaluateClockTamper(tampered, t0 + 400_000L, 500L)
        assertTrue(afterReboot.lockdown)
    }

    @Test
    fun nextTransitionFindsSoonestBoundaryIncludingNextDay() {
        val now = LocalDateTime.of(2026, 12, 28, 19, 0)
        val next = FocusPolicyEngine.nextTransition(listOf(FocusPolicyEngine.DEFAULT_WINDOWS), now)
        assertEquals(LocalDateTime.of(2026, 12, 29, 7, 0), next)
        assertNull(FocusPolicyEngine.nextTransition(emptyList(), now))
    }

    @Test
    fun appInfoCheckAvoidsAccessibilitySettingsFalsePositive() {
        assertFalse(
            FocusPolicyEngine.isAppInfoScreen(
                "com.android.settings.SubSettings",
                listOf("Guardrail", "Use Guardrail", "Accessibility"),
                "Guardrail",
                "dev.fidelco.guardrail"
            )
        )
        assertTrue(
            FocusPolicyEngine.isAppInfoScreen(
                "com.android.settings.applications.InstalledAppDetails",
                listOf("Guardrail", "Force stop", "Uninstall"),
                "Guardrail",
                "dev.fidelco.guardrail"
            )
        )
    }

    @Test
    fun chromeIncognitoMatchesCurlyAndStraightApostrophe() {
        assertTrue(FocusPolicyEngine.isChromeIncognitoText("You\u2019ve gone Incognito"))
        assertTrue(FocusPolicyEngine.isChromeIncognitoText("You've gone Incognito"))
        assertFalse(FocusPolicyEngine.isChromeIncognitoText("New Incognito tab"))
    }
}
