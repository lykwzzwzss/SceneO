package com.omarea.vtools

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.omarea.vtools.services.BootService


class ReceiverBoot : BroadcastReceiver() {
    companion object {
        var bootCompleted: Boolean = false
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (bootCompleted || (intent.action != Intent.ACTION_BOOT_COMPLETED &&
                intent.action != Intent.ACTION_LOCKED_BOOT_COMPLETED)) {
            return
        }

        try {
            val service = Intent(context, BootService::class.java)
            context.startForegroundService(service)
            bootCompleted = true
        } catch (ex: Exception) {
            android.util.Log.w("ReceiverBoot", "Unable to start boot service", ex)
        }
    }
}
