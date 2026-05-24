package com.cameraless.blocker

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.CompoundButton
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.cameraless.blocker.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            // Ask for notification permission if needed, then start.
            requestNotificationPermissionThenStart()
        } else {
            binding.cameraSwitch.isChecked = false
            refreshUi()
            // Direct user to settings if they permanently denied.
            if (!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                openAppSettings()
            }
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Start regardless — notification permission is only required for the visible
        // notification on Android 13+. The service itself still runs without it.
        startBlocking()
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshUi()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setTitle(R.string.app_name)
        binding.versionText.text = getString(
            R.string.version_format,
            BuildConfig.VERSION_NAME,
            Build.VERSION.SDK_INT
        )

        binding.cameraSwitch.setOnCheckedChangeListener(toggleListener)

        binding.openSettingsButton.setOnClickListener { openAppSettings() }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(CameraHoldService.ACTION_STATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(stateReceiver, filter)
        }
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(stateReceiver)
        } catch (_: IllegalArgumentException) {}
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private val toggleListener = CompoundButton.OnCheckedChangeListener { button, isChecked ->
        if (!button.isPressed) return@OnCheckedChangeListener
        if (isChecked) {
            startBlockingFlow()
        } else {
            CameraHoldService.stop(this)
        }
    }

    private fun startBlockingFlow() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        requestNotificationPermissionThenStart()
    }

    private fun requestNotificationPermissionThenStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        startBlocking()
    }

    private fun startBlocking() {
        CameraHoldService.start(this)
        // Optimistically refresh; broadcast will reconcile.
        binding.cameraSwitch.isChecked = true
        refreshUi()
    }

    private fun refreshUi() {
        val hasCameraPerm = ContextCompat.checkSelfPermission(
            this, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        val blocked = CameraHoldService.isBlocked(this)

        binding.cameraSwitch.setOnCheckedChangeListener(null)
        binding.cameraSwitch.isChecked = blocked
        binding.cameraSwitch.setOnCheckedChangeListener(toggleListener)

        binding.cameraStateText.setText(
            if (blocked) R.string.camera_state_blocked else R.string.camera_state_active
        )

        binding.statusText.setText(
            if (hasCameraPerm) R.string.status_permission_granted
            else R.string.status_permission_needed
        )

        // The "open security settings" button is repurposed as "open app settings"
        // so users can grant the camera permission if they previously denied it.
        binding.openSettingsButton.visibility =
            if (!hasCameraPerm) android.view.View.VISIBLE else android.view.View.GONE
        binding.openSettingsButton.setText(R.string.open_app_settings)

        // The legacy "enable admin" button is hidden: Device Admin can no longer
        // disable the camera on Android 12+, so we don't expose it.
        binding.enableAdminButton.visibility = android.view.View.GONE
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }
}
