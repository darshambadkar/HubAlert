package com.darsh.hubalert

import android.app.Application
import com.google.android.material.color.DynamicColors

class HubAlertApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Material You: take the app's colors from the wallpaper on Android 12 and newer.
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
