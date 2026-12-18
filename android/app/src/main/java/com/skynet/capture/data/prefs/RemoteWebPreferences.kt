package com.skynet.capture.data.prefs

import android.content.Context
import java.util.UUID

/** Small persistent identity used by the LAN web console.
 *
 * The ID survives app updates and lets a browser distinguish two phones even
 * when their DHCP addresses change. Session credentials are intentionally kept
 * in the service process and are invalidated when the service stops.
 */
class RemoteWebPreferences(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "skynet_remote_web"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_NAME = "device_name"
    }

    val deviceId: String
        get() {
            val existing = prefs.getString(KEY_DEVICE_ID, null)
            if (!existing.isNullOrBlank()) return existing
            val generated = UUID.randomUUID().toString()
            prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
            return generated
        }

    var deviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, null).orEmpty()
        set(value) = prefs.edit().putString(KEY_DEVICE_NAME, value.trim()).apply()
}
