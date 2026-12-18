package com.watchbridge.phone

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import com.watchbridge.MainActivity
import com.watchbridge.R
import com.watchbridge.ancs.AncsConstants
import com.watchbridge.health.HealthStore
import com.watchbridge.health.SleepRecorder
import com.watchbridge.notification.NotificationChannels
import com.watchbridge.service.WatchBridgeService
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date

/**
 * One card in the morning, the first time the watch's screen comes on: the weather, the first
 * event, the night's sleep, the iPhone's charge and today's verse. Made from what the watch
 * already has, so it costs nothing: no sensor, no radio.
 */
object Morning {
    private const val NOTIFICATION_ID = 10
    private const val PREFS = "morning"
    private const val KEY_SHOWN = "shown_day"
    private const val KEY_ON = "on"
    private val HOURS = 4..11

    fun isOn(context: Context) = prefs(context).getBoolean(KEY_ON, true)

    fun setOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ON, on).apply()
        if (!on) context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    /** The screen came on: once a day, in the morning. */
    fun onScreenOn(context: Context) {
        val now = java.time.LocalDateTime.now()
        val today = now.toLocalDate().toString()
        if (now.hour !in HOURS || !isOn(context) || prefs(context).getString(KEY_SHOWN, null) == today) return
        // Still asleep, as far as the watch knows: wait for the real morning
        val recorder = SleepRecorder.get(context)
        recorder.refresh()
        if (recorder.status.value.session != null) return
        prefs(context).edit().putString(KEY_SHOWN, today).apply()
        show(context)
    }

    fun show(context: Context) {
        val lines = lines(context, System.currentTimeMillis() / 1000)
        val open = PendingIntent.getActivity(
            context, NOTIFICATION_ID, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val channel = NotificationChannels.channelForCategory(AncsConstants.CATEGORY_OTHER, vibrate = false)
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_w_sun)
            .setContentTitle("Good Morning")
            .setContentText(lines.firstOrNull() ?: "Have a good day")
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n\n")))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
    }

    /** Each a short line; what isn't known is left out. */
    fun lines(context: Context, now: Long): List<String> = buildList {
        PhoneLink.weather.value?.takeUnless { it.isOld(now) }?.let { weather ->
            val (temperature, condition) = weather.now(now)
            add("$temperature° ${condition.title}, ${weather.high}° / ${weather.low}°" + weather.place.let { if (it.isBlank()) "" else " in $it" })
        }
        val endOfDay = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toEpochSecond()
        PhoneLink.agenda.value?.upcoming(now)?.firstOrNull { !it.allDay && it.start < endOfDay }?.let { event ->
            add("First: ${event.title} at ${DateFormat.getTimeFormat(context).format(Date(event.start * 1000))}")
        }
        val slept = HealthStore.get(context).sleptSeconds(now - 16 * 3600)
        if (slept >= 3600) add("Slept ${slept / 3600} h ${slept % 3600 / 60} min")
        WatchBridgeService.connectionManager?.phoneBattery?.value?.let { battery ->
            add("iPhone at ${battery.level}%" + if (battery.isCharging) ", charging" else "")
        }
        PhoneLink.verse.value?.let { add("“${it.english}”\n${it.reference}") }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
