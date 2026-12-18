package com.watchbridge.health

import android.Manifest
import android.app.Application
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Owns the open interval on the watch. No connection or phone clock is needed. */
class SleepRecorder private constructor(private val context: Application) {
    companion object {
        @Volatile private var instance: SleepRecorder? = null
        fun get(context: Context): SleepRecorder = instance ?: synchronized(this) {
            instance ?: SleepRecorder(context.applicationContext as Application).also { instance = it }
        }

        private const val START = "asleep_since" // also used by older installations
        private const val SOURCE = "sleep_source"
        private const val CUTOFF = "sleep_cutoff"
        private const val AUTO = "auto_sleep"
        private const val MOTION = "prefer_motion"
        private const val NATIVE = "wear_sleep_supported"
        fun now() = System.currentTimeMillis() / 1000
    }

    private val prefs = context.getSharedPreferences(HealthStore.PREFS_NAME, Context.MODE_PRIVATE)
    private val sensors = context.getSystemService(SensorManager::class.java)
    internal val wristSensor = sensors.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT, true)
        ?: sensors.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT, false)
    private val hasAccelerometer = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
    val hasMotion get() = hasAccelerometer &&
        (wristSensor != null || HealthRecorder.isGranted(context, Manifest.permission.BODY_SENSORS))

    data class Status(
        val enabled: Boolean, val automatic: Boolean, val wearSupported: Boolean,
        val detector: SleepSource?, val session: SleepSession?
    ) {
        val monitorMotion get() = enabled && automatic && detector == SleepSource.MOTION &&
            session?.source != SleepSource.MANUAL
    }

    private var state = SleepState(
        prefs.getLong(START, 0).takeIf { it > 0 }?.let { start ->
            val code = prefs.getInt(SOURCE, 1)
            SleepSession(start, SleepSource.entries.firstOrNull { it.code.toInt() == code } ?: SleepSource.WEAR_OS)
        },
        prefs.getLong(CUTOFF, 0)
    )
    private val _status = MutableStateFlow(readStatus())
    val status = _status.asStateFlow()

    init { refresh() }

    private fun readStatus(): Status {
        val wear = prefs.getBoolean(NATIVE, state.session?.source == SleepSource.WEAR_OS)
        // Preserve a native night already underway across an upgrade.
        val preferMotion = prefs.getBoolean(MOTION, wristSensor != null && state.session?.source != SleepSource.WEAR_OS)
        val detector = when {
            hasMotion && (!wear || preferMotion) -> SleepSource.MOTION
            wear -> SleepSource.WEAR_OS
            else -> null
        }
        return Status(HealthRecorder.isEnabled(context), prefs.getBoolean(AUTO, true), wear, detector, state.session)
    }

    @Synchronized
    fun refresh() {
        val settings = readStatus()
        val open = state.session
        val time = now()
        val invalidSession = open != null && (
            time - open.start !in 0..HealthProtocol.MAX_DURATION_S ||
                (open.source != SleepSource.MANUAL && (!settings.automatic || open.source != settings.detector))
            )
        if (!settings.enabled || !status.value.enabled || invalidSession) {
            update(SleepState(closedThrough = time))
        } else if (state.closedThrough > time + 5) {
            update(state.copy(closedThrough = time))
        } else {
            _status.value = settings
        }
    }

    @Synchronized
    fun setWearSupported(supported: Boolean) {
        prefs.edit().putBoolean(NATIVE, supported).apply()
        refresh()
    }

    @Synchronized
    fun configure(automatic: Boolean, useMotion: Boolean) {
        prefs.edit().putBoolean(AUTO, automatic).putBoolean(MOTION, useMotion).apply()
        // Do not import events from before the user turned detection on.
        if (state.session == null) update(SleepState(closedThrough = now()))
        refresh()
    }

    @Synchronized
    fun startManual() {
        refresh()
        if (status.value.enabled) update(state.begin(now(), SleepSource.MANUAL))
    }

    @Synchronized
    fun stop(expected: SleepSession, save: Boolean) {
        if (state.session != expected || !HealthRecorder.isEnabled(context)) return
        val end = now()
        if (save && end > expected.start) finish(end, expected.source)
        else update(SleepState(closedThrough = end))
    }

    @Synchronized
    fun automatic(source: SleepSource, asleep: Boolean, time: Long) {
        val settings = status.value
        if (!settings.enabled || !settings.automatic || source != settings.detector ||
            state.session?.source == SleepSource.MANUAL || time <= 0 || time > now() + 5) return
        if (asleep) {
            if (now() - time <= HealthProtocol.MAX_DURATION_S) update(state.begin(time, source))
        } else finish(time, source)
    }

    private fun finish(end: Long, source: SleepSource) {
        val (next, record) = state.close(end, source)
        // Write the durable record first. HealthStore's revision triggers the usual BLE sync.
        if (record != null) HealthStore.get(context).add(listOf(record))
        update(next)
    }

    private fun update(next: SleepState) {
        if (state != next) {
            state = next
            prefs.edit().putLong(START, next.session?.start ?: 0)
                .putInt(SOURCE, next.session?.source?.code?.toInt() ?: 0)
                .putLong(CUTOFF, next.closedThrough).apply()
        }
        _status.value = readStatus()
    }
}
