package com.dualtranslator.app.capture

import android.graphics.Bitmap
import android.media.Image
import java.nio.ByteBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CaptureStatus(
    val running: Boolean,
    val width: Int,
    val height: Int,
    val densityDpi: Int,
    val lastFrameAtMs: Long?,
    val error: String?,
)

object CaptureRepository {
    private val frameLock = Any()
    private var latestImage: Image? = null

    private val _status = MutableStateFlow(
        CaptureStatus(
            running = false,
            width = 0,
            height = 0,
            densityDpi = 0,
            lastFrameAtMs = null,
            error = null,
        ),
    )
    val status: StateFlow<CaptureStatus> = _status.asStateFlow()

    fun snapshot(): Bitmap? = withFrameLock {
        val image = latestImage ?: return@withFrameLock null
        try {
            val width = image.width
            val height = image.height
            val plane = image.planes.firstOrNull() ?: return@withFrameLock null
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowBytes = width * 4
            if (width <= 0 || height <= 0 || pixelStride < 4 || rowStride < width * pixelStride) {
                return@withFrameLock null
            }

            // 보관 중인 Image 버퍼의 position/limit을 건드리지 않도록 복제 뷰로 읽는다.
            val src = plane.buffer.duplicate()
            if (pixelStride == 4 && rowStride == rowBytes) {
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                src.position(0)
                src.limit(rowBytes * height)
                bitmap.copyPixelsFromBuffer(src)
                return@withFrameLock bitmap
            }

            // 마지막 행 뒤에 rowPadding 바이트가 없는 기기에서도 버퍼 부족 예외가 나지 않도록 행 단위로 패딩을 제거한다.
            val tight = ByteArray(rowBytes * height)
            if (pixelStride == 4) {
                for (y in 0 until height) {
                    src.position(y * rowStride)
                    src.get(tight, y * rowBytes, rowBytes)
                }
            } else {
                var dstOffset = 0
                for (y in 0 until height) {
                    var srcOffset = y * rowStride
                    for (x in 0 until width) {
                        tight[dstOffset] = src.get(srcOffset)
                        tight[dstOffset + 1] = src.get(srcOffset + 1)
                        tight[dstOffset + 2] = src.get(srcOffset + 2)
                        tight[dstOffset + 3] = src.get(srcOffset + 3)
                        dstOffset += 4
                        srcOffset += pixelStride
                    }
                }
            }

            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(tight))
            bitmap
        } catch (_: IllegalStateException) {
            null
        }
    }

    fun sampleGray(): ByteArray? = withFrameLock {
        val image = latestImage ?: return@withFrameLock null
        try {
            val plane = image.planes.firstOrNull() ?: return@withFrameLock null
            GraySampler.sample(
                buf = plane.buffer,
                width = image.width,
                height = image.height,
                rowStride = plane.rowStride,
                pixelStride = plane.pixelStride,
            )
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    internal fun <T> withFrameLock(block: () -> T): T = synchronized(frameLock) {
        block()
    }

    internal fun onSessionStartedLocked(width: Int, height: Int, densityDpi: Int) {
        closeLatestImageLocked()
        _status.value = CaptureStatus(
            running = true,
            width = width,
            height = height,
            densityDpi = densityDpi,
            lastFrameAtMs = null,
            error = null,
        )
    }

    internal fun replaceFrameLocked(newImage: Image, frameAtMs: Long) {
        val previous = latestImage
        latestImage = newImage
        previous?.close()
        _status.value = _status.value.copy(
            running = true,
            width = newImage.width,
            height = newImage.height,
            lastFrameAtMs = frameAtMs,
            error = null,
        )
    }

    internal fun onDisplayResizedLocked(width: Int, height: Int, densityDpi: Int) {
        closeLatestImageLocked()
        _status.value = _status.value.copy(
            width = width,
            height = height,
            densityDpi = densityDpi,
            lastFrameAtMs = null,
        )
    }

    internal fun onSessionStoppedLocked(error: String?, preserveExistingError: Boolean) {
        closeLatestImageLocked()
        val finalError = error ?: if (preserveExistingError) _status.value.error else null
        _status.value = CaptureStatus(
            running = false,
            width = 0,
            height = 0,
            densityDpi = 0,
            lastFrameAtMs = null,
            error = finalError,
        )
    }

    private fun closeLatestImageLocked() {
        val image = latestImage
        latestImage = null
        try {
            image?.close()
        } catch (_: IllegalStateException) {
        }
    }
}
