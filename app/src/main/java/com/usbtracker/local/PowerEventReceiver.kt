package com.usbtracker.local

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper

/** Receives system power events even when the dashboard/service process is not active. */
class PowerEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_POWER_CONNECTED && action != Intent.ACTION_POWER_DISCONNECTED) return

        val pending = goAsync()
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                BatteryHealth.onPowerStateChanged(context, expectedPlugged = action == Intent.ACTION_POWER_CONNECTED)
                if (!Prefs.isMonitoringEnabled(context)) return@postDelayed
                val sourceType = if (action == Intent.ACTION_POWER_CONNECTED) {
                    currentPowerSourceType(context) ?: "Other power"
                } else null
                UsbDatabase(context).syncPowerState(
                    sourceType = sourceType,
                    timestamp = System.currentTimeMillis(),
                    estimated = false,
                    note = ""
                )
                context.sendBroadcast(Intent(MonitorService.ACTION_REFRESH).setPackage(context.packageName))
            } catch (_: Exception) {
                // A power-log failure must not interfere with Android's charging behavior.
            } finally {
                pending.finish()
            }
        }, 300L)
    }

    private fun currentPowerSourceType(context: Context): String? {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        return when {
            (plugged and BatteryManager.BATTERY_PLUGGED_USB) != 0 -> "USB power"
            (plugged and BatteryManager.BATTERY_PLUGGED_AC) != 0 -> "AC power"
            (plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0 -> "Wireless power"
            plugged != 0 -> "Other power"
            else -> null
        }
    }
}
