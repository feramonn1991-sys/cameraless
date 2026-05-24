package com.cameraless.blocker

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground service that opens every camera on the device and keeps it open,
 * preventing any other app from acquiring the camera while the service is alive.
 *
 * This is the only mechanism that reliably blocks camera access on Android 13+ for a
 * regular application: DevicePolicyManager.setCameraDisabled has been a no-op for
 * non-DeviceOwner/non-ProfileOwner admins since Android 12.
 */
class CameraHoldService : Service() {

    private lateinit var cameraManager: CameraManager
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val opened = ConcurrentHashMap<String, CameraDevice>()
    @Volatile private var reopenAllowed = true

    private val availabilityCallback = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
            // Some camera that was previously in use was just released.
            // Reclaim it if we are supposed to be holding it.
            if (reopenAllowed && !opened.containsKey(cameraId)) {
                handler?.postDelayed({ openCamera(cameraId) }, REOPEN_DELAY_MS)
            }
        }

        override fun onCameraUnavailable(cameraId: String) {
            // Another app currently holds it; we will reclaim it via onCameraAvailable
            // when it becomes free.
        }
    }

    override fun onCreate() {
        super.onCreate()
        cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        thread = HandlerThread("cameraless-hold").also { it.start() }
        handler = Handler(thread!!.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopBlocking()
            stopSelf()
            return START_NOT_STICKY
        }

        // If the camera permission is missing we cannot start a camera-type foreground
        // service on Android 14+. Bail out without crashing.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }

        startInForeground()
        reopenAllowed = true
        cameraManager.registerAvailabilityCallback(availabilityCallback, handler)
        openAllCameras()
        prefs().edit().putBoolean(KEY_BLOCKED, true).apply()
        broadcastState(true)
        return START_STICKY
    }

    private fun startInForeground() {
        ensureChannel()

        val stopIntent = Intent(this, CameraHoldService::class.java).apply {
            action = ACTION_STOP
        }
        val pendingStop = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(0, getString(R.string.notif_stop), pendingStop)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA,
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = getString(R.string.notif_channel_desc)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun openAllCameras() {
        val ids = try {
            cameraManager.cameraIdList
        } catch (e: CameraAccessException) {
            Log.w(TAG, "cameraIdList failed", e)
            emptyArray()
        }
        for (id in ids) openCamera(id)
    }

    private fun openCamera(cameraId: String) {
        if (!reopenAllowed) return
        if (opened.containsKey(cameraId)) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED) return

        try {
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (!reopenAllowed) {
                        camera.close()
                        return
                    }
                    opened[cameraId] = camera
                    Log.d(TAG, "Opened camera $cameraId; total held=${opened.size}")
                }

                override fun onDisconnected(camera: CameraDevice) {
                    opened.remove(cameraId)
                    try { camera.close() } catch (_: Throwable) {}
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    opened.remove(cameraId)
                    try { camera.close() } catch (_: Throwable) {}
                    Log.w(TAG, "Camera $cameraId open error=$error")
                    if (reopenAllowed) {
                        handler?.postDelayed({ openCamera(cameraId) }, REOPEN_DELAY_MS)
                    }
                }
            }, handler)
        } catch (e: CameraAccessException) {
            Log.w(TAG, "openCamera failed for $cameraId", e)
            if (reopenAllowed) {
                handler?.postDelayed({ openCamera(cameraId) }, REOPEN_DELAY_MS)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "openCamera security exception", e)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "openCamera illegal arg", e)
        }
    }

    private fun stopBlocking() {
        reopenAllowed = false
        try {
            cameraManager.unregisterAvailabilityCallback(availabilityCallback)
        } catch (_: Throwable) {}
        for ((id, dev) in opened) {
            try { dev.close() } catch (_: Throwable) {}
            Log.d(TAG, "Closed camera $id")
        }
        opened.clear()
        prefs().edit().putBoolean(KEY_BLOCKED, false).apply()
        broadcastState(false)
    }

    override fun onDestroy() {
        stopBlocking()
        thread?.quitSafely()
        thread = null
        handler = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun prefs(): SharedPreferences =
        getSharedPreferences(PREFS, MODE_PRIVATE)

    private fun broadcastState(blocked: Boolean) {
        sendBroadcast(
            Intent(ACTION_STATE)
                .setPackage(packageName)
                .putExtra(EXTRA_BLOCKED, blocked)
        )
    }

    companion object {
        private const val TAG = "CameraHoldService"
        private const val CHANNEL_ID = "cameraless_hold"
        private const val NOTIF_ID = 1
        private const val REOPEN_DELAY_MS = 800L
        const val PREFS = "cameraless_prefs"
        const val KEY_BLOCKED = "camera_blocked"
        const val ACTION_STOP = "com.cameraless.blocker.action.STOP"
        const val ACTION_STATE = "com.cameraless.blocker.action.STATE_CHANGED"
        const val EXTRA_BLOCKED = "blocked"

        fun start(context: Context) {
            val intent = Intent(context, CameraHoldService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, CameraHoldService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun isBlocked(context: Context): Boolean {
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_BLOCKED, false)
        }
    }
}
