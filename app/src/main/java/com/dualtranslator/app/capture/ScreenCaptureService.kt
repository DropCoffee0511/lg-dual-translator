package com.dualtranslator.app.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.dualtranslator.app.R
import com.dualtranslator.app.ui.MainActivity

class ScreenCaptureService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var displayManager: DisplayManager? = null
    private var projectionManager: MediaProjectionManager? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var imageThread: HandlerThread? = null
    private var imageHandler: Handler? = null

    private var isSessionActive = false
    private var isForeground = false
    private var displayListenerRegistered = false

    private var currentWidth = 0
    private var currentHeight = 0
    private var currentDensityDpi = 0

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            cleanup(stopService = true)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            syncCaptureSizeWithDisplay()
        }
    }

    private fun syncCaptureSizeWithDisplay() {
        val metrics = readDefaultDisplayMetrics() ?: return
        val newWidth = metrics.widthPixels
        val newHeight = metrics.heightPixels
        val newDensityDpi = metrics.densityDpi
        if (newWidth <= 0 || newHeight <= 0) return

        CaptureRepository.withFrameLock {
            if (!isSessionActive) return@withFrameLock
            val vd = virtualDisplay ?: return@withFrameLock
            val handler = imageHandler ?: return@withFrameLock
            // 밝기·주사율 변화에도 콜백이 불리므로 실제 크기나 밀도가 바뀐 경우에만 리더를 교체한다.
            if (
                newWidth == currentWidth &&
                newHeight == currentHeight &&
                newDensityDpi == currentDensityDpi
            ) {
                return@withFrameLock
            }

            val oldReader = imageReader
            val newReader = createImageReader(newWidth, newHeight, handler)

            CaptureRepository.onDisplayResizedLocked(newWidth, newHeight, newDensityDpi)
            currentWidth = newWidth
            currentHeight = newHeight
            currentDensityDpi = newDensityDpi
            imageReader = newReader

            vd.resize(newWidth, newHeight, newDensityDpi)
            vd.setSurface(newReader.surface)
            oldReader?.setOnImageAvailableListener(null, null)
            oldReader?.close()
        }
    }

    override fun onCreate() {
        super.onCreate()
        displayManager = getSystemService(DisplayManager::class.java)
        projectionManager = getSystemService(MediaProjectionManager::class.java)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            cleanup(stopService = true)
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
        // Android 10+ mediaProjection 정책상 getMediaProjection보다 startForeground가 반드시 먼저 실행되어야 한다.
        startForeground(
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
        )
        isForeground = true

        val hasResultCode = intent?.hasExtra(EXTRA_RESULT_CODE) == true
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        // 2인자 Intent.getParcelableExtra는 API 33 전용이라 Android 12(V50S) 호환을 위해 IntentCompat을 쓴다.
        val resultData = intent?.let {
            IntentCompat.getParcelableExtra(it, EXTRA_RESULT_DATA, Intent::class.java)
        }
        if (!hasResultCode || resultCode != Activity.RESULT_OK || resultData == null) {
            cleanup(stopService = true, errorMessage = getString(R.string.capture_error_invalid_intent))
            return START_NOT_STICKY
        }

        // 이미 실행 중이던 캡처 세션이 있으면 포그라운드 상태는 유지한 채 이전 리소스만 먼저 정리한다.
        releaseSessionResources(errorMessage = null, resetStatus = false)

        val metrics = readDefaultDisplayMetrics()
        if (metrics == null || metrics.widthPixels <= 0 || metrics.heightPixels <= 0) {
            cleanup(stopService = true, errorMessage = getString(R.string.capture_error_display_unavailable))
            return START_NOT_STICKY
        }

        val projection = try {
            projectionManager?.getMediaProjection(resultCode, resultData)
        } catch (_: SecurityException) {
            null
        }
        if (projection == null) {
            cleanup(stopService = true, errorMessage = getString(R.string.capture_error_projection_failed))
            return START_NOT_STICKY
        }

        projection.registerCallback(projectionCallback, mainHandler)

        val thread = HandlerThread(IMAGE_THREAD_NAME).apply { start() }
        val handler = Handler(thread.looper)
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val densityDpi = metrics.densityDpi
        val reader = createImageReader(width, height, handler)

        imageThread = thread
        imageHandler = handler

        CaptureRepository.withFrameLock {
            mediaProjection = projection
            imageReader = reader
            currentWidth = width
            currentHeight = height
            currentDensityDpi = densityDpi
            isSessionActive = true
            CaptureRepository.onSessionStartedLocked(width, height, densityDpi)
        }

        val createdDisplay = try {
            projection.createVirtualDisplay(
                VIRTUAL_DISPLAY_NAME,
                width,
                height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler,
            )
        } catch (_: RuntimeException) {
            null
        }
        if (createdDisplay == null) {
            cleanup(stopService = true, errorMessage = getString(R.string.capture_error_projection_failed))
            return START_NOT_STICKY
        }

        CaptureRepository.withFrameLock {
            virtualDisplay = createdDisplay
        }

        if (!displayListenerRegistered) {
            displayManager?.registerDisplayListener(displayListener, mainHandler)
            displayListenerRegistered = true
        }
        // 등록 전에 회전이 일어났을 수 있어 현재 크기와 맞춰본다. 크기가 같으면 아무 일도 하지 않는다.
        syncCaptureSizeWithDisplay()

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cleanup(stopService = false)
        super.onDestroy()
    }

    private fun createImageReader(width: Int, height: Int, handler: Handler): ImageReader {
        return ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MAX_IMAGES).apply {
            setOnImageAvailableListener(
                { reader ->
                    CaptureRepository.withFrameLock {
                        if (!isSessionActive || reader !== imageReader) return@withFrameLock
                        val image = try {
                            reader.acquireLatestImage()
                        } catch (_: IllegalStateException) {
                            null
                        } ?: return@withFrameLock
                        CaptureRepository.replaceFrameLocked(image, SystemClock.elapsedRealtime())
                    }
                },
                handler,
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun readDefaultDisplayMetrics(): DisplayMetrics? {
        // 보조 디스플레이의 Activity 컨텍스트와 무관하게 항상 기본 디스플레이의 물리 해상도를 읽는다.
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val metrics = DisplayMetrics().also { display.getRealMetrics(it) }
        // Android 12의 getRealMetrics는 이 프로세스의 창이 있는 디스플레이 구성에 맞춰 잘린다. 번역기는 보조 디스플레이에
        // 있으므로 메인 디스플레이가 회전해도 값이 바뀌지 않는다. 크기는 표시 모드와 회전으로 직접 구한다.
        val mode = display.mode
        val rotated = display.rotation == Surface.ROTATION_90 || display.rotation == Surface.ROTATION_270
        metrics.widthPixels = if (rotated) mode.physicalHeight else mode.physicalWidth
        metrics.heightPixels = if (rotated) mode.physicalWidth else mode.physicalHeight
        return metrics
    }

    private fun cleanup(stopService: Boolean, errorMessage: String? = null) {
        releaseSessionResources(errorMessage = errorMessage, resetStatus = true)
        if (isForeground) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            isForeground = false
        }
        if (stopService) {
            stopSelf()
        }
    }

    private fun releaseSessionResources(errorMessage: String?, resetStatus: Boolean) {
        if (displayListenerRegistered) {
            displayManager?.unregisterDisplayListener(displayListener)
            displayListenerRegistered = false
        }

        var projectionToStop: MediaProjection? = null
        CaptureRepository.withFrameLock {
            val wasActive = isSessionActive
            isSessionActive = false
            val vd = virtualDisplay
            virtualDisplay = null
            val reader = imageReader
            imageReader = null
            projectionToStop = mediaProjection
            mediaProjection = null
            currentWidth = 0
            currentHeight = 0
            currentDensityDpi = 0

            if (resetStatus) {
                CaptureRepository.onSessionStoppedLocked(
                    error = errorMessage,
                    preserveExistingError = !wasActive && errorMessage == null,
                )
            }

            vd?.setSurface(null)
            vd?.release()
            reader?.setOnImageAvailableListener(null, null)
            reader?.close()
        }

        projectionToStop?.let { proj ->
            proj.unregisterCallback(projectionCallback)
            proj.stop()
        }

        imageHandler = null
        imageThread?.quitSafely()
        imageThread = null
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.capture_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java)
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_APP,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            REQUEST_STOP_CAPTURE,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.capture_notification_title))
            .setContentText(getString(R.string.capture_notification_text))
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.capture_notification_stop), stopPendingIntent)
            .build()
    }

    companion object {
        private const val ACTION_START = "com.dualtranslator.app.capture.ACTION_START"
        private const val ACTION_STOP = "com.dualtranslator.app.capture.ACTION_STOP"
        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_RESULT_DATA = "extra_result_data"

        private const val CHANNEL_ID = "screen_capture_channel"
        private const val NOTIFICATION_ID = 1001
        private const val REQUEST_OPEN_APP = 1
        private const val REQUEST_STOP_CAPTURE = 2

        private const val VIRTUAL_DISPLAY_NAME = "DualTranslatorCapture"
        private const val IMAGE_THREAD_NAME = "ScreenCaptureFrames"
        private const val MAX_IMAGES = 3

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenCaptureService::class.java))
        }
    }
}
