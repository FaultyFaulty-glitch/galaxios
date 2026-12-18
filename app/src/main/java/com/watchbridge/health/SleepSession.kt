package com.watchbridge.health

/** Sent in the old SLEEP value field. The type, duration and frame size stay unchanged. */
enum class SleepSource(val code: Double) { WEAR_OS(1.0), MANUAL(2.0), MOTION(3.0) }

data class SleepSession(val start: Long, val source: SleepSource) {
    val minimumSeconds get() = if (source == SleepSource.MANUAL) 60L else 10 * 60L

    fun finish(end: Long): HealthRecord? {
        if (end - start !in minimumSeconds..HealthProtocol.MAX_DURATION_S) return null
        return HealthRecord(HealthType.SLEEP, start, end, source.code)
    }
}

/** One open interval. The cutoff also rejects late or repeated sensor batches after a manual edit. */
data class SleepState(
    val session: SleepSession? = null,
    val closedThrough: Long = 0
) {
    fun begin(start: Long, source: SleepSource): SleepState {
        if (start <= 0 || start < closedThrough || session != null) return this
        return copy(session = SleepSession(start, source))
    }

    fun close(end: Long, source: SleepSource): Pair<SleepState, HealthRecord?> {
        if (session == null) return copy(closedThrough = maxOf(end, closedThrough)) to null
        if (source != session.source || end <= session.start) return this to null
        return SleepState(closedThrough = end) to session.finish(end)
    }
}

/**
 * Estimate sleep from measured wrist movement. Require regular samples throughout each minute.
 * Work in one-minute bins. A few changes of position shouldn't end a night.
 * Times are epoch seconds derived from the sensor clock, even for batched events.
 */
internal class MotionSleep {
    companion object {
        fun inWindow(hour: Int, recording: Boolean) = hour >= 20 || hour < 10 || (recording && hour < 12)

        /** Only used on watches without a dedicated off-body sensor. */
        fun recentHeartRate(now: Long, heart: HealthRecord?) =
            heart != null && heart.value > 0 && now - heart.start in 0..600
    }

    private var minute = 0L
    private var first = 0L
    private var last = 0L
    private var samples = 0
    private var moves = 0
    private var px = 0f
    private var py = 0f
    private var pz = 0f
    private val recent = ArrayDeque<Boolean>()
    private var activeMinutes = 0

    sealed interface Event {
        data class Start(val time: Long) : Event
        data class End(val time: Long) : Event
    }

    fun sample(time: Long, x: Float, y: Float, z: Float, asleep: Boolean): Event? {
        if (time < last) return null
        val bin = time - time % 60
        var event: Event? = null
        if (last != 0L && time - last > 15) {
            // Do not infer stillness across missing samples, even after a suspend.
            recent.clear()
            activeMinutes = 0
            samples = 0
            moves = 0
            if (asleep && time - last > 10 * 60) event = Event.End(last)
        } else if (minute != bin && samples > 0) {
            if (samples >= 45 && last - first >= 55) {
                event = observe(minute, moves * 20 >= samples, asleep)
            } else {
                recent.clear()
                activeMinutes = 0
            }
            samples = 0
            moves = 0
        }
        if (samples == 0) {
            first = time
        } else {
            val dx = x - px
            val dy = y - py
            val dz = z - pz
            // A change in the acceleration vector of at least 1 m/s², including wrist rotation.
            if (dx * dx + dy * dy + dz * dz >= 1f) moves++
        }
        px = x
        py = y
        pz = z
        samples++
        minute = bin
        last = time
        return event
    }

    private fun observe(time: Long, active: Boolean, asleep: Boolean): Event? {
        if (asleep) {
            recent.clear()
            activeMinutes = if (active) activeMinutes + 1 else 0
            if (activeMinutes < 3) return null
            activeMinutes = 0
            return Event.End(time - 2 * 60)
        }
        activeMinutes = 0
        recent.addLast(active)
        if (recent.size > 30) recent.removeFirst()
        if (recent.size < 30 || recent.first() || recent.count { it } > 3) return null
        recent.clear()
        return Event.Start(time - 29 * 60)
    }
}
