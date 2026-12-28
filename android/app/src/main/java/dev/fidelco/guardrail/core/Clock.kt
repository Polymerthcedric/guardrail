package dev.fidelco.guardrail.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

interface GuardrailClock {
    fun wallMs(): Long
    fun elapsedRealtimeMs(): Long
    fun localDate(): LocalDate
    fun localTime(): LocalTime
    fun localDateTime(): LocalDateTime = LocalDateTime.of(localDate(), localTime())
    fun zoneId(): ZoneId
}
