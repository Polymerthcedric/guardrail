package dev.fidelco.guardrail.core

import java.time.LocalDate
import java.util.Locale

/**
 * Weekday mapping for the bundled Seven Deadly Sins wallpaper set.
 *
 * No network, no wallpaper permission, and no background work: the image for a
 * given day is a pure function of the calendar date, so the image changes at
 * the next Home open after midnight and stays tied to the same weekday.
 */
object WallpaperPolicy {

    const val COUNT = 7
    const val PREFIX = "sin_"
    private val labels = listOf("Pride", "Envy", "Wrath", "Sloth", "Greed", "Gluttony", "Lust")

    /** Monday is Pride, followed by the remaining sins through Sunday. */
    fun indexForDay(day: LocalDate = LocalDate.now()): Int =
        day.dayOfWeek.value - 1

    fun fileName(index: Int): String =
        String.format(Locale.ROOT, "%s%02d.webp", PREFIX, Math.floorMod(index, COUNT) + 1)

    /** Label shown in settings, 1-based to match the bundled file names. */
    fun label(index: Int): String =
        labels[Math.floorMod(index, COUNT)]

    fun allFiles(): List<String> = (0 until COUNT).map(::fileName)

    /** Effective index: explicit selection if present, otherwise today's rotation. */
    fun effectiveIndex(override: Int?, day: LocalDate = LocalDate.now()): Int =
        if (override != null && override in 0 until COUNT) override else indexForDay(day)

    fun nextIndex(current: Int): Int = (current + 1) % COUNT
}
