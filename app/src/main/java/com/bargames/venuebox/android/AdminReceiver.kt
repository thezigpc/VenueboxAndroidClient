package com.bargames.venuebox.android

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log

/**
 * Kiosk lock, full version. Only active when staff made Venuebox the device owner on a freshly
 * reset tablet (`adb shell dpm set-device-owner com.bargames.venuebox/.android.AdminReceiver`).
 * Then the screen is pinned without Android's "App is pinned" question (which anyone could
 * refuse) and Venuebox is the home app without a chooser. Without it, the kiosk lock uses
 * ordinary screen pinning.
 */
class AdminReceiver : DeviceAdminReceiver() {
    companion object {
        fun component(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)

        private fun dpm(ctx: Context) = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

        fun isOwner(ctx: Context) = dpm(ctx).isDeviceOwnerApp(ctx.packageName)

        /** As device owner: lock task allowed for us (silent), and Venuebox the home app. */
        fun prepareLock(ctx: Context) {
            if (!isOwner(ctx)) return
            val d = dpm(ctx)
            try {
                d.setLockTaskPackages(component(ctx), arrayOf(ctx.packageName))
                val home = IntentFilter(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addCategory(Intent.CATEGORY_DEFAULT)
                }
                d.addPersistentPreferredActivity(component(ctx), home, ComponentName(ctx.packageName, "com.bargames.venuebox.android.HomeAlias"))
            } catch (e: Exception) {
                Log.w(TAG, "kiosk lock: device owner setup failed (${e.javaClass.simpleName})")
            }
        }

        /** Lock off: the normal home chooser comes back (still device owner). */
        fun releaseLock(ctx: Context) {
            if (!isOwner(ctx)) return
            try {
                dpm(ctx).clearPackagePersistentPreferredActivities(component(ctx), ctx.packageName)
                dpm(ctx).setLockTaskPackages(component(ctx), arrayOf())
            } catch (e: Exception) {
                Log.w(TAG, "kiosk lock: release failed (${e.javaClass.simpleName})")
            }
        }

        /** Gives the device back: Venuebox stops being its owner (staff, from the panel). */
        @Suppress("DEPRECATION")
        fun giveUpOwner(ctx: Context) {
            if (!isOwner(ctx)) return
            releaseLock(ctx)
            try {
                dpm(ctx).clearDeviceOwnerApp(ctx.packageName)
                Log.i(TAG, "kiosk lock: no longer the device owner")
            } catch (e: Exception) {
                Log.w(TAG, "kiosk lock: couldn't stop being the device owner (${e.javaClass.simpleName})")
            }
        }
    }
}
