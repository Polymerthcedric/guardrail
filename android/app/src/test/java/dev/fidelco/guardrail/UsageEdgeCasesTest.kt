package dev.fidelco.guardrail

import dev.fidelco.guardrail.core.RawUsageEvent
import dev.fidelco.guardrail.core.UsageAggregator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageEdgeCasesTest {

    @Test
    fun duplicateForegroundWhileOpenDoesNotResetStartTime() {
        val dayStart = 1_000_000L
        val now = dayStart + 600_000L
        val events = listOf(
            RawUsageEvent("com.app", "Main", dayStart + 10_000L, true),
            RawUsageEvent("com.app", "Main", dayStart + 50_000L, true), // duplicate resume
            RawUsageEvent("com.app", "Main", dayStart + 90_000L, true), // duplicate resume
            RawUsageEvent("com.app", "Main", dayStart + 100_000L, false)
        )
        val result = UsageAggregator.aggregate(events, dayStart, now, emptySet())
        assertEquals(90_000L, result["com.app"])
    }

    @Test
    fun outOfOrderTimestampsAreHandledBySorting() {
        val dayStart = 1_000_000L
        val now = dayStart + 1_000_000L
        val events = listOf(
            // Close arrives before open in list order.
            RawUsageEvent("com.a", "Main", dayStart + 200_000L, false),
            RawUsageEvent("com.b", "Main", dayStart + 400_000L, false),
            RawUsageEvent("com.b", "Main", dayStart + 100_000L, true),
            RawUsageEvent("com.a", "Main", dayStart + 50_000L, true),
            // Duplicate resume earlier in time, shuffled last.
            RawUsageEvent("com.a", "Main", dayStart + 80_000L, true)
        )
        val result = UsageAggregator.aggregate(events, dayStart, now, emptySet())
        assertEquals(150_000L, result["com.a"])
        assertEquals(300_000L, result["com.b"])
    }

    @Test
    fun eventsSpanningDayStartClampToDayStartAndPreMidnightSessionsIgnored() {
        val dayStart = 10_000_000L
        val now = dayStart + 600_000L
        val events = listOf(
            // Closed after midnight: only post-midnight portion counts.
            RawUsageEvent("com.span", "Main", dayStart - 300_000L, true),
            RawUsageEvent("com.span", "Main", dayStart + 120_000L, false),
            // Still open past midnight.
            RawUsageEvent("com.overnight", "Main", dayStart - 900_000L, true),
            // Started and closed entirely before midnight.
            RawUsageEvent("com.yesterday", "Main", dayStart - 400_000L, true),
            RawUsageEvent("com.yesterday", "Main", dayStart - 50_000L, false),
            // Closed exactly at midnight -> zero delta ignored.
            RawUsageEvent("com.exact", "Main", dayStart - 60_000L, true),
            RawUsageEvent("com.exact", "Main", dayStart, false)
        )
        val result = UsageAggregator.aggregate(events, dayStart, now, emptySet())
        assertEquals(120_000L, result["com.span"])
        assertEquals(600_000L, result["com.overnight"])
        assertFalse(result.containsKey("com.yesterday"))
        assertFalse(result.containsKey("com.exact"))
    }

    @Test
    fun multipleActivitiesOfSameAppOpenSimultaneouslySumProperly() {
        val dayStart = 1_000_000L
        val now = dayStart + 500_000L
        val events = listOf(
            RawUsageEvent("com.multi", "Main", dayStart + 10_000L, true),
            RawUsageEvent("com.multi", "Detail", dayStart + 20_000L, true),
            RawUsageEvent("com.multi", "Dialog", dayStart + 30_000L, true),
            RawUsageEvent("com.multi", "Detail", dayStart + 50_000L, false), // 30_000
            RawUsageEvent("com.multi", "Dialog", dayStart + 45_000L, false), // 15_000
            // Main still open at nowMs: 500_000 - 10_000 = 490_000
            RawUsageEvent("com.other", "Main", dayStart + 100_000L, true),
            RawUsageEvent("com.other", "Settings", dayStart + 120_000L, true)
        )
        val result = UsageAggregator.aggregate(events, dayStart, now, emptySet())
        assertEquals(30_000L + 15_000L + 490_000L, result["com.multi"])
        // Other package's two open activities: (500k-100k) + (500k-120k)
        assertEquals(400_000L + 380_000L, result["com.other"])
    }

    @Test
    fun appLeftOpenAtNowMsCountedUpToNowMs() {
        val dayStart = 1_000_000L
        val now = dayStart + 300_000L
        val events = listOf(
            RawUsageEvent("com.open", "Main", dayStart + 40_000L, true),
            // Close after nowMs is clamped to nowMs.
            RawUsageEvent("com.futureClose", "Main", dayStart + 50_000L, true),
            RawUsageEvent("com.futureClose", "Main", now + 999_999L, false)
        )
        val result = UsageAggregator.aggregate(events, dayStart, now, emptySet())
        assertEquals(260_000L, result["com.open"])
        assertEquals(250_000L, result["com.futureClose"])
    }

    @Test
    fun negativeOrZeroDeltasAreIgnoredAndBoundsEnforced() {
        val dayStart = 1_000_000L
        val now = dayStart + 200_000L
        val events = listOf(
            // Opened in future relative to nowMs -> clamped end < start -> ignored.
            RawUsageEvent("com.future", "Main", now + 10_000L, true),
            // Zero-length session (open and close at exact same ms).
            RawUsageEvent("com.zero", "Main", dayStart + 10_000L, true),
            RawUsageEvent("com.zero", "Main", dayStart + 10_000L, false),
            // Orphan close with no open session -> ignored.
            RawUsageEvent("com.orphan", "Main", dayStart + 20_000L, false),
            // Excluded package ignored.
            RawUsageEvent("android", "System", dayStart + 10_000L, true),
            RawUsageEvent("android", "System", dayStart + 50_000L, false)
        )
        val result = UsageAggregator.aggregate(events, dayStart, now, setOf("android"))
        assertTrue(result.isEmpty())

        // nowMs <= dayStartMs returns empty map.
        assertTrue(UsageAggregator.aggregate(events, dayStart, dayStart, emptySet()).isEmpty())
        assertTrue(UsageAggregator.aggregate(events, dayStart, dayStart - 1L, emptySet()).isEmpty())

        // Pause/resume cycle with interleaved duplicate closes does not double count.
        val cycle = listOf(
            RawUsageEvent("com.cycle", "Main", dayStart + 10_000L, true),
            RawUsageEvent("com.cycle", "Main", dayStart + 30_000L, false), // 20_000
            RawUsageEvent("com.cycle", "Main", dayStart + 35_000L, false), // ignored duplicate pause
            RawUsageEvent("com.cycle", "Main", dayStart + 50_000L, true),
            RawUsageEvent("com.cycle", "Main", dayStart + 80_000L, false) // +30_000 = 50_000
        )
        assertEquals(50_000L, UsageAggregator.aggregate(cycle, dayStart, now, emptySet())["com.cycle"])
    }
}
