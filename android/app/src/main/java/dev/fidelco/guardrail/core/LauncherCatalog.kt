package dev.fidelco.guardrail.core

enum class TextAlignMode(val code: String, val label: String) {
    LEFT("left", "Left"),
    CENTER("center", "Center"),
    RIGHT("right", "Right");

    companion object {
        fun fromCode(code: String?): TextAlignMode = entries.firstOrNull { it.code == code } ?: LEFT
    }
}

enum class TextSizeMode(val code: String, val label: String, val sp: Float) {
    SMALL("small", "Compact", 19f),
    MEDIUM("medium", "Standard", 22f),
    LARGE("large", "Large", 26f);

    companion object {
        fun fromCode(code: String?): TextSizeMode = entries.firstOrNull { it.code == code } ?: MEDIUM
    }
}

data class CatalogApp(
    val packageName: String,
    val label: String,
    val customLabel: String? = null,
    val isPinned: Boolean = false,
    val isHidden: Boolean = false,
    val folderName: String? = null,
    val isRestricted: Boolean = false,
    val isBlockedNow: Boolean = false,
    val usageTodayMs: Long = 0L,
    val dailyLimitMinutes: Int = 0,
    val statusBadge: String? = null
) {
    val displayLabel: String
        get() = customLabel?.takeIf { it.isNotBlank() } ?: label
}

sealed class HomeEntry {
    data class App(val app: CatalogApp) : HomeEntry()
    data class Folder(val name: String, val apps: List<CatalogApp>) : HomeEntry()
}

object LauncherCatalog {

    const val MAX_PINNED = 8

    fun buildHomeEntries(apps: List<CatalogApp>, pinnedOrder: List<String>): List<HomeEntry> {
        val byPkg = apps.associateBy { it.packageName }
        val entries = mutableListOf<HomeEntry>()

        // Folders first (sorted by name) so grouped apps stay tidy on Home.
        val grouped = apps
            .filter { !it.isHidden && !it.folderName.isNullOrBlank() }
            .groupBy { it.folderName!!.trim() }
        grouped.keys.sortedBy { it.lowercase() }.forEach { name ->
            val items = grouped[name].orEmpty().sortedBy { it.displayLabel.lowercase() }
            if (items.isNotEmpty()) entries.add(HomeEntry.Folder(name, items))
        }

        // Pinned loose apps in user-chosen order.
        val seen = HashSet<String>()
        for (pkg in pinnedOrder) {
            if (!seen.add(pkg)) continue
            val app = byPkg[pkg] ?: continue
            if (app.isHidden || !app.folderName.isNullOrBlank()) continue
            entries.add(HomeEntry.App(app))
            if (entries.count { it is HomeEntry.App } >= MAX_PINNED) break
        }
        return entries
    }

    fun buildDrawerApps(
        apps: List<CatalogApp>,
        query: String,
        includeHidden: Boolean
    ): List<CatalogApp> {
        val q = query.trim().lowercase()
        return apps
            .filter { app ->
                (includeHidden || !app.isHidden) &&
                    (q.isEmpty() ||
                        app.displayLabel.lowercase().contains(q) ||
                        app.label.lowercase().contains(q) ||
                        app.folderName?.lowercase()?.contains(q) == true)
            }
            .sortedBy { it.displayLabel.lowercase() }
    }

    fun defaultPinned(apps: List<CatalogApp>): List<String> {
        val preferredKeywords = listOf("phone", "dial", "message", "sms", "whatsapp", "camera", "chrome", "browser", "clock", "notes", "calendar")
        val picks = LinkedHashSet<String>()
        for (kw in preferredKeywords) {
            val match = apps.firstOrNull { app ->
                !app.isRestricted && app.packageName !in picks &&
                    (app.label.lowercase().contains(kw) || app.packageName.lowercase().contains(kw))
            }
            if (match != null) picks.add(match.packageName)
            if (picks.size >= 5) break
        }
        if (picks.size < 4) {
            apps.filter { !it.isRestricted }.sortedBy { it.label.lowercase() }.forEach {
                if (picks.size < 5) picks.add(it.packageName)
            }
        }
        return picks.toList()
    }

    fun formatBadge(
        isBlockedNow: Boolean,
        blockReason: BlockReason?,
        usageTodayMs: Long,
        dailyLimitMinutes: Int,
        isHidden: Boolean
    ): String? {
        if (isBlockedNow) {
            return when (blockReason) {
                BlockReason.LOCKDOWN -> "locked"
                BlockReason.LIMIT -> "limit hit"
                BlockReason.WINDOW -> "focus"
                BlockReason.USAGE_ACCESS -> "setup"
                BlockReason.INCOGNITO -> "off"
                null -> "focus"
            }
        }
        if (dailyLimitMinutes > 0) {
            val usedMin = (usageTodayMs / 60_000L).toInt()
            val left = (dailyLimitMinutes - usedMin).coerceAtLeast(0)
            return "${left}m left"
        }
        if (usageTodayMs >= 60_000L) {
            return UsageAggregator.formatDuration(usageTodayMs)
        }
        if (isHidden) return "hidden"
        return null
    }
}
