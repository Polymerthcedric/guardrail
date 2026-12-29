package dev.fidelco.guardrail.core

/**
 * User-defined focus modes: a name, a daily time window, and the set of apps
 * blocked during that window. Modes are stored as plain preferences and applied
 * through the existing per-app `win_<pkg>` policy, so Home, the accessibility
 * hard guard, and the schedule-aware DNS filter all honour them automatically.
 */
data class FocusMode(
    val id: String,
    val name: String,
    val startMin: Int,
    val endMin: Int,
    val packages: Set<String>
) {
    val windows: List<TimeWindow>
        get() = listOf(TimeWindow(startMin, endMin))
}

/** Original launcher policy saved before the first custom focus mode is applied. */
data class FocusModeBaseline(
    val restrictedPackages: Set<String>,
    val rawWindows: Map<String, String?>
)

object FocusModes {

    fun hhmm(minute: Int): String = "%02d:%02d".format(minute / 60, minute % 60)

    fun describe(mode: FocusMode): String =
        "${mode.name} · ${hhmm(mode.startMin)}–${hhmm(mode.endMin)} · ${mode.packages.size} apps"

    /** One line per mode: id / name / start / end / comma-separated packages. */
    fun serialize(modes: List<FocusMode>): String = modes.joinToString("\n") { m ->
        val safeName = m.name.replace(Regex("[\\t\\r\\n]"), " ").trim().take(40)
        listOf(
            m.id.replace(Regex("[\\t\\r\\n,]"), "").take(40),
            safeName,
            m.startMin.toString(),
            m.endMin.toString(),
            m.packages.joinToString(",") { it.replace(Regex("[\\t\\r\\n,]"), "") }
        ).joinToString("\t")
    }

    fun parse(raw: String?): List<FocusMode> =
        raw.orEmpty().lineSequence().mapNotNull { line ->
            val parts = line.split("\t")
            if (parts.size != 5) return@mapNotNull null
            val start = parts[2].toIntOrNull() ?: return@mapNotNull null
            val end = parts[3].toIntOrNull() ?: return@mapNotNull null
            val pkgs = parts[4].split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            if (parts[0].isBlank() || parts[1].isBlank() ||
                start !in 0..1439 || end !in 0..1439 || start == end || pkgs.isEmpty()
            ) return@mapNotNull null
            FocusMode(parts[0], parts[1], start, end, pkgs)
        }.toList()

    /** Windows to write for every restricted app when [mode] is activated. */
    fun windowsForMode(mode: FocusMode, restrictedApps: Set<String>): Map<String, List<TimeWindow>> =
        restrictedApps.associateWith { pkg ->
            if (pkg in mode.packages) mode.windows else emptyList()
        }

    fun shouldRestoreBaselineOnDelete(activeModeId: String?, deletedModeId: String): Boolean =
        activeModeId != null && activeModeId == deletedModeId

    /** Compact preference-safe encoding; package names and window values contain no pipes. */
    fun serializeBaseline(baseline: FocusModeBaseline): String = buildString {
        append("R|")
        append(baseline.restrictedPackages.sorted().joinToString(","))
        baseline.rawWindows.toSortedMap().forEach { (pkg, raw) ->
            append('\n')
            if (raw == null) append("W|").append(pkg).append("|A")
            else append("W|").append(pkg).append("|P|").append(raw.ifEmpty { "~" })
        }
    }

    fun parseBaseline(raw: String?): FocusModeBaseline? {
        if (raw.isNullOrBlank()) return null
        val lines = raw.lineSequence().toList()
        val header = lines.firstOrNull()?.split('|', limit = 2) ?: return null
        if (header.size != 2 || header[0] != "R") return null
        val restricted = header[1].split(',').filter { it.isNotBlank() }.toSet()
        val windows = linkedMapOf<String, String?>()
        lines.drop(1).forEach { line ->
            val parts = line.split('|', limit = 4)
            if (parts.size < 3 || parts[0] != "W" || parts[1].isBlank()) return@forEach
            when {
                parts[2] == "A" -> windows[parts[1]] = null
                parts[2] == "P" && parts.size == 4 -> windows[parts[1]] = parts[3].takeUnless { it == "~" }.orEmpty()
            }
        }
        return FocusModeBaseline(restricted, windows)
    }

    /** Add original preferences for packages first touched by later custom modes. */
    fun extendBaseline(
        baseline: FocusModeBaseline,
        currentWindows: Map<String, String?>
    ): FocusModeBaseline = baseline.copy(
        rawWindows = baseline.rawWindows + currentWindows.filterKeys { it !in baseline.rawWindows }
    )
}
