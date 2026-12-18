package com.watchbridge.ui.screens

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import com.watchbridge.R
import com.watchbridge.health.HealthGattServer
import com.watchbridge.health.HealthRecorder
import com.watchbridge.health.HealthStore
import com.watchbridge.health.HealthSummary
import com.watchbridge.health.SleepRecorder
import com.watchbridge.health.SleepSource
import com.watchbridge.phone.PhoneLink
import com.watchbridge.ui.components.Footnote
import com.watchbridge.ui.components.CapsuleButton
import com.watchbridge.ui.components.MetricCard
import com.watchbridge.ui.components.NavigationRow
import com.watchbridge.ui.components.Ring
import com.watchbridge.ui.components.SwitchRow
import com.watchbridge.ui.components.WatchList
import com.watchbridge.ui.theme.NumberStyle
import com.watchbridge.ui.theme.SystemColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

private fun ago(seconds: Long): String = DateUtils.getRelativeTimeSpanString(
    seconds * 1000, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS
).toString()

@Composable
fun HealthScreen(sleepOnly: Boolean = false, onOpenSleep: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { HealthStore.get(context) }
    val recorder = remember { SleepRecorder.get(context).also { it.refresh() } }
    val sleep by recorder.status.collectAsState()
    val session = sleep.session
    val elapsed by produceState(0L, session) {
        if (session != null) {
            while (true) {
                recorder.refresh()
                value = (SleepRecorder.now() - session.start).coerceAtLeast(0)
                delay(5_000)
            }
        }
    }
    var confirmDiscard by remember(session) { mutableStateOf(false) }
    fun clock(seconds: Long) = DateFormat.getTimeFormat(context).format(Date(seconds * 1000))
    fun duration(seconds: Long) = "${seconds / 3600} h ${seconds % 3600 / 60} min"
    val revision by store.revision.collectAsState()
    val health by produceState(HealthSummary(), revision) {
        value = withContext(Dispatchers.IO) { HealthSummary.read(store) }
    }
    val problem by HealthRecorder.problem.collectAsState()
    val units by PhoneLink.units.collectAsState()
    val goal by PhoneLink.stepGoal.collectAsState()
    val enabled = sleep.enabled

    fun backgroundGranted() =
        HealthRecorder.BACKGROUND_PERMISSION?.let { HealthRecorder.isGranted(context, it) } ?: true
    var inBackground by remember { mutableStateOf(backgroundGranted()) }

    fun setRecording(on: Boolean) {
        HealthRecorder.setEnabled(context, on)
        HealthGattServer.instance?.monitor?.refreshRecording()
        scope.launch { HealthRecorder.apply(context.applicationContext) }
    }

    val backgroundLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        inBackground = backgroundGranted()
        if (enabled) setRecording(true)
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.any { it }) {
            setRecording(true)
            // Android only lets an app ask for background access after the normal one
            if (!backgroundGranted()) backgroundLauncher.launch(HealthRecorder.BACKGROUND_PERMISSION!!)
        }
    }

    val title = if (sleepOnly) "Sleep" else if (enabled) null else "Health"
    WatchList(title, if (sleepOnly) SystemColors.Indigo else SystemColors.Pink) {
        if (enabled && sleepOnly) {
            if (session != null) {
                val minimum = session.minimumSeconds
                item {
                    MetricCard(
                        "Recording sleep", R.drawable.ic_w_moon, SystemColors.Teal,
                        duration(elapsed), "", "Since ${clock(session.start)}"
                    )
                }
                item {
                    CapsuleButton("Stop & Save", SystemColors.Indigo, R.drawable.ic_check, elapsed >= minimum) {
                        recorder.stop(session, save = true)
                    }
                }
                if (elapsed < minimum) item { Footnote("Can save after ${minimum / 60} min") }
                item {
                    CapsuleButton(if (confirmDiscard) "Confirm Discard" else "Discard", null, R.drawable.ic_close) {
                        if (confirmDiscard) recorder.stop(session, save = false) else confirmDiscard = true
                    }
                }
                if (confirmDiscard) item {
                    CapsuleButton("Keep Recording", null) { confirmDiscard = false }
                }
            } else {
                health.sleep?.let { last ->
                    item {
                        MetricCard(
                            "Last sleep", R.drawable.ic_w_moon, SystemColors.Teal,
                            duration(last.end - last.start), "",
                            "${clock(last.start)} – ${clock(last.end)} · " +
                                if (last.id > store.ackedId) "Waiting for iPhone" else "Sent to iPhone"
                        )
                    }
                }
                item {
                    NavigationRow("Start Sleep", R.drawable.ic_w_moon, SystemColors.Indigo, "Stop when you wake up") {
                        recorder.startManual()
                    }
                }
                if (sleep.detector != null) {
                    item {
                        SwitchRow(
                            "Auto Sleep", sleep.automatic,
                            when {
                                !sleep.automatic -> "Manual only"
                                sleep.detector == SleepSource.MOTION -> "Estimate from wrist motion"
                                else -> "Use Wear OS sleep events"
                            }
                        ) { recorder.configure(it, sleep.detector == SleepSource.MOTION) }
                    }
                    if (sleep.automatic && sleep.wearSupported && recorder.hasMotion) item {
                        SwitchRow("Use Motion", sleep.detector == SleepSource.MOTION, "Off uses Wear OS") {
                            recorder.configure(true, it)
                        }
                    }
                    if (sleep.automatic && sleep.detector == SleepSource.MOTION) item {
                        Footnote("Starts after 30 quiet minutes between 8 pm and 10 am. Lying still can count as sleep.")
                    }
                    if (sleep.monitorMotion && recorder.wristSensor == null) item {
                        Footnote("This watch needs recent background heart rate readings to confirm you're wearing it.")
                    }
                } else item { Footnote("Auto Sleep unavailable. Use Start Sleep to record manually.") }
            }
        }
        if (enabled && !sleepOnly) {
            item { StepRing(health.steps, goal) }
            item {
                NavigationRow("Sleep", R.drawable.ic_w_moon, SystemColors.Indigo,
                    if (session == null) "Timer and detection" else "Recording", onOpenSleep)
            }
            item {
                MetricCard(
                    "Heart Rate", R.drawable.ic_health, SystemColors.Red, health.bpm?.toString() ?: "--", "BPM",
                    when {
                        health.bpm == null -> "Wear the watch to measure"
                        health.range != null -> "${ago(health.bpmAt)} · ${health.range!!.first}–${health.range!!.last} today"
                        else -> ago(health.bpmAt)
                    }
                )
            }
            item {
                MetricCard(
                    "Distance", R.drawable.ic_distance, SystemColors.Teal, units.distance(health.distanceM), units.code
                )
            }
            if (health.floors > 0) item {
                MetricCard("Floors", R.drawable.ic_hike, SystemColors.Green, health.floors.toString(), "climbed")
            }
        }
        if (!enabled || !sleepOnly) item {
            SwitchRow("Record Health", enabled, "Steps, distance, heart rate and sleep") { on ->
                val missing = HealthRecorder.PERMISSIONS.filterNot { HealthRecorder.isGranted(context, it) }
                when {
                    !on -> setRecording(false)
                    missing.isNotEmpty() -> permissionLauncher.launch(missing.toTypedArray())
                    else -> setRecording(true)
                }
            }
        }
        if (enabled && !inBackground) item {
            NavigationRow(
                "Allow All the Time", R.drawable.ic_health, SystemColors.Blue, "For heart rate in the background"
            ) { backgroundLauncher.launch(HealthRecorder.BACKGROUND_PERMISSION!!) }
        }
        item {
            Footnote(
                problem ?: when {
                    !enabled -> "Stays on your watch until the Galaxios app on your iPhone collects it."
                    health.syncedAt == 0L -> "Not sent to an iPhone yet"
                    health.waiting > 0 -> "Last sent ${ago(health.syncedAt)}, ${health.waiting} waiting"
                    else -> "Up to date on your iPhone, ${ago(health.syncedAt)}"
                },
                if (problem != null) SystemColors.Orange else MaterialTheme.colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StepRing(steps: Int, goal: Int) {
    Ring(
        steps.toFloat() / goal, SystemColors.Pink, Modifier.padding(top = 4.dp, bottom = 6.dp).size(124.dp), 15.dp
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(painterResource(R.drawable.ic_steps), null, Modifier.size(16.dp), tint = SystemColors.Pink)
            Text("%,d".format(steps), style = NumberStyle.copy(fontSize = 23.sp))
            Text(
                if (steps >= goal) "Goal reached" else "of %,d".format(goal),
                style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant
            )
        }
    }
}
