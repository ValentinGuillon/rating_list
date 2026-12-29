package com.valenting.ratinglist

import android.app.Application
import com.valenting.ratinglist.data.cloud.CloudRuntime
import com.valenting.ratinglist.data.reminders.ReminderRuntime

class RatingListApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ReminderRuntime.get(this).start()
        CloudRuntime.get(this).start()
    }
}
