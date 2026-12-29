package com.valenting.ratinglist.data.reminders

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.*

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val runtime = ReminderRuntime.get(context)
                when (intent.action) {
                    ReminderRuntime.ACTION_ALARM -> runtime.deliver(intent.getStringExtra(ReminderRuntime.EXTRA_TOKEN))
                    Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED ->
                        runtime.safeReconcile(force = true, discardPending = true)
                    Intent.ACTION_MY_PACKAGE_REPLACED, AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED ->
                        runtime.safeReconcile(force = true)
                }
            } finally { pending.finish() }
        }
    }
}
