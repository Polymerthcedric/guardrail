package dev.fidelco.guardrail

import dev.fidelco.guardrail.core.WallpaperPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class WallpaperPolicyTest {

    @Test
    fun eachWeekdayHasItsOwnSinWallpaper() {
        val monday = LocalDate.of(2026, 12, 28)
        assertEquals(0, WallpaperPolicy.indexForDay(monday))
        assertEquals(1, WallpaperPolicy.indexForDay(monday.plusDays(1)))
        assertEquals(2, WallpaperPolicy.indexForDay(monday.plusDays(2)))
        assertEquals(3, WallpaperPolicy.indexForDay(monday.plusDays(3)))
        assertEquals(4, WallpaperPolicy.indexForDay(monday.plusDays(4)))
        assertEquals(5, WallpaperPolicy.indexForDay(monday.plusDays(5)))
        assertEquals(6, WallpaperPolicy.indexForDay(monday.plusDays(6)))
        assertEquals(0, WallpaperPolicy.indexForDay(monday.plusDays(7)))
    }

    @Test
    fun epochNegativeDaysStayInRange() {
        val day = LocalDate.of(1960, 1, 1)
        val idx = WallpaperPolicy.indexForDay(day)
        assertTrue(idx in 0 until WallpaperPolicy.COUNT)
        assertEquals(4, idx)
    }

    @Test
    fun fileNamesMatchBundledAssetsAndWrapAround() {
        assertEquals(7, WallpaperPolicy.allFiles().size)
        assertEquals("sin_01.webp", WallpaperPolicy.fileName(0))
        assertEquals("sin_07.webp", WallpaperPolicy.fileName(6))
        assertEquals("sin_01.webp", WallpaperPolicy.fileName(7))
        assertEquals("Wrath", WallpaperPolicy.label(2))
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
