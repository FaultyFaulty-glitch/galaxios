package com.watchbridge.phone

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.watchbridge.R
import org.json.JSONObject

/**
 * Galaxios Health: Samsung's health sensors, in a watch app of its own (see health/README.md).
 * Galaxios opens it, also when the iPhone asks for a measurement, and passes its readings on.
 */
object HealthSensors {
    private const val TAG = "HealthSensors"
    const val PACKAGE = "com.watchbridge.health"
    private const val ACTIVITY = "com.watchbridge.health.MeasureActivity"
    const val ACTION_READING = "com.watchbridge.action.HEALTH_READING"
    private const val CHANNEL = "measure"
    private const val NOTIFICATION_ID = 7301

    /** What the iPhone can ask for, as Galaxios Health names them. */
    val kinds = listOf("heart", "oxygen", "skin", "hrv", "body", "ecg", "breathe")
    const val ACTION_NIGHT = "com.watchbridge.action.HEALTH_NIGHT"
    private const val RECEIVER = "com.watchbridge.health.TrackingReceiver"
    private const val PERMISSION = "com.watchbridge.permission.HEALTH_READINGS"
    private const val PREFS = "health_sensors"

    /** To Galaxios Health's receiver, which takes it only from an app with Galaxios's key. */
    private fun tell(context: Context, action: String, extras: Intent.() -> Unit = {}) {
        if (!isInstalled(context)) return
        runCatching {
            context.sendBroadcast(Intent(action).setClassName(PACKAGE, RECEIVER).apply(extras), PERMISSION)
        }.onFailure { Log.w(TAG, "Couldn't tell Galaxios Health $action", it) }
    }

    /** Overnight tracking, as Galaxios Health last said. */
    fun night(context: Context): JSONObject? = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString("night", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun askNight(context: Context) = tell(context, "com.watchbridge.health.ASK_NIGHT")

    fun setNight(context: Context, json: JSONObject) = tell(context, "com.watchbridge.health.SET_NIGHT") {
        if (json.has("on")) putExtra("on", json.getBoolean("on"))
        if (json.has("start")) putExtra("start", json.getInt("start"))
        if (json.has("end")) putExtra("end", json.getInt("end"))
    }

    /** For the iPhone's switches. */
    fun fill(context: Context, json: JSONObject) {
        json.put("healthApp", isInstalled(context))
        night(context)?.let { json.put("night", it) }
    }

    /** Sweat loss during a run. */
    fun startRun(context: Context, workout: Long) =
        tell(context, "com.watchbridge.health.START_RUN") { putExtra("workout", workout) }

    fun stopRun(context: Context) = tell(context, "com.watchbridge.health.STOP_RUN")

    // A debug build can't communicate with an add-on signed by the upstream developer.
    fun isInstalled(context: Context) =
        context.packageManager.checkSignatures(context.packageName, PACKAGE) == PackageManager.SIGNATURE_MATCH

    private fun intent(kind: String?, minutes: Int = 0): Intent = Intent().setClassName(PACKAGE, ACTIVITY)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        .apply {
            kind?.let { putExtra("kind", it) }
            if (minutes > 0) putExtra("minutes", minutes)
            PhoneLink.profile.value?.let { p ->
                putExtra("height", p.height)
                putExtra("weight", p.weight)
                putExtra("male", p.male)
                putExtra("age", p.age)
            }
        }

    /** From Galaxios's own screens. */
    fun open(context: Context, kind: String? = null) {
        runCatching { context.startActivity(intent(kind)) }.onFailure { Log.w(TAG, "Couldn't open Galaxios Health", it) }
    }

    /**
     * Asked from the iPhone. Android lets an app in the background bring up a screen only through
     * a notification, as for calls: it opens at once while the screen is off, else it shows a card
     * to tap. Returns false without Galaxios Health.
     */
    fun startFromPhone(context: Context, kind: String, minutes: Int = 0): Boolean {
        if (!isInstalled(context) || kind !in kinds) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Measurements from the iPhone", NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            context, kind.hashCode(), intent(kind, minutes), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = when (kind) {
            "heart" -> "Heart Rate"
            "oxygen" -> "Blood Oxygen"
            "skin" -> "Skin Temperature"
            "hrv" -> "Stress and HRV"
            "ecg" -> "ECG"
            "breathe" -> "Breathe"
            else -> "Body Composition"
        }
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_health)
                .setContentTitle(title)
                .setContentText(if (kind == "breathe") "Your iPhone started a breathing session. Tap to start." else "Your iPhone asked for a measurement. Tap to start.")
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(open)
                .setFullScreenIntent(open, true)
                .setAutoCancel(true)
                .setTimeoutAfter(120_000)
                .build()
        )
        return true
    }

    fun clearRequest(context: Context) =
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)

    /** A reading from Galaxios Health; the manifest takes it only from an app with Galaxios's key. */
    class ReadingReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_NIGHT) {
                intent.getStringExtra("night")?.let {
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("night", it).apply()
                }
                PhoneLink.sendState()
                return
            }
            val reading = intent.getStringExtra("reading")?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return
            clearRequest(context)
            PhoneLink.sendReading(reading)
        }
    }
}
