package dev.fidelco.guardrail.core

import java.util.Locale

data class RawUsageEvent(
    val packageName: String,
    val className: String?,
    val timestampMs: Long,
    val isForeground: Boolean
)

object UsageAggregator {

    /**
     * Aggregates foreground duration per package within [dayStartMs, nowMs],
     * tracking sessions per (packageName, className) so overlapping activities
     * inside the same app do not close the session early, and clamping sessions
     * that began before midnight.
     */
    fun aggregate(
        events: List<RawUsageEvent>,
        dayStartMs: Long,
        nowMs: Long,
        excludedPackages: Set<String>
    ): Map<String, Long> {
        if (nowMs <= dayStartMs) return emptyMap()
        val usage = HashMap<String, Long>()
        val openSessions = HashMap<Pair<String, String>, Long>()

        for (event in events.sortedBy { it.timestampMs }) {
            val pkg = event.packageName
            if (pkg in excludedPackages) continue
            val key = pkg to (event.className ?: "")
            if (event.isForeground) {
                openSessions.putIfAbsent(key, event.timestampMs)
            } else {
                val start = openSessions.remove(key) ?: continue
                addClamped(usage, pkg, start, event.timestampMs, dayStartMs, nowMs)
            }
        }

        openSessions.forEach { (key, start) ->
            addClamped(usage, key.first, start, nowMs, dayStartMs, nowMs)
        }
        return usage
    }

    private fun addClamped(
        usage: MutableMap<String, Long>,
        pkg: String,
        rawStart: Long,
        rawEnd: Long,
        dayStartMs: Long,
        nowMs: Long
    ) {
        val start = maxOf(rawStart, dayStartMs)
        val end = minOf(rawEnd, nowMs)
        val delta = end - start
        if (delta > 0) usage.merge(pkg, delta, Long::plus)
    }

    fun formatDuration(ms: Long): String {
        val m = (ms / 60_000L).coerceAtLeast(0L)
        return if (m < 60) "${m}m" else "${m / 60}h ${String.format(Locale.US, "%02d", m % 60)}m"
    }
}
