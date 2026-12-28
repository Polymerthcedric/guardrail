package dev.fidelco.guardrail

import dev.fidelco.guardrail.core.BlockReason
import dev.fidelco.guardrail.core.CatalogApp
import dev.fidelco.guardrail.core.HomeEntry
import dev.fidelco.guardrail.core.LauncherCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherCatalogTest {

    @Test
    fun defaultPinnedAvoidsRestrictedAppsAndReturnsUpToFiveUniquePackages() {
        val apps = listOf(
            CatalogApp("com.restricted.phone", "Phone", isRestricted = true),
            CatalogApp("com.restricted.camera", "Camera", isRestricted = true),
            CatalogApp("com.dialer", "Dialer"),
            CatalogApp("com.sms", "Messages"),
            CatalogApp("com.whatsapp", "WhatsApp"),
            CatalogApp("com.notes", "Notes"),
            CatalogApp("com.clock", "Clock"),
            CatalogApp("com.calendar", "Calendar"),
            CatalogApp("com.browser", "Browser")
        )

        val picks = LauncherCatalog.defaultPinned(apps)
        val byPkg = apps.associateBy { it.packageName }

        assertTrue(picks.size <= 5)
        assertEquals(picks.size, picks.toSet().size)
        assertTrue(picks.all { byPkg[it]?.isRestricted == false })
        assertFalse("com.restricted.phone" in picks)
        assertFalse("com.restricted.camera" in picks)
        assertEquals(
            listOf("com.dialer", "com.sms", "com.whatsapp", "com.browser", "com.clock"),
            picks
        )
    }

    @Test
    fun defaultPinnedFallsBackToNonRestrictedAppsAndHandlesEmptyInput() {
        val apps = (0 until 8).map {
            CatalogApp("com.example.tool$it", "Tool $it", isRestricted = it == 0)
        }
        val picks = LauncherCatalog.defaultPinned(apps)
        assertTrue(picks.isNotEmpty())
        assertTrue(picks.size <= 5)
        assertEquals(picks.size, picks.toSet().size)
        assertFalse("com.example.tool0" in picks)
        assertTrue(LauncherCatalog.defaultPinned(emptyList()).isEmpty())
        assertTrue(LauncherCatalog.defaultPinned(apps.map { it.copy(isRestricted = true) }).isEmpty())
    }

    @Test
    fun buildHomeEntriesRespectsMaxPinnedCapForLooseApps() {
        val apps = (0 until 12).map { i ->
            CatalogApp(packageName = "com.app.loose$i", label = "App $i")
        }
        val pinnedOrder = listOf("com.app.loose0") + apps.map { it.packageName }

        val entries = LauncherCatalog.buildHomeEntries(apps, pinnedOrder)
        val loose = entries.filterIsInstance<HomeEntry.App>()

        assertEquals(LauncherCatalog.MAX_PINNED, loose.size)
        assertEquals(8, loose.size)
        assertTrue(entries.none { it is HomeEntry.Folder })
        assertEquals(
            apps.take(LauncherCatalog.MAX_PINNED).map { it.packageName },
            loose.map { it.app.packageName }
        )
    }

    @Test
    fun buildHomeEntriesOrdersFoldersFirstThenPinnedOrderAndOmitsUnpinnedAndFolderApps() {
        val apps = listOf(
            CatalogApp("com.work.beta", "Beta Doc", folderName = "Work"),
            CatalogApp("com.work.alpha", "Alpha Doc", folderName = "Work"),
            CatalogApp("com.fin.bank", "Bank", folderName = "Finance"),
            CatalogApp("com.fin.secret", "Secret", folderName = "Finance", isHidden = true),
            CatalogApp("com.hiddenonly.one", "Ghost", folderName = "GhostFolder", isHidden = true),
            CatalogApp("com.pinned.zebra", "Zebra", isPinned = true),
            CatalogApp("com.pinned.alpha", "Alpha", isPinned = true),
            CatalogApp("com.loose.unpinned", "Unpinned"),
            CatalogApp("com.work.alsoPinned", "AlsoPinned", folderName = "Work")
        )
        val pinnedOrder = listOf(
            "com.pinned.zebra",
            "com.work.alsoPinned",
            "com.pinned.alpha",
            "com.pinned.zebra",
            "com.missing.pkg"
        )

        val entries = LauncherCatalog.buildHomeEntries(apps, pinnedOrder)
        assertEquals(4, entries.size)

        val finance = entries[0] as HomeEntry.Folder
        assertEquals("Finance", finance.name)
        assertEquals(listOf("com.fin.bank"), finance.apps.map { it.packageName })

        val work = entries[1] as HomeEntry.Folder
        assertEquals("Work", work.name)
        assertEquals(
            listOf("com.work.alpha", "com.work.alsoPinned", "com.work.beta"),
            work.apps.map { it.packageName }
        )

        assertTrue(entries.none { it is HomeEntry.Folder && it.name == "GhostFolder" })

        val loose = entries.drop(2).filterIsInstance<HomeEntry.App>()
        assertEquals(2, loose.size)
        assertEquals("com.pinned.zebra", loose[0].app.packageName)
        assertEquals("com.pinned.alpha", loose[1].app.packageName)
    }

    @Test
    fun buildDrawerAppsFiltersHiddenAndFindsFirstMatchForEnter() {
        val apps = listOf(
            CatalogApp("com.notes", "Notes"),
            CatalogApp("com.notesplus", "Notes Plus", isHidden = true),
            CatalogApp("com.news", "News")
        )
        assertEquals(
            listOf("com.news", "com.notes"),
            LauncherCatalog.buildDrawerApps(apps, "", includeHidden = false).map { it.packageName }
        )
        val singleMatch = LauncherCatalog.buildDrawerApps(apps, "news", includeHidden = false)
        assertEquals(1, singleMatch.size)
        assertEquals("com.news", singleMatch.first().packageName)
        assertEquals(
            listOf("com.news", "com.notes", "com.notesplus"),
            LauncherCatalog.buildDrawerApps(apps, "n", includeHidden = true).map { it.packageName }
        )
    }

    @Test
    fun formatBadgeFormatsBlockReasons() {
        fun badge(reason: BlockReason?) = LauncherCatalog.formatBadge(
            isBlockedNow = true,
            blockReason = reason,
            usageTodayMs = 0L,
            dailyLimitMinutes = 0,
            isHidden = false
        )
        assertEquals("locked", badge(BlockReason.LOCKDOWN))
        assertEquals("limit hit", badge(BlockReason.LIMIT))
        assertEquals("focus", badge(BlockReason.WINDOW))
        assertEquals("setup", badge(BlockReason.USAGE_ACCESS))
        assertEquals("off", badge(BlockReason.INCOGNITO))
        assertEquals("focus", badge(null))
    }

    @Test
    fun formatBadgeFormatsRemainingLimitUsageDurationAndIdle() {
        assertEquals(
            "20m left",
            LauncherCatalog.formatBadge(false, null, usageTodayMs = 10 * 60_000L, dailyLimitMinutes = 30, isHidden = false)
        )
        assertEquals(
            "25m left",
            LauncherCatalog.formatBadge(false, null, usageTodayMs = 0L, dailyLimitMinutes = 25, isHidden = false)
        )
        assertEquals(
            "0m left",
            LauncherCatalog.formatBadge(false, null, usageTodayMs = 45 * 60_000L, dailyLimitMinutes = 30, isHidden = false)
        )
        assertEquals(
            "1h 05m",
            LauncherCatalog.formatBadge(false, null, usageTodayMs = 65 * 60_000L, dailyLimitMinutes = 0, isHidden = false)
        )
        assertEquals(
            "5m",
            LauncherCatalog.formatBadge(false, null, usageTodayMs = 5 * 60_000L, dailyLimitMinutes = 0, isHidden = false)
        )
        assertNull(
            LauncherCatalog.formatBadge(false, null, usageTodayMs = 59_000L, dailyLimitMinutes = 0, isHidden = false)
        )
        assertNull(
            LauncherCatalog.formatBadge(false, null, usageTodayMs = 0L, dailyLimitMinutes = 0, isHidden = false)
        )
    }
}
