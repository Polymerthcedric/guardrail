package dev.fidelco.guardrail

import dev.fidelco.guardrail.core.FocusMode
import dev.fidelco.guardrail.core.FocusModeBaseline
import dev.fidelco.guardrail.core.FocusModes
import dev.fidelco.guardrail.core.FocusPolicyEngine
import dev.fidelco.guardrail.core.TimeWindow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusModesTest {

    @Test
    fun serializationRoundTripsCustomModes() {
        val modes = listOf(
            FocusMode("m1", "Study block", 9 * 60, 17 * 60, setOf("com.a", "com.b")),
            FocusMode("m2", "Evening wind-down", 22 * 60, 7 * 60, setOf("com.c"))
        )
        val raw = FocusModes.serialize(modes)
        val parsed = FocusModes.parse(raw)
        assertEquals(modes, parsed)
        assertEquals("09:00", FocusModes.hhmm(parsed[0].startMin))
        assertEquals("17:00", FocusModes.hhmm(parsed[0].endMin))
        assertEquals("Study block · 09:00–17:00 · 2 apps", FocusModes.describe(parsed[0]))
    }

    @Test
    fun malformedLinesAreIgnoredAndNamesAreSanitized() {
        val raw = listOf(
            FocusModes.serialize(listOf(FocusMode("m1", "Bad\tname", 540, 1020, setOf("com.a", "com.b")))),
            "bad\tline",
            "m2\tZero\t540\t540\tcom.a",
            "m3\tOut\t-1\t100\tcom.a"
        ).joinToString("\n")
        val parsed = FocusModes.parse(raw)
        assertEquals(1, parsed.size)
        assertEquals("Bad name", parsed[0].name)
        assertEquals(setOf("com.a", "com.b"), parsed[0].packages)
    }

    @Test
    fun applyingModeWindowsUnblocksAppsOutsideSelection() {
        val restricted = setOf("com.a", "com.b", "com.c")
        val mode = FocusMode("m1", "Study", 540, 1020, setOf("com.a", "com.c"))
        val map = FocusModes.windowsForMode(mode, restricted)
        val expected = TimeWindow(540, 1020)
        assertEquals(listOf(expected), map["com.a"])
        assertEquals(emptyList<TimeWindow>(), map["com.b"])
        assertEquals(listOf(expected), map["com.c"])
        assertEquals(
            "9:00\u201317:00",
            FocusPolicyEngine.describeWindows(FocusPolicyEngine.parseWindows(
                FocusPolicyEngine.serializeWindows(map.getValue("com.a"))
            ))
        )
        assertTrue(FocusPolicyEngine.isWindowActive(map.getValue("com.a"), java.time.LocalTime.of(12, 0)))
    }

    @Test
    fun baselineRoundTripPreservesMissingDefaultOffAndCustomWindows() {
        val baseline = FocusModeBaseline(
            restrictedPackages = setOf("com.social", "com.video"),
            rawWindows = mapOf(
                "com.social" to "420-1140",
                "com.video" to "OFF",
                "com.notes" to null,
                "com.browser" to ""
            )
        )

        assertEquals(baseline, FocusModes.parseBaseline(FocusModes.serializeBaseline(baseline)))
    }

    @Test
    fun extendedBaselineKeepsOriginalWindowsAndCapturesNewPackages() {
        val original = FocusModeBaseline(
            restrictedPackages = setOf("com.social"),
            rawWindows = mapOf("com.social" to "420-1140")
        )
        val extended = FocusModes.extendBaseline(
            original,
            mapOf("com.social" to "OFF", "com.newapp" to null)
        )

        assertEquals("420-1140", extended.rawWindows["com.social"])
        assertTrue(extended.rawWindows.containsKey("com.newapp"))
        assertEquals(null, extended.rawWindows["com.newapp"])
        assertEquals(original.restrictedPackages, extended.restrictedPackages)
    }

    @Test
    fun onlyDeletingTheActiveModeRestoresItsBaseline() {
        assertTrue(FocusModes.shouldRestoreBaselineOnDelete("m1", "m1"))
        assertFalse(FocusModes.shouldRestoreBaselineOnDelete("m1", "m2"))
        assertFalse(FocusModes.shouldRestoreBaselineOnDelete(null, "m1"))
    }
}
