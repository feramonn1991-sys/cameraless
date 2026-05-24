package com.cameraless.blocker

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * Kept for backward compatibility — older installs may have this admin enabled.
 * No longer used by the camera-blocking logic; the actual blocking is performed by
 * [CameraHoldService] which works on devices where DevicePolicyManager.setCameraDisabled
 * is a no-op (Android 12+ for non-DO/PO admins).
 */
class CameraAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        Toast.makeText(context, R.string.admin_enabled, Toast.LENGTH_SHORT).show()
    }

    override fun onDisabled(context: Context, intent: Intent) {
        super.onDisabled(context, intent)
        Toast.makeText(context, R.string.admin_disabled, Toast.LENGTH_SHORT).show()
    }

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        return context.getString(R.string.admin_disable_warning)
    }
}
