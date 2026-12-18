package com.watchbridge.health

import java.time.LocalDate
import java.time.ZoneId

/** Today so far, as the watch recorded it. */
data class HealthSummary(
    val steps: Int = 0,
    val distanceM: Double = 0.0,
    val floors: Int = 0,
    val bpm: Int? = null,
    val bpmAt: Long = 0,
    val sleep: HealthRecord? = null,
    /** The lowest and highest heart rate. */
    val range: IntRange? = null,
    val waiting: Int = 0,
    val syncedAt: Long = 0
) {
    companion object {
        fun read(store: HealthStore): HealthSummary {
            val midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toEpochSecond()
            val heart = store.latestHeartRate()
            return HealthSummary(
                steps = store.total(HealthType.STEPS, midnight).toInt(),
                distanceM = store.total(HealthType.DISTANCE, midnight),
                floors = store.total(HealthType.FLOORS, midnight).toInt(),
                bpm = heart?.value?.toInt(),
                bpmAt = heart?.start ?: 0,
                sleep = store.latestSleep(),
                range = store.heartRateRange(midnight),
                waiting = store.waitingCount(),
                syncedAt = store.ackedAt
            )
        }
    }
}
