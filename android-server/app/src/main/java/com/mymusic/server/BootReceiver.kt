package com.mymusic.server

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/** Starts the server after reboot when the user enabled auto-start. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Prefs.isAutoStartEnabled(context) || !Prefs.hasFolder(context)) return
        runCatching {
            val service = Intent(context, ServerService::class.java)
                .setAction(ServerService.ACTION_START)
            ContextCompat.startForegroundService(context, service)
        }
    }
}
