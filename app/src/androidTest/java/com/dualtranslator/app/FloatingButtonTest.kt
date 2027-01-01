package com.dualtranslator.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dualtranslator.app.core.Box
import com.dualtranslator.app.core.TranslatedItem
import com.dualtranslator.app.core.TranslationResult
import com.dualtranslator.app.ui.MainActivity
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 번역 출처를 버튼 안에 넣었으므로, 가장 긴 서비스 이름도 둥근 버튼 안에 다 보여야 한다. */
@RunWith(AndroidJUnit4::class)
class FloatingButtonTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun everySourceNameFitsInsideTheRoundButton() {
        val names = listOf(
            R.string.floating_source_on_device, R.string.ai_provider_gemini, R.string.ai_provider_claude,
            R.string.ai_provider_deepseek, R.string.ai_provider_openai, R.string.ai_provider_openrouter,
            R.string.ai_provider_qwen, R.string.ai_provider_mistral, R.string.ai_provider_groq,
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var sheet: Canvas
            lateinit var bitmap: Bitmap
            names.forEachIndexed { index, name ->
                scenario.onActivity { activity ->
                    activity.findViewById<TextView>(R.id.tvFloatingSource).apply {
                        visibility = View.VISIBLE
                        text = activity.getString(name).substringBefore(" (")
                    }
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val button = activity.findViewById<View>(R.id.floatingTranslateBtn)
                    val source = activity.findViewById<TextView>(R.id.tvFloatingSource)
                    val text = activity.getString(name)
                    assertTrue("$text 잘림", source.lineCount == 1 && source.layout.getLineWidth(0) <= source.width)
                    assertTrue("$text 세로로 잘림", source.layout.height <= source.height)
                    if (index == 0) {
                        bitmap = Bitmap.createBitmap(button.width * names.size, button.height, Bitmap.Config.ARGB_8888)
                        sheet = Canvas(bitmap).apply { drawColor(Color.WHITE) }
                    }
                    sheet.save()
                    sheet.translate(button.width.toFloat() * index, 0f)
                    button.draw(sheet)
                    sheet.restore()
                }
            }
            File(instrumentation.targetContext.filesDir, "floating.png").outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    @Test
    fun dimsAfterThreeSecondsWhenTranslationDisplayedAndRestoresOnFirstTouchOrBusyOrStop() {
        val sampleBitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val sampleResult = TranslationResult(
            items = listOf(TranslatedItem(1, "包邮", "무료배송", Box(20, 20, 120, 60), emptyList())),
            frameWidth = 200,
            frameHeight = 200,
            translationFailed = false,
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                var shortClicks = 0
                var initialDescription = ""

                // 1) 번역 결과가 없을 때는 불투명(1.0)이고 흐려짐 예약도 없다.
                scenario.onActivity { activity ->
                    val button = activity.findViewById<View>(R.id.floatingTranslateBtn)
                    activity.onShortClickOverrideForTest = { shortClicks++ }
                    assertEquals(1.0f, button.alpha, 0.01f)
                    assertFalse(activity.isFloatingDimScheduledForTest())
                }

                // 2) 번역 결과가 표시되면 즉시 3초 흐려짐이 예약되고, 3초 뒤 투명도 0.45로 낮아진다.
                scenario.onActivity { activity ->
                    activity.updateUiStateForTest {
                        it.copy(
                            lastBitmap = sampleBitmap,
                            lastResult = sampleResult,
                            busy = false,
                            aiLoading = false,
                        )
                    }
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val button = activity.findViewById<View>(R.id.floatingTranslateBtn)
                    assertEquals(1.0f, button.alpha, 0.01f)
                    assertTrue(activity.isFloatingDimScheduledForTest())
                    initialDescription = button.contentDescription?.toString().orEmpty()
                }

                SystemClock.sleep(3_500)
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val button = activity.findViewById<View>(R.id.floatingTranslateBtn)
                    assertTrue("3초 뒤 0.45로 흐려지지 않음: ${button.alpha}", abs(button.alpha - 0.45f) < 0.04f)
                    assertEquals(initialDescription, button.contentDescription?.toString().orEmpty())
                }

                // 3) 흐려진 상태(0.45)에서도 첫 터치가 즉시 1.0으로 복귀시키고 클릭 동작까지 바로 수행한다.
                scenario.onActivity { activity ->
                    val button = activity.findViewById<View>(R.id.floatingTranslateBtn)
                    val now = SystemClock.uptimeMillis()
                    val cx = button.width / 2f
                    val cy = button.height / 2f
                    val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cx, cy, 0)
                    button.dispatchTouchEvent(down)
                    down.recycle()
                    assertEquals(1.0f, button.alpha, 0.01f)

                    val up = MotionEvent.obtain(now, now + 40, MotionEvent.ACTION_UP, cx, cy, 0)
                    button.dispatchTouchEvent(up)
                    up.recycle()
                    assertEquals(1, shortClicks)
                    assertEquals(1.0f, button.alpha, 0.01f)
                }

                // 4) 번역 중·AI 대기 중일 때는 예약 없이 1.0을 유지하고, 화면을 나가면(CREATED) 예약을 취소한다.
                scenario.onActivity { activity ->
                    val button = activity.findViewById<View>(R.id.floatingTranslateBtn)
                    activity.updateUiStateForTest { it.copy(busy = true) }
                    assertEquals(1.0f, button.alpha, 0.01f)
                    assertFalse(activity.isFloatingDimScheduledForTest())

                    activity.updateUiStateForTest { it.copy(busy = false, aiLoading = true) }
                    assertEquals(1.0f, button.alpha, 0.01f)
                    assertFalse(activity.isFloatingDimScheduledForTest())

                    activity.updateUiStateForTest { it.copy(aiLoading = false) }
                    assertTrue(activity.isFloatingDimScheduledForTest())
                }

                lateinit var trackedActivity: MainActivity
                scenario.onActivity { trackedActivity = it }
                scenario.moveToState(Lifecycle.State.CREATED)
                assertFalse("화면을 나갔는데 흐려짐 예약이 남아 있음", trackedActivity.isFloatingDimScheduledForTest())
            }
        } finally {
            sampleBitmap.recycle()
        }
    }

    @Test
    fun staysOpaqueWhileSettingsOrDetailDialogIsOpenAndCountsThreeSecondsAfterClose() {
        val sampleBitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val sampleItem = TranslatedItem(1, "包邮", "무료배송", Box(20, 20, 120, 60), emptyList())
        val sampleResult = TranslationResult(
            items = listOf(sampleItem),
            frameWidth = 200,
            frameHeight = 200,
            translationFailed = false,
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.updateUiStateForTest {
                        it.copy(
                            lastBitmap = sampleBitmap,
                            lastResult = sampleResult,
                            busy = false,
                            aiLoading = false,
                        )
                    }
                    assertTrue(activity.isFloatingDimScheduledForTest())
                    activity.openSettingsDialogForTest()
                    val button = activity.findViewById<View>(R.id.floatingTranslateBtn)
                    assertEquals(1.0f, button.alpha, 0.01f)
                    assertFalse("설정창이 열려 있는 동안에는 흐려짐 예약이 없어야 함", activity.isFloatingDimScheduledForTest())
                }

                // 설정창이 열린 채 3초가 넘게 지나도 뒤의 버튼은 흐려지지 않아야 한다.
                SystemClock.sleep(3_300)
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val button = activity.findViewById<View>(R.id.floatingTranslateBtn)
                    assertEquals(1.0f, button.alpha, 0.01f)
                    activity.dismissActiveDialogForTest()
                    assertEquals(1.0f, button.alpha, 0.01f)
                }
                // 닫힘 알림은 주 스레드 메시지로 늦게 온다.
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    assertTrue("설정창을 닫은 시점부터 3초 예약이 시작되어야 함", activity.isFloatingDimScheduledForTest())
                }

                // 닫은 지 1초 뒤에는 아직 1.0이고, 총 3.5초가 지나면 0.45로 흐려진다.
                SystemClock.sleep(1_000)
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val button = activity.findViewById<View>(R.id.floatingTranslateBtn)
                    assertEquals(1.0f, button.alpha, 0.01f)
                }

                SystemClock.sleep(2_600)
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val button = activity.findViewById<View>(R.id.floatingTranslateBtn)
                    assertTrue("닫은 뒤 3초 후 0.45로 흐려지지 않음: ${button.alpha}", abs(button.alpha - 0.45f) < 0.04f)

                    // 상세창을 열면 즉시 1.0으로 돌아오고 예약이 보류되며, 닫으면 다시 3초 예약이 걸린다.
                    activity.openItemDetailDialogForTest(sampleItem)
                    assertEquals(1.0f, button.alpha, 0.01f)
                    assertFalse(activity.isFloatingDimScheduledForTest())

                    activity.dismissActiveDialogForTest()
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    assertEquals(1.0f, activity.findViewById<View>(R.id.floatingTranslateBtn).alpha, 0.01f)
                    assertTrue(activity.isFloatingDimScheduledForTest())
                }
            }
        } finally {
            sampleBitmap.recycle()
        }
    }
}
