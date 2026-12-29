package uz.bilol.assistant

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && SecurePrefs.isWakeEnabled(context)) {
            ContextCompat.startForegroundService(context, Intent(context, BilolWakeService::class.java))
        }
    }
}
