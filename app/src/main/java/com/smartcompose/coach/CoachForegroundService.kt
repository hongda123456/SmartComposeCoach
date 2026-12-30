package com.smartcompose.coach

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlin.math.atan2
import kotlin.math.sqrt

class CoachForegroundService : Service(), SensorEventListener {

    companion object {
        const val ACTION_START_AI = "com.smartcompose.coach.START_AI"
        const val ACTION_START_EXPRESS = "com.smartcompose.coach.START_EXPRESS"
        const val ACTION_STOP = "com.smartcompose.coach.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "smart_compose_coach_channel"
        private const val NOTIF_ID = 1001

        @Volatile
        var isRunning: Boolean = false
    }

    private lateinit var windowManager: WindowManager
    private lateinit var sensorManager: SensorManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sceneAnalyzer = SceneAnalyzer()

    private var overlayView: OverlayView? = null
    private var miniControlView: LinearLayout? = null
    private var modeButtonView: TextView? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var selectedMode: PhotoScene = PhotoScene.AUTO
    private var rollDeg: Float = 0f
    private var pitchDeg: Float = 0f
    private var aiModeActive: Boolean = false
    private var lastAnalysisMs: Long = 0L
    private var vibratedOnGood: Boolean = false

    private val sensorTicker = object : Runnable {
        override fun run() {
            if (!aiModeActive) {
                val st = sceneAnalyzer.evaluateSensorOnly(selectedMode, rollDeg, pitchDeg)
                applyCoachState(st)
            }
            mainHandler.postDelayed(this, 180L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_AI -> {
                startForegroundSafe(useMediaProjection = true)
                setupOverlaysIfNeeded()
                registerSensors()
                val rc = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (rc == Activity.RESULT_OK && data != null) {
                    startScreenAnalyzer(rc, data)
                } else {
                    aiModeActive = false
                }
                mainHandler.removeCallbacks(sensorTicker)
                mainHandler.post(sensorTicker)
                isRunning = true
            }
            ACTION_START_EXPRESS, null -> {
                startForegroundSafe(useMediaProjection = false)
                setupOverlaysIfNeeded()
                registerSensors()
                aiModeActive = false
                mainHandler.removeCallbacks(sensorTicker)
                mainHandler.post(sensorTicker)
                isRunning = true
            }
        }
        return START_STICKY
    }

    private fun startForegroundSafe(useMediaProjection: Boolean) {
        val stopIntent = Intent(this, CoachForegroundService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("构图小助手正在运行")
            .setContentText(if (useMediaProjection) "AI 7大场景实时构图引导中（纯本地）" else "极速陀螺仪水平引导中")
            .setSmallIcon(R.drawable.ic_tile_camera)
            .setOngoing(true)
            .addAction(0, "关闭悬浮教练", stopPending)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val fgsType = if (useMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            startForeground(NOTIF_ID, notif, fgsType)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && useMediaProjection) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun setupOverlaysIfNeeded() {
        if (overlayView == null) {
            val view = OverlayView(this)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            windowManager.addView(view, params)
            overlayView = view
        }

        if (miniControlView == null) {
            val density = resources.displayMetrics.density
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding((8 * density).toInt(), (5 * density).toInt(), (8 * density).toInt(), (5 * density).toInt())
                setBackgroundColor(Color.argb(215, 20, 24, 33))
            }

            val btnMode = TextView(this).apply {
                text = "场景: ${selectedMode.displayName}"
                setTextColor(Color.parseColor("#F59E0B"))
                textSize = 12f
                setPadding((6 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
                setOnClickListener {
                    val values = PhotoScene.values()
                    val nextIdx = (values.indexOf(selectedMode) + 1) % values.size
                    selectedMode = values[nextIdx]
                    text = "场景: ${selectedMode.displayName}"
                }
            }
            modeButtonView = btnMode

            val btnClose = TextView(this).apply {
                text = " ✕ 关闭 "
                setTextColor(Color.parseColor("#FCA5A5"))
                textSize = 12f
                setPadding((6 * density).toInt(), (4 * density).toInt(), (6 * density).toInt(), (4 * density).toInt())
                setOnClickListener { stopSelf() }
            }

            box.addView(btnMode)
            box.addView(btnClose)

            val ctrlParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = (12 * density).toInt()
                y = (44 * density).toInt()
            }
            windowManager.addView(box, ctrlParams)
            miniControlView = box
        }
    }

    private fun startScreenAnalyzer(resultCode: Int, data: Intent) {
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpm.getMediaProjection(resultCode, data) ?: return
            mediaProjection = projection
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    aiModeActive = false
                }
            }, mainHandler)

            val capW = 180
            val capH = 320
            val reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
            imageReader = reader

            virtualDisplay = projection.createVirtualDisplay(
                "SmartComposeAnalyzer",
                capW, capH, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, mainHandler
            )

            aiModeActive = true
            reader.setOnImageAvailableListener({ r ->
                val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                val now = System.currentTimeMillis()
                if (now - lastAnalysisMs < 380L) {
                    img.close()
                    return@setOnImageAvailableListener
                }
                lastAnalysisMs = now

                try {
                    val plane = img.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * capW
                    val rawBmp = Bitmap.createBitmap(
                        capW + rowPadding / pixelStride,
                        capH,
                        Bitmap.Config.ARGB_8888
                    )
                    rawBmp.copyPixelsFromBuffer(buffer)
                    val cropped = Bitmap.createBitmap(rawBmp, 0, 0, capW, capH)
                    rawBmp.recycle()

                    sceneAnalyzer.analyzeFrame(cropped, selectedMode, rollDeg, pitchDeg) { st ->
                        cropped.recycle()
                        applyCoachState(st)
                    }
                } catch (_: Exception) {
                    // Ignore transient frame copy errors
                } finally {
                    img.close()
                }
            }, mainHandler)
        } catch (_: Exception) {
            aiModeActive = false
        }
    }

    private fun applyCoachState(st: CoachState) {
        overlayView?.updateState(st)
        if (st.status == CoachStatus.GOOD && !vibratedOnGood) {
            vibratedOnGood = true
            triggerGentleBuzz()
        } else if (st.status != CoachStatus.GOOD) {
            vibratedOnGood = false
        }
    }

    private fun triggerGentleBuzz() {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vibrator.vibrate(VibrationEffect.createOneShot(25L, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }

    private fun registerSensors() {
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        accel?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        event ?: return
        val gx = event.values[0]
        val gy = event.values[1]
        val gz = event.values[2]
        // Compute natural portrait phone roll (left/right tilt) and pitch (up/down tilt)
        val rawRoll = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
        val horiz = sqrt((gx * gx + gy * gy).toDouble()).toFloat().coerceAtLeast(0.01f)
        val rawPitch = Math.toDegrees(atan2(gz.toDouble(), horiz.toDouble())).toFloat()

        // Smooth low-pass filter so spirit level never jitters
        rollDeg = rollDeg * 0.72f + rawRoll * 0.28f
        pitchDeg = pitchDeg * 0.72f + (-rawPitch) * 0.28f
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "构图小助手悬浮服务",
                NotificationManager.IMPORTANCE_LOW
            )
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        }
    }

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacks(sensorTicker)
        sensorManager.unregisterListener(this)
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { mediaProjection?.stop() } catch (_: Exception) {}
        try { overlayView?.let { windowManager.removeView(it) } } catch (_: Exception) {}
        try { miniControlView?.let { windowManager.removeView(it) } } catch (_: Exception) {}
        sceneAnalyzer.close()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
