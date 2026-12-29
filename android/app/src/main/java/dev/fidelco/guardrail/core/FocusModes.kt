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
}
