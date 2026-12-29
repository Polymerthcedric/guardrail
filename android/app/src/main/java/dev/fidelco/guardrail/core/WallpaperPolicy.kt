package dev.fidelco.guardrail.core

import java.time.LocalDate
import java.util.Locale

/**
 * Deterministic daily rotation for the bundled "Cappuccino" wallpaper set.
 *
 * No network, no wallpaper permission, and no background work: the image for a
 * given day is a pure function of the calendar date, so midnight rollover is
 * picked up the next time Home is shown and every device agrees on the sequence.
 */
object WallpaperPolicy {

    const val COUNT = 7
    const val PREFIX = "cappuccino_"

    /** Zero-based wallpaper index for a calendar day, stable across restarts. */
    fun indexForDay(day: LocalDate = LocalDate.now()): Int =
        Math.floorMod(day.toEpochDay(), COUNT)

    fun fileName(index: Int): String =
        String.format(Locale.ROOT, "%s%02d.webp", PREFIX, Math.floorMod(index, COUNT) + 1)

    /** Label shown in settings, 1-based to match the bundled file names. */
    fun label(index: Int): String =
        "Cappuccino ${String.format(Locale.ROOT, "%02d", Math.floorMod(index, COUNT) + 1)}"

    fun allFiles(): List<String> = (0 until COUNT).map(::fileName)

    /** Effective index: explicit selection if present, otherwise today's rotation. */
    fun effectiveIndex(override: Int?, day: LocalDate = LocalDate.now()): Int =
        if (override != null && override in 0 until COUNT) override else indexForDay(day)

    fun nextIndex(current: Int): Int = (current + 1) % COUNT
}
