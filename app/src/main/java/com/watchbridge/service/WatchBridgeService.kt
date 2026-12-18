package com.watchbridge.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import com.watchbridge.MainActivity
import com.watchbridge.R
import com.watchbridge.WatchBridgeApp
import com.watchbridge.ams.AmsMediaManager
import com.watchbridge.ams.MediaSessionBridge
import com.watchbridge.ancs.AncsSessionManager
import com.watchbridge.ble.BleAdvertiser
import com.watchbridge.ble.BleConnectionManager
import com.watchbridge.ble.BondManager
import com.watchbridge.ble.ConnectionStateMachine
import com.watchbridge.call.CallLink
import com.watchbridge.call.WatchCalls
import com.watchbridge.complication.Complications
import com.watchbridge.health.HealthGattServer
import com.watchbridge.health.HealthRecorder
import com.watchbridge.health.MotionSleepMonitor
import com.watchbridge.notification.AncsNotificationPipeline
import com.watchbridge.notification.AppIconResolver
import com.watchbridge.notification.AppNameResolver
import com.watchbridge.notification.CallNotificationHandler
import com.watchbridge.notification.NotificationActionReceiver
import com.watchbridge.notification.NotificationRenderer
import com.watchbridge.phone.PhoneLink
import com.watchbridge.settings.SettingsManager
import com.watchbridge.tile.ConnectionTileService
import com.watchbridge.tile.MediaTileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground service that owns the entire BLE + ANCS lifecycle.
 */
class WatchBridgeService : Service() {

    companion object {
        private const val TAG = "WatchBridgeService"
        private const val NOTIFICATION_ID = 1
        private const val BLUETOOTH_OFF_NOTIFICATION_ID = 2
        private const val PHONE_BATTERY_NOTIFICATION_ID = 3
        private const val LEFT_BEHIND_NOTIFICATION_ID = 4
        private const val WAKE_LOCK_TAG = "Galaxios::BleConnection"

        /** Longest the watch is kept awake for one step of connecting. */
        private const val CONNECTING_AWAKE_MS = 2 * 60_000L
        /** Once connected: enough to set everything up and then slow the link down. */
        private const val SETTLING_AWAKE_MS = 15_000L
        private const val SETTLE_MS = 10_000L

        /** Out of reach for this long means left behind, not just the other room. */
        private const val LEFT_BEHIND_MS = 2 * 60_000L

        /** How often to look whether the iPhone has calls connected: it uses no radio time. */
        private const val CALL_LINK_CHECK_MS = 60_000L
        private const val CALL_LINK_NOTIFICATION_ID = 6

        /** Alert again only after the iPhone's battery has recovered past this (hysteresis, not spam). */
        private const val PHONE_BATTERY_RESET_PERCENT = 25
        /** How long the iPhone app may take to say whether it is charging. */
        private const val PHONE_BATTERY_ANSWER_MS = 4_000L

        /** How often the watchdog checks for a silently dead background connect. */
        private const val WATCHDOG_INTERVAL_MS = 60_000L
        /** WAITING_FOR_PHONE for this long → assume the background connect died; kick. */
        private const val WATCHDOG_STUCK_MS = 4 * 60_000L
        /** Screen-on nudge uses a shorter fuse: the user is looking at a stale watch. */
        private const val WATCHDOG_SCREEN_ON_STUCK_MS = 60_000L

        const val ACTION_START = "com.watchbridge.service.START"
        const val ACTION_STOP = "com.watchbridge.service.STOP"
        const val ACTION_CONNECT_BONDED = "com.watchbridge.service.CONNECT_BONDED"
        const val ACTION_START_ADVERTISING = "com.watchbridge.service.START_ADVERTISING"

        var connectionManager: BleConnectionManager? = null
            private set
        // Compose state: a screen opened before the service started must pick these up when
        // they appear, or it keeps showing "Start Pairing" during the whole first pairing
        var advertiser: BleAdvertiser? by mutableStateOf(null)
            private set
        var sessionManager: AncsSessionManager? by mutableStateOf(null)
            private set
        var stateMachine: ConnectionStateMachine? by mutableStateOf(null)
            private set
        var bondManager: BondManager? = null
            private set
        var pipeline: AncsNotificationPipeline? = null
            private set
        var settingsManager: SettingsManager? = null
            private set
        var mediaManager: AmsMediaManager? by mutableStateOf(null)
            private set
        var isRunning: Boolean = false
            private set
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null
    private var actionReceiver: NotificationActionReceiver? = null
    private var mediaSessionBridge: MediaSessionBridge? = null
    private var healthServer: HealthGattServer? = null

    /** When the state machine last changed state; the watchdog measures stuckness from it. */
    @Volatile
    private var lastStateChangeMs = System.currentTimeMillis()

    /** Screen-on nudge: the user just raised their wrist — recover right now, not in minutes. */
    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_ON) return
            // The morning card, the first time the screen comes on each day
            serviceScope.launch(Dispatchers.IO) { com.watchbridge.phone.Morning.onScreenOn(context) }
            val sm = stateMachine ?: return
            if (sm.state.value == ConnectionStateMachine.State.WAITING_FOR_PHONE &&
                System.currentTimeMillis() - lastStateChangeMs >= WATCHDOG_SCREEN_ON_STUCK_MS
            ) {
                Log.i(TAG, "Screen-on nudge: kicking stale background connect")
                sm.kickReconnect()
            }
        }
    }

    /** Pauses reconnecting while the watch's Bluetooth is off, resumes when it's back on. */
    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_TURNING_OFF,
                BluetoothAdapter.STATE_OFF -> {
                    stateMachine?.onBluetoothStateChanged(enabled = false)
                    advertiser?.onBluetoothOff()
                    healthServer?.stop()
                }
                BluetoothAdapter.STATE_ON -> {
                    advertiser?.onBluetoothOn()
                    healthServer?.start()
                    stateMachine?.onBluetoothStateChanged(enabled = true)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Service created")
        // So the iPhone offers to share contacts and messages with the watch
        com.watchbridge.classic.ClassicLink.publishRecords(this)
        // The iPhone's contacts in the watch's own apps, also those synced before this was on
        kotlin.concurrent.thread(name = "WatchContacts") {
            val book = com.watchbridge.classic.Phonebook.get(this)
            com.watchbridge.phone.WatchContacts.mirror(this, book.contacts.value, book::photoFile)
        }

        val settings = SettingsManager(this)
        val connMgr = BleConnectionManager(this)
        val bondMgr = BondManager(this)
        val adv = BleAdvertiser(this)
        val sessMgr = AncsSessionManager()
        val sm = ConnectionStateMachine(connMgr, bondMgr)

        val renderer = NotificationRenderer(this, settings)
        val callHandler = CallNotificationHandler(this, renderer)
        val appNameResolver = AppNameResolver(this)
        val appIconResolver = AppIconResolver(this)
        val pipe = AncsNotificationPipeline(
            context = this,
            connectionManager = connMgr,
            sessionManager = sessMgr,
            renderer = renderer,
            callHandler = callHandler,
            appNameResolver = appNameResolver,
            appIconResolver = appIconResolver,
            settings = settings
        )

        val media = AmsMediaManager(connMgr)
        connMgr.setAmsCallbacks(
            onReady = media::onSubscribed,
            onRemoteCommands = media::onRemoteCommandsUpdate,
            onEntityUpdate = media::onEntityUpdate
        )

        connMgr.setAncsCallbacks(
            onNotificationSource = { data ->
                sessMgr.processNotificationEvent(data)
            },
            onDataSource = { data ->
                val result = sessMgr.processDataSourceFragment(data)
                if (result != null) {
                    pipe.handleDataSourceResponse(result)
                }
            }
        )

        sm.onDisconnected = {
            pipe.onDisconnected()
            sessMgr.onDisconnected()
            media.reset()
            updateNotification("Reconnecting...")
        }
        sm.onSessionReset = {
            sessMgr.resetSession()
        }

        connectionManager = connMgr
        sessionManager = sessMgr
        stateMachine = sm
        bondManager = bondMgr
        pipeline = pipe
        settingsManager = settings
        mediaManager = media
        advertiser = adv

        bondMgr.register()

        val receiver = NotificationActionReceiver()
        registerReceiver(
            receiver,
            IntentFilter(NotificationActionReceiver.ACTION_PERFORM),
            RECEIVER_NOT_EXPORTED
        )
        actionReceiver = receiver

        pipe.start()
        sm.start()
        registerReceiver(bluetoothStateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        // Bluetooth may already be off when the service starts (e.g. at boot)
        sm.onBluetoothStateChanged(enabled = bondMgr.isBluetoothEnabled())

        serviceScope.launch {
            sm.state.collect { state ->
                lastStateChangeMs = System.currentTimeMillis()
                keepAwake(state)
                val status = when (state) {
                    ConnectionStateMachine.State.IDLE -> "Not connected"
                    ConnectionStateMachine.State.ADVERTISING -> "Waiting for phone..."
                    ConnectionStateMachine.State.CONNECTING -> "Connecting..."
                    ConnectionStateMachine.State.CONNECTED -> "Bonding & discovering..."
                    ConnectionStateMachine.State.READY -> "Connected to phone"
                    ConnectionStateMachine.State.NOT_SHARING -> "Connected, but the iPhone isn't sharing notifications"
                    ConnectionStateMachine.State.DISCONNECTED -> "Disconnected"
                    ConnectionStateMachine.State.WAITING_TO_RECONNECT -> "Waiting to reconnect..."
                    ConnectionStateMachine.State.RECONNECTING -> "Reconnecting..."
                    ConnectionStateMachine.State.WAITING_FOR_PHONE -> "Waiting for phone (out of range)"
                    ConnectionStateMachine.State.BLUETOOTH_OFF -> "Bluetooth is off"
                    ConnectionStateMachine.State.FAILED -> "Not paired"
                }
                updateNotification(status)
                ConnectionTileService.requestUpdate(this@WatchBridgeService)
                showBluetoothOffAlert(state == ConnectionStateMachine.State.BLUETOOTH_OFF)

                when (state) {
                    ConnectionStateMachine.State.READY ->
                        sessMgr.updateState(AncsSessionManager.SessionState.ACTIVE)
                    ConnectionStateMachine.State.RECONNECTING ->
                        sessMgr.updateState(AncsSessionManager.SessionState.RECONNECTING)
                    ConnectionStateMachine.State.DISCONNECTED ->
                        sessMgr.updateState(AncsSessionManager.SessionState.DISCONNECTED)
                    else -> {}
                }
            }
        }

        // The radios wake up for every turn of the link: often only while there's a lot to send
        serviceScope.launch {
            combine(sm.state, PhoneLink.camera, PhoneLink.transferring) { state, camera, transferring ->
                (state == ConnectionStateMachine.State.READY) to (camera != PhoneLink.Camera.OFF || transferring)
            }.distinctUntilChanged().collectLatest { (ready, fast) ->
                if (!ready) return@collectLatest
                if (!fast) delay(SETTLE_MS)
                connMgr.setPace(fast)
            }
        }

        // Calls need a second link that only the iPhone can bring back: say so once when it's
        // missing, so a call doesn't quietly ring on the iPhone only
        serviceScope.launch {
            sm.state.map { it == ConnectionStateMachine.State.READY }.distinctUntilChanged()
                .collectLatest { here ->
                    if (!here) return@collectLatest
                    var missingFor = 0
                    var told = false
                    while (true) {
                        delay(CALL_LINK_CHECK_MS)
                        val wanted = WatchCalls.isEnabled(this@WatchBridgeService) &&
                            !PhoneSwitch.isAndroid(this@WatchBridgeService)
                        if (!wanted || CallLink.isUp(this@WatchBridgeService)) {
                            missingFor = 0
                            if (told) cancelCallLinkAlert()
                            told = false
                        } else if (++missingFor >= 2 && !told) {
                            showCallLinkAlert()
                            told = true
                        }
                    }
                }
        }

        // Once per time the iPhone goes away, and only if it was really here before
        serviceScope.launch {
            sm.state.map { it == ConnectionStateMachine.State.READY }.distinctUntilChanged().drop(1)
                .collectLatest { here ->
                    if (here) {
                        getSystemService(android.app.NotificationManager::class.java)
                            .cancel(LEFT_BEHIND_NOTIFICATION_ID)
                        return@collectLatest
                    }
                    val goneAt = System.currentTimeMillis()
                    delay(LEFT_BEHIND_MS)
                    // On the charger the watch isn't being carried away from the iPhone
                    if (settings.isLeftBehindAlertEnabled && bondMgr.isBluetoothEnabled() && !isOnCharger() &&
                        !PhoneSwitch.isAndroid(this@WatchBridgeService)
                    ) showLeftBehindAlert(goneAt)
                }
        }

        // The phone's now playing, as a media session the watch's own media controls can use
        val sessionBridge = MediaSessionBridge(this, media)
        mediaSessionBridge = sessionBridge
        serviceScope.launch(Dispatchers.Main) {
            combine(media.state, PhoneSwitch.current(this@WatchBridgeService)) { state, phone ->
                if (phone == PhoneSwitch.Phone.ANDROID) AmsMediaManager.MediaState() else state
            }.collect { sessionBridge.update(it) }
        }

        // Watchdog: Android's background connect dies silently when the iPhone rotates its
        // BLE address, leaving WAITING_FOR_PHONE forever with the phone in range. Kick the
        // state machine when that state has visibly outlived the rotation interval.
        serviceScope.launch {
            while (true) {
                delay(WATCHDOG_INTERVAL_MS)
                if (sm.state.value == ConnectionStateMachine.State.WAITING_FOR_PHONE &&
                    System.currentTimeMillis() - lastStateChangeMs >= WATCHDOG_STUCK_MS
                ) {
                    Log.i(TAG, "Watchdog: WAITING_FOR_PHONE too long, kicking reconnect")
                    sm.kickReconnect()
                }
            }
        }
        registerReceiver(screenOnReceiver, IntentFilter(Intent.ACTION_SCREEN_ON))

        // Before the phone connects, so it finds the health and battery services right away
        healthServer = HealthGattServer(this).apply { start() }
        serviceScope.launch(Dispatchers.Main) {
            PhoneSwitch.current(this@WatchBridgeService).collect { phone ->
                Log.i(TAG, "Using: $phone")
                // Call screens of the iPhone go; AncsNotificationPipeline keeps new ones away
                if (phone == PhoneSwitch.Phone.ANDROID) pipe.onDisconnected()
                ConnectionTileService.requestUpdate(this@WatchBridgeService)
            }
        }
        serviceScope.launch { HealthRecorder.apply(this@WatchBridgeService) }
        serviceScope.launch(Dispatchers.Main) { MotionSleepMonitor(this@WatchBridgeService).run() }

        // The connection tile shows the iPhone's battery
        serviceScope.launch {
            connMgr.phoneBattery.collect {
                ConnectionTileService.requestUpdate(this@WatchBridgeService)
                Complications.update(this@WatchBridgeService)
            }
        }
        // Not known yet, or worked out from the level: the iPhone app knows for sure
        serviceScope.launch {
            connMgr.phoneBattery.filterNotNull().map { it.charging }.distinctUntilChanged()
                .collect { PhoneLink.askBattery() }
        }
        // Buzz once when the phone's battery drops low, so it can be charged
        // before notifications stop arriving
        var phoneBatteryAlerted = false
        serviceScope.launch {
            connMgr.phoneBattery.collectLatest { battery ->
                when {
                    battery == null || battery.level >= PHONE_BATTERY_RESET_PERCENT -> phoneBatteryAlerted = false
                    battery.isCharging -> {
                        phoneBatteryAlerted = false
                        getSystemService(android.app.NotificationManager::class.java)
                            .cancel(PHONE_BATTERY_NOTIFICATION_ID)
                    }
                    battery.isLow && !phoneBatteryAlerted -> {
                        // It may be charging already: give the iPhone app a moment to say so
                        if (battery.charging == null) delay(PHONE_BATTERY_ANSWER_MS)
                        phoneBatteryAlerted = true
                        if (settings.isPhoneBatteryAlertEnabled && !PhoneSwitch.isAndroid(this@WatchBridgeService)) {
                            showPhoneBatteryAlert(battery.level)
                        }
                    }
                }
            }
        }
        serviceScope.launch {
            connMgr.phoneDeviceName.collect { ConnectionTileService.requestUpdate(this@WatchBridgeService) }
        }
        // Say when the watch's clock or time zone doesn't match the iPhone's
        serviceScope.launch {
            connMgr.phoneTime.collect { com.watchbridge.phone.WatchClock.update(this@WatchBridgeService, it) }
        }

        // Refresh the media tile when what it shows changes (not on every position tick)
        serviceScope.launch {
            media.state
                .map {
                    listOf(
                        it.available, it.playerName, it.title, it.artist, it.isPlaying,
                        it.supportedCommands, it.volume?.let { volume -> (volume * 100).toInt() }
                    )
                }
                .distinctUntilChanged()
                .collect { MediaTileService.requestUpdate(this@WatchBridgeService) }
        }

        isRunning = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification(lastStatus))

        when (intent?.action) {
            ACTION_CONNECT_BONDED -> {
                stateMachine?.autoConnectToBonded()
            }
            ACTION_START_ADVERTISING -> {
                val adv = advertiser
                val sm = stateMachine
                if (adv != null && sm != null) {
                    sm.startAdvertisingForPairing(adv)
                } else {
                    Log.e(TAG, "Cannot start advertising: advertiser=$adv, stateMachine=$sm")
                }
            }
            ACTION_STOP -> {
                stateMachine?.disconnect()
                advertiser?.close()
                stopSelf()
                return START_NOT_STICKY
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        Log.i(TAG, "Service destroyed")

        advertiser?.close()
        stateMachine?.disconnect()
        bondManager?.unregister()

        try {
            actionReceiver?.let { unregisterReceiver(it) }
        } catch (_: IllegalArgumentException) { }
        try {
            unregisterReceiver(bluetoothStateReceiver)
        } catch (_: IllegalArgumentException) { }
        try {
            unregisterReceiver(screenOnReceiver)
        } catch (_: IllegalArgumentException) { }
        showBluetoothOffAlert(false)

        serviceScope.cancel()
        releaseWakeLock()
        healthServer?.stop()
        healthServer = null
        mediaSessionBridge?.release()
        mediaSessionBridge = null

        connectionManager = null
        sessionManager = null
        stateMachine = null
        bondManager = null
        pipeline = null
        settingsManager = null
        mediaManager = null
        advertiser = null
        isRunning = false
        ConnectionTileService.requestUpdate(this)
        MediaTileService.requestUpdate(this)

        super.onDestroy()
    }

    /**
     * Keeps the processor on only while connecting, as the retries are timed by the app itself.
     * Once connected, or left to Android's background connect, Bluetooth wakes the app.
     */
    private fun keepAwake(state: ConnectionStateMachine.State) {
        val time = when (state) {
            ConnectionStateMachine.State.CONNECTING,
            ConnectionStateMachine.State.CONNECTED,
            ConnectionStateMachine.State.DISCONNECTED,
            ConnectionStateMachine.State.WAITING_TO_RECONNECT,
            ConnectionStateMachine.State.RECONNECTING -> CONNECTING_AWAKE_MS
            ConnectionStateMachine.State.READY -> SETTLING_AWAKE_MS
            else -> return releaseWakeLock()
        }
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        lock.acquire(time)
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
    }

    /**
     * A notification while the watch's Bluetooth is off, since nothing arrives from the
     * iPhone meanwhile. Posted once per time Bluetooth goes off; removed when it's back on.
     */
    private fun showBluetoothOffAlert(show: Boolean) {
        val nm = getSystemService(android.app.NotificationManager::class.java)
        if (!show) {
            nm.cancel(BLUETOOTH_OFF_NOTIFICATION_ID)
            return
        }

        val openApp = PendingIntent.getActivity(
            this, BLUETOOTH_OFF_NOTIFICATION_ID, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, WatchBridgeApp.CONNECTION_ALERTS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bluetooth_disabled)
            .setContentTitle("Bluetooth is off")
            .setContentText("Turn on Bluetooth to get your phone's notifications")
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        nm.notify(BLUETOOTH_OFF_NOTIFICATION_ID, notification)
    }

    private fun showPhoneBatteryAlert(level: Int) {
        val openApp = PendingIntent.getActivity(
            this, PHONE_BATTERY_NOTIFICATION_ID, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, WatchBridgeApp.PHONE_BATTERY_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_battery)
            .setContentTitle("Phone battery low")
            .setContentText("$level% left on your phone")
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        getSystemService(android.app.NotificationManager::class.java)
            .notify(PHONE_BATTERY_NOTIFICATION_ID, notification)
    }

    private fun showCallLinkAlert() {
        val notification = NotificationCompat.Builder(this, WatchBridgeApp.CONNECTION_ALERTS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_phone)
            .setContentTitle("Calls ring on the iPhone only")
            .setContentText("On the iPhone: Settings > Bluetooth > tap Galaxy Watch")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "The iPhone has disconnected calls from the watch. To talk on the watch again, " +
                        "open Settings > Bluetooth on the iPhone and tap Galaxy Watch. Until then, " +
                        "answering on the watch answers on the iPhone."
                )
            )
            .setAutoCancel(true)
            .build()
        getSystemService(android.app.NotificationManager::class.java)
            .notify(CALL_LINK_NOTIFICATION_ID, notification)
    }

    private fun cancelCallLinkAlert() {
        getSystemService(android.app.NotificationManager::class.java).cancel(CALL_LINK_NOTIFICATION_ID)
    }

    private fun isOnCharger(): Boolean =
        registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } == true

    private fun showLeftBehindAlert(goneAt: Long) {
        val time = android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(goneAt))
        val notification = NotificationCompat.Builder(this, WatchBridgeApp.LEFT_BEHIND_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_phone)
            .setContentTitle("iPhone left behind?")
            .setContentText("Out of reach since $time")
            .setWhen(goneAt)
            .setShowWhen(true)
            .setAutoCancel(true)
            .build()
        getSystemService(android.app.NotificationManager::class.java)
            .notify(LEFT_BEHIND_NOTIFICATION_ID, notification)
    }

    /** Shown by the ongoing notification; every start command posts it again. */
    @Volatile
    private var lastStatus = "Starting…"

    private fun updateNotification(statusText: String) {
        lastStatus = statusText
        val notification = buildNotification(statusText)
        val nm = getSystemService(android.app.NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun buildNotification(statusText: String = "Active"): Notification {
        val launchIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, WatchBridgeService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, WatchBridgeApp.SERVICE_CHANNEL_ID)
            .setContentTitle(getString(R.string.service_notification_title))
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_galaxios)
            .setContentIntent(pendingIntent)
            .addAction(R.drawable.ic_galaxios, "Stop", stopPendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }
}
