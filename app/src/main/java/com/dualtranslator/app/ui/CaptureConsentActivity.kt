package com.dualtranslator.app.ui

import android.Manifest
import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.dualtranslator.app.R
import com.dualtranslator.app.capture.CaptureRepository
import com.dualtranslator.app.capture.ScreenCaptureService
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class CaptureConsentActivity : AppCompatActivity() {

    private var flowStarted = false
    private var captureDialogLaunched = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        launchCaptureConsentOnce()
    }

    private val captureConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ScreenCaptureService.start(this, result.resultCode, data)
        } else {
            Toast.makeText(
                applicationContext,
                R.string.notice_capture_consent_denied,
                Toast.LENGTH_SHORT,
            ).show()
        }
        finishWithoutAnimation()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (CaptureRepository.status.value.running) {
            if (activeInstanceRef?.get() == null) mutableConsentActive.value = false
            finishWithoutAnimation()
            return
        }

        val existing = activeInstanceRef?.get()
        if (existing != null && existing !== this && !existing.isFinishing && !existing.isDestroyed) {
            finishWithoutAnimation()
            return
        }
        activeInstanceRef = WeakReference(this)
        mutableConsentActive.value = true

        flowStarted = savedInstanceState?.getBoolean(KEY_FLOW_STARTED, false) ?: false
        captureDialogLaunched = savedInstanceState?.getBoolean(KEY_CAPTURE_LAUNCHED, false) ?: false

        // 프로세스·액티비티 재생성 시 시스템 동의창이 중복으로 뜨지 않도록 savedInstanceState를 확인한다.
        if (!flowStarted) {
            flowStarted = true
            startPermissionOrConsentFlow()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_FLOW_STARTED, flowStarted)
        outState.putBoolean(KEY_CAPTURE_LAUNCHED, captureDialogLaunched)
    }

    override fun onDestroy() {
        if (activeInstanceRef?.get() === this) {
            activeInstanceRef = null
            lastLaunchAtMs = 0L
            if (!isChangingConfigurations) {
                mutableConsentActive.value = false
            }
        }
        super.onDestroy()
    }

    private fun startPermissionOrConsentFlow() {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !notificationPermissionAsked &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionAsked = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        launchCaptureConsentOnce()
    }

    private fun launchCaptureConsentOnce() {
        if (captureDialogLaunched) return
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            finishWithoutAnimation()
            return
        }
        captureDialogLaunched = true
        captureConsentLauncher.launch(manager.createScreenCaptureIntent())
    }

    @Suppress("DEPRECATION")
    private fun finishWithoutAnimation() {
        if (activeInstanceRef?.get() === this) {
            activeInstanceRef = null
            lastLaunchAtMs = 0L
            mutableConsentActive.value = false
        }
        finish()
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val KEY_FLOW_STARTED = "flow_started"
        private const val KEY_CAPTURE_LAUNCHED = "capture_launched"
        private const val LAUNCH_DEBOUNCE_MS = 800L

        private var activeInstanceRef: WeakReference<CaptureConsentActivity>? = null
        private var lastLaunchAtMs: Long = 0L
        private var notificationPermissionAsked: Boolean = false

        private val mutableConsentActive = MutableStateFlow(false)
        val consentActive: StateFlow<Boolean> = mutableConsentActive.asStateFlow()

        fun launch(context: Context) {
            if (CaptureRepository.status.value.running) return
            val existing = activeInstanceRef?.get()
            if (existing != null && !existing.isFinishing && !existing.isDestroyed) {
                return
            }
            val now = SystemClock.elapsedRealtime()
            if (lastLaunchAtMs != 0L && now - lastLaunchAtMs < LAUNCH_DEBOUNCE_MS) {
                return
            }
            lastLaunchAtMs = now
            mutableConsentActive.value = true

            val intent = Intent(context, CaptureConsentActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            // 보조 디스플레이에서 MediaProjectionPermissionActivity가 무한 재시작되는 문제를 피하기 위해 항상 기본 디스플레이에 띄운다.
            val options = ActivityOptions.makeBasic()
                .setLaunchDisplayId(Display.DEFAULT_DISPLAY)
                .toBundle()
            try {
                context.startActivity(intent, options)
            } catch (e: RuntimeException) {
                lastLaunchAtMs = 0L
                mutableConsentActive.value = false
                throw e
            }
        }
    }
}
