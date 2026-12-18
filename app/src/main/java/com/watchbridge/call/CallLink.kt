package com.watchbridge.call

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context

/**
 * The second Bluetooth link to the iPhone, the one phone calls use (hands-free, over classic
 * Bluetooth). Notifications, and with them WhatsApp's call alerts, come over Bluetooth Low
 * Energy; the watch's own phone app only rings for a call while this link is up too.
 *
 * Only the iPhone opens that link, and once it has dropped (out of range, Bluetooth off, a
 * restart) it doesn't come back by itself. The watch can't ask for it either: neither a
 * classic Bluetooth connection nor knocking on the iPhone's hands-free service makes the
 * iPhone reconnect (tried in December 2026). Tapping the watch under Settings > Bluetooth on
 * the iPhone does.
 */
object CallLink {

    /** BluetoothProfile.HEADSET_CLIENT: the watch's side of the hands-free link. Not public. */
    private const val HEADSET_CLIENT = 16

    @SuppressLint("MissingPermission")
    fun isUp(context: Context): Boolean = runCatching {
        context.getSystemService(BluetoothManager::class.java)?.adapter
            ?.getProfileConnectionState(HEADSET_CLIENT) == BluetoothAdapter.STATE_CONNECTED
    }.getOrDefault(false)
}
