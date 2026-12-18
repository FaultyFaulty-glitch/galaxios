package com.watchbridge.health

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.concurrent.futures.await
import androidx.core.content.ContextCompat
import androidx.health.services.client.HealthServices
import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.IntervalDataPoint
import androidx.health.services.client.data.PassiveListenerConfig
import androidx.health.services.client.data.UserActivityInfo
import androidx.health.services.client.data.UserActivityState
import com.watchbridge.complication.Complications
import com.watchbridge.tile.ActivityTileService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant

/**
 * Records steps, distance, floors, calories, heart rate and sleep with Wear OS Health Services.
 * Passive monitoring reuses what the watch measures anyway, so it costs little battery.
 */
object HealthRecorder {

    private const val TAG = "HealthRecorder"
    private const val KEY_ENABLED = "enabled"

    /** Asked for together, first. */
    val PERMISSIONS = arrayOf(Manifest.permission.ACTIVITY_RECOGNITION, Manifest.permission.BODY_SENSORS)

    /** Heart rate while the app isn't open; Android only allows asking for it afterwards. */
    val BACKGROUND_PERMISSION: String? =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.BODY_SENSORS_BACKGROUND else null

    /** Why recording doesn't work, or null. */
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private fun prefs(context: Context) =
        context.getSharedPreferences(HealthStore.PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        SleepRecorder.get(context).refresh()
    }

    fun isGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Start or stop recording to match the setting. Registrations don't survive a reboot, so
     * this runs every time the bridge starts.
     */
    suspend fun apply(context: Context) {
        try {
            val client = HealthServices.getClient(context).passiveMonitoringClient
            if (!isEnabled(context)) {
                client.clearPassiveListenerServiceAsync().await()
                _problem.value = null
                Log.i(TAG, "Recording is off")
                return
            }

            val activity = isGranted(context, Manifest.permission.ACTIVITY_RECOGNITION)
            val heart = isGranted(context, Manifest.permission.BODY_SENSORS)
            val capabilities = client.getCapabilitiesAsync().await()
            val supported = capabilities.supportedDataTypesPassiveMonitoring
            Log.i(TAG, "Supported: ${supported.map { it.name }}, states ${capabilities.supportedUserActivityStates}")

            val types = buildSet {
                if (activity) {
                    addAll(listOf(DataType.STEPS, DataType.DISTANCE, DataType.FLOORS, DataType.CALORIES))
                }
                if (heart) add(DataType.HEART_RATE_BPM)
            }.intersect(supported)
            val sleep = activity &&
                UserActivityState.USER_ACTIVITY_ASLEEP in capabilities.supportedUserActivityStates
            SleepRecorder.get(context).setWearSupported(sleep)
            if (types.isEmpty() && !sleep) {
                _problem.value = "Allow the health permissions first"
                return
            }

            client.setPassiveListenerServiceAsync(
                PassiveHealthService::class.java,
                PassiveListenerConfig.builder()
                    .setDataTypes(types)
                    .setShouldUserActivityInfoBeRequested(sleep)
                    .build()
            ).await()
            _problem.value = null
            Log.i(TAG, "Recording ${types.map { it.name }}, sleep=$sleep")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't set up recording", e)
            _problem.value = "The watch's health service refused: ${e.message}"
        }
    }
}

/** Called by Health Services with new data, also while Galaxios isn't running. */
class PassiveHealthService : PassiveListenerService() {

    companion object {
        private const val TAG = "PassiveHealthService"

        /** Drawing the tile and the watch face anew costs battery. */
        private const val GLANCES_EVERY_MS = 5 * 60_000L
        private var glancesAt = -GLANCES_EVERY_MS
    }

    private fun refreshGlances() {
        val now = SystemClock.elapsedRealtime()
        if (now - glancesAt < GLANCES_EVERY_MS) return
        glancesAt = now
        ActivityTileService.requestUpdate(this)
        Complications.updateHealth(this)
    }

    override fun onNewDataPointsReceived(dataPoints: DataPointContainer) {
        if (!HealthRecorder.isEnabled(this)) return
        // Data points are timed from boot
        val boot = Instant.ofEpochMilli(System.currentTimeMillis() - SystemClock.elapsedRealtime())

        fun <T : Number> interval(type: HealthType, point: IntervalDataPoint<T>) = HealthRecord(
            type,
            point.getStartInstant(boot).epochSecond,
            point.getEndInstant(boot).epochSecond,
            point.value.toDouble()
        )

        val intervals = dataPoints.getData(DataType.STEPS).map { interval(HealthType.STEPS, it) } +
            dataPoints.getData(DataType.DISTANCE).map { interval(HealthType.DISTANCE, it) } +
            dataPoints.getData(DataType.FLOORS).map { interval(HealthType.FLOORS, it) } +
            dataPoints.getData(DataType.CALORIES).map { interval(HealthType.CALORIES, it) }
        val heartRates = dataPoints.getData(DataType.HEART_RATE_BPM).map {
            val time = it.getTimeInstant(boot).epochSecond
            HealthRecord(HealthType.HEART_RATE, time, time, it.value)
        }

        val store = HealthStore.get(this)
        val kept = HealthThinning.mergeIntervals(intervals) +
            HealthThinning.spaceHeartRates(heartRates, store.newestStart(HealthType.HEART_RATE))
        store.add(kept)
        refreshGlances()
        Log.i(TAG, "Received ${intervals.size} intervals, ${heartRates.size} heart rates; kept ${kept.size}")

        heartRates.maxByOrNull { it.start }?.let { HealthGattServer.instance?.sendHeartRate(it) }
    }

    override fun onUserActivityInfoReceived(info: UserActivityInfo) {
        if (!HealthRecorder.isEnabled(this)) return
        SleepRecorder.get(this).automatic(
            SleepSource.WEAR_OS,
            info.userActivityState == UserActivityState.USER_ACTIVITY_ASLEEP,
            info.stateChangeTime.epochSecond
        )
    }

    override fun onPermissionLost() {
        Log.w(TAG, "A health permission was taken away")
    }
}
