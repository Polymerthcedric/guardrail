package dev.fidelco.guardrail

import dev.fidelco.guardrail.core.CatalogApp
import dev.fidelco.guardrail.core.HomeEntry
import dev.fidelco.guardrail.core.LauncherCatalog
import dev.fidelco.guardrail.core.RawUsageEvent
import dev.fidelco.guardrail.core.UsageAggregator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageAndLauncherTest {

    @Test
    fun aggregatorTracksPerActivityAndClampsAcrossMidnight() {
        val dayStart = 1_000_000L
        val now = dayStart + 600_000L // +10m
        val events = listOf(
            // Started 5m before midnight, stopped 3m after midnight -> 3m today.
            RawUsageEvent("com.app.a", "Main", dayStart - 300_000L, true),
            RawUsageEvent("com.app.a", "Main", dayStart + 180_000L, false),
            // Overlapping activity inside com.app.b should not close Main early.
            RawUsageEvent("com.app.b", "Main", dayStart + 60_000L, true),
            RawUsageEvent("com.app.b", "Dialog", dayStart + 120_000L, true),
            RawUsageEvent("com.app.b", "Dialog", dayStart + 150_000L, false),
            RawUsageEvent("com.app.b", "Main", dayStart + 240_000L, false),
            // Excluded package ignored.
            RawUsageEvent("com.android.systemui", "Panel", dayStart + 10_000L, true)
        )
        val result = UsageAggregator.aggregate(events, dayStart, now, setOf("com.android.systemui"))
        assertEquals(180_000L, result["com.app.a"])
        assertEquals(210_000L, result["com.app.b"])
        assertFalse(result.containsKey("com.android.systemui"))
        assertEquals("3m", UsageAggregator.formatDuration(180_000L))
        assertEquals("1h 05m", UsageAggregator.formatDuration(65 * 60_000L))
    }

    @Test
    fun launcherCatalogGroupsFoldersRenamesAndHidesApps() {
        val apps = listOf(
            CatalogApp("com.app.notes", "Notes", customLabel = "Scratchpad", isPinned = true),
            CatalogApp("com.app.bank", "Bank", folderName = "Finance"),
            CatalogApp("com.app.wallet", "Wallet", folderName = "Finance"),
            CatalogApp("com.app.secret", "Secret", isHidden = true, isPinned = true)
        )
        val home = LauncherCatalog.buildHomeEntries(apps, listOf("com.app.notes", "com.app.secret"))
        assertEquals(2, home.size)
        val folder = home[0] as HomeEntry.Folder
        assertEquals("Finance", folder.name)
        assertEquals(2, folder.apps.size)
        val pinned = home[1] as HomeEntry.App
        assertEquals("Scratchpad", pinned.app.displayLabel)

        val drawerNoHidden = LauncherCatalog.buildDrawerApps(apps, "", includeHidden = false)
        assertTrue(drawerNoHidden.none { it.packageName == "com.app.secret" })
        val drawerByFolder = LauncherCatalog.buildDrawerApps(apps, "finance", includeHidden = false)
        assertEquals(2, drawerByFolder.size)
        val drawerWithHidden = LauncherCatalog.buildDrawerApps(apps, "secret", includeHidden = true)
        assertEquals(1, drawerWithHidden.size)
    }
}
