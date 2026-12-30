package com.smartcompose.coach

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvPermStatus: TextView

    private val notifyLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        updatePermissionStatus()
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val svc = Intent(this, CoachForegroundService::class.java).apply {
                action = CoachForegroundService.ACTION_START_AI
                putExtra(CoachForegroundService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(CoachForegroundService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, svc)
            launchSamsungNativeCamera()
        } else {
            Toast.makeText(this, "未允许画面分析，可先使用「极速模式」", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvPermStatus = findViewById(R.id.tvPermStatus)

        findViewById<Button>(R.id.btnGrantOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "悬浮窗权限已开启", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnGrantNotify).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                Toast.makeText(this, "当前安卓版本无需单独申请通知权限", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnStartAiMode).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "请先点击上方开启「悬浮窗权限」", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(mpm.createScreenCaptureIntent())
        }

        findViewById<Button>(R.id.btnStartExpressMode).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "请先点击上方开启「悬浮窗权限」", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val svc = Intent(this, CoachForegroundService::class.java).apply {
                action = CoachForegroundService.ACTION_START_EXPRESS
            }
            ContextCompat.startForegroundService(this, svc)
            launchSamsungNativeCamera()
        }

        findViewById<Button>(R.id.btnStopCoach).setOnClickListener {
            val stop = Intent(this, CoachForegroundService::class.java).apply {
                action = CoachForegroundService.ACTION_STOP
            }
            startService(stop)
            Toast.makeText(this, "已关闭悬浮构图教练", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStatus()
    }

    private fun updatePermissionStatus() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasNotify = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val overlayStr = if (hasOverlay) "✓ 悬浮窗已允许" else "✗ 悬浮窗未开启"
        val notifyStr = if (hasNotify) "✓ 通知已允许" else "✗ 建议开启通知"
        tvPermStatus.text = "$overlayStr   |   $notifyStr"
    }

    private fun launchSamsungNativeCamera() {
        try {
            val samsungCam = packageManager.getLaunchIntentForPackage("com.sec.android.app.camera")
            if (samsungCam != null) {
                samsungCam.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(samsungCam)
                return
            }
        } catch (_: Exception) {}

        try {
            val fallback = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(fallback)
        } catch (_: Exception) {
            Toast.makeText(this, "悬浮层已启动，请直接打开桌面相机拍照", Toast.LENGTH_SHORT).show()
        }
    }
}
