package com.therealjidenna.ambra

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Starts Ambra's message connection after the phone restarts or Ambra is updated,
 * so messages and alerts arrive again as soon as the phone is back online.
 * If nobody is signed in, the service stops itself.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        runCatching {
            context.startForegroundService(Intent(context, MessageWatcher::class.java))
        }
    }
}
