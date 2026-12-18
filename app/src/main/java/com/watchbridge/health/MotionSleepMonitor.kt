package com.watchbridge.health

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.LocalTime

/**
 * Runs with the bridge foreground service, independently of Bluetooth. Listen only overnight,
 * with positive on-wrist evidence. No wake lock, raw movement log or network traffic.
 */
class MotionSleepMonitor(private val context: Context) : SensorEventListener {
    private val recorder = SleepRecorder.get(context)
    private val manager = context.getSystemService(SensorManager::class.java)
    private val prefs = context.getSharedPreferences(HealthStore.PREFS_NAME, Context.MODE_PRIVATE)
    private val accelerometer = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var motion: MotionSleep? = null
    private var worn: Boolean? = null
    private var plugged = true
    private var lastSample = 0L
    private var checkpoint = prefs.getLong("sleep_last_sample", 0)

    private val power = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            listenIfWorn()
        }
    }

    /** Called on the main dispatcher. Changing settings or starting a timer releases both sensors. */
    suspend fun run() {
        recorder.status.map { status ->
            status.monitorMotion to status.session?.takeUnless { it.source == SleepSource.MOTION }
        }.distinctUntilChanged().collectLatest { (enabled, timer) ->
            // A forgotten manual timer or a lost Wear OS wake event must not block the next night.
            if (!enabled) {
                if (timer != null) {
                    delay((timer.start + HealthProtocol.MAX_DURATION_S + 1 - SleepRecorder.now()) * 1000)
                    recorder.refresh()
                }
                return@collectLatest
            }
            val wrist = recorder.wristSensor
            var watching = false
            try {
                val battery = context.registerReceiver(power, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                while (true) {
                    val hour = LocalTime.now().hour
                    // New estimates start from 20:00 to 10:00. Allow a late morning wake-up.
                    val night = MotionSleep.inWindow(hour, recording())
                    if (night && wrist == null) {
                        // Reuse the passive readings on watches without an off-body sensor.
                        val heart = withContext(Dispatchers.IO) { HealthStore.get(context).latestHeartRate() }
                        worn = MotionSleep.recentHeartRate(SleepRecorder.now(), heart)
                        listenIfWorn()
                    } else if (night && !watching) {
                        watching = manager.registerListener(this@MotionSleepMonitor, wrist, SensorManager.SENSOR_DELAY_NORMAL)
                    } else if (!night && (watching || worn == true)) {
                        if (wrist != null) manager.unregisterListener(this@MotionSleepMonitor, wrist)
                        watching = false
                        worn = false
                        listenIfWorn()
                    }
                    if (recording() && (!night || plugged || SleepRecorder.now() - lastSeen() > 600)) {
                        endAtLastSample()
                    }
                    delay(if (night) 60_000L else 5 * 60_000L)
                }
            } finally {
                context.unregisterReceiver(power)
                manager.unregisterListener(this@MotionSleepMonitor)
                motion = null
                worn = null
                plugged = true
                lastSample = 0
            }
        }
    }

    private fun recording() = recorder.status.value.session?.source == SleepSource.MOTION
    private fun lastSeen() = maxOf(lastSample, checkpoint)

    private fun endAtLastSample() {
        val start = recorder.status.value.session ?: return
        if (start.source != SleepSource.MOTION) return
        if (lastSeen() > start.start) recorder.automatic(SleepSource.MOTION, false, lastSeen())
        else recorder.stop(start, save = false)
    }

    private fun listenIfWorn() {
        if (worn == true && !plugged && recorder.status.value.monitorMotion) {
            if (motion == null && manager.registerListener(this, accelerometer, 500_000, 60_000_000)) {
                motion = MotionSleep()
            }
        } else {
            if (motion != null) manager.unregisterListener(this, accelerometer)
            motion = null
            // After a restart, the sticky battery intent can precede the first wrist reading.
            if (recording() && (worn == false || plugged)) endAtLastSample()
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT) {
            worn = event.values[0] > 0.5f
            listenIfWorn()
            return
        }
        val detector = motion ?: return
        val time = (System.currentTimeMillis() - SystemClock.elapsedRealtime() + event.timestamp / 1_000_000) / 1000
        if (time < lastSample) return
        lastSample = time
        val a = event.values
        when (val result = detector.sample(time, a[0], a[1], a[2], recording())) {
            is MotionSleep.Event.Start -> recorder.automatic(SleepSource.MOTION, true, result.time)
            is MotionSleep.Event.End -> recorder.automatic(SleepSource.MOTION, false, result.time)
            null -> Unit
        }
        if (recording() && time - checkpoint >= 300) {
            checkpoint = time
            prefs.edit().putLong("sleep_last_sample", time).apply()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
}
