package dev.fidelco.guardrail

import dev.fidelco.guardrail.core.WallpaperPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class WallpaperPolicyTest {

    @Test
    fun rotationIsDeterministicAndAdvancesOncePerDay() {
        val day = LocalDate.of(2026, 12, 28)
        val first = WallpaperPolicy.indexForDay(day)
        assertEquals(Math.floorMod(day.toEpochDay(), WallpaperPolicy.COUNT), first)
        assertEquals((first + 1) % WallpaperPolicy.COUNT, WallpaperPolicy.indexForDay(day.plusDays(1)))
        assertEquals(first, WallpaperPolicy.indexForDay(day.plusDays(WallpaperPolicy.COUNT.toLong())))
        assertEquals(first, WallpaperPolicy.indexForDay(day))
    }

    @Test
    fun epochNegativeDaysStayInRange() {
        val day = LocalDate.of(1960, 1, 1)
        val idx = WallpaperPolicy.indexForDay(day)
        assertTrue(idx in 0 until WallpaperPolicy.COUNT)
        assertEquals(idx, WallpaperPolicy.indexForDay(day.plusDays(WallpaperPolicy.COUNT.toLong())))
    }

    @Test
    fun fileNamesMatchBundledAssetsAndWrapAround() {
        assertEquals(7, WallpaperPolicy.allFiles().size)
        assertEquals("cappuccino_01.webp", WallpaperPolicy.fileName(0))
        assertEquals("cappuccino_07.webp", WallpaperPolicy.fileName(6))
        assertEquals("cappuccino_01.webp", WallpaperPolicy.fileName(7))
        assertEquals("Cappuccino 03", WallpaperPolicy.label(2))
        assertEquals(0, WallpaperPolicy.nextIndex(WallpaperPolicy.COUNT - 1))
    }

    @Test
    fun overrideWinsOnlyWhenInRange() {
        val day = LocalDate.of(2026, 12, 28)
        assertEquals(3, WallpaperPolicy.effectiveIndex(3, day))
        assertEquals(WallpaperPolicy.indexForDay(day), WallpaperPolicy.effectiveIndex(null, day))
        assertEquals(WallpaperPolicy.indexForDay(day), WallpaperPolicy.effectiveIndex(-1, day))
        assertEquals(WallpaperPolicy.indexForDay(day), WallpaperPolicy.effectiveIndex(99, day))
    }
}
