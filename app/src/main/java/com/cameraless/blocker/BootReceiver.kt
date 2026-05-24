package com.cameraless.blocker

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Restores the camera-blocking state after device boot if the user had it enabled
 * before the device was shut down.
 *
 * On Android 14+ a camera-type foreground service cannot be cold-started from the
 * background (including from BOOT_COMPLETED). In that case we leave the service
 * stopped and the user must re-enable blocking manually from the app.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED) return

        // Android 14+: cannot start a "camera" FGS from background context. Skip.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return

        val wasBlocked = context.getSharedPreferences(
            CameraHoldService.PREFS, Context.MODE_PRIVATE
        ).getBoolean(CameraHoldService.KEY_BLOCKED, false)

        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

        if (wasBlocked && hasPerm) {
            CameraHoldService.start(context)
        }
    }
}
