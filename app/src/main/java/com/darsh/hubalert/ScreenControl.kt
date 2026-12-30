package com.darsh.hubalert

import android.accessibilityservice.AccessibilityService
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Accessibility service whose only job is to turn the screen off (same as pressing power).
 * It reads nothing on screen. Using it keeps fingerprint / face unlock working afterwards.
 */
class ScreenOffService : AccessibilityService() {
    companion object {
        @Volatile
        var instance: ScreenOffService? = null
            private set
    }

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        stopped()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopped()
        super.onDestroy()
    }

    private fun stopped() {
        if (instance !== this) return
        instance = null
        // Android takes away the windows this service showed (the pop-up), so let go of it too.
        PopupAlert.serviceStopped()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun lockScreen(): Boolean = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
}

/** Optional backup: device admin can also lock the screen. */
class AdminReceiver : DeviceAdminReceiver()

object ScreenControl {
    fun adminComponent(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)

    fun adminActive(ctx: Context): Boolean =
        ctx.getSystemService(DevicePolicyManager::class.java).isAdminActive(adminComponent(ctx))

    fun accessibilityEnabled(ctx: Context): Boolean {
        val enabled = Settings.Secure.getString(
            ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val me = ComponentName(ctx, ScreenOffService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    /** Turns the screen off. Returns false if no method is set up. */
    fun turnOff(ctx: Context): Boolean {
        ScreenOffService.instance?.let { if (it.lockScreen()) return true }
        if (adminActive(ctx)) {
            try {
                ctx.getSystemService(DevicePolicyManager::class.java).lockNow()
                return true
            } catch (e: SecurityException) {
                // fall through
            }
        }
        return false
    }
}
