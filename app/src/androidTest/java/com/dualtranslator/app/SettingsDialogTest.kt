package com.dualtranslator.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dualtranslator.app.core.AiErrorCategory
import com.dualtranslator.app.core.AiProvider
import com.dualtranslator.app.core.OverlayLayout
import com.dualtranslator.app.translate.ModelState
import com.dualtranslator.app.ui.MainActivity
import com.dualtranslator.app.ui.MainUiState
import com.dualtranslator.app.ui.SettingsDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 실제 설정창에서 모델 목록을 열고 눌러서 고른다. 단위 테스트로는 어댑터·팝업 오류를 잡을 수 없다. */
@RunWith(AndroidJUnit4::class)
class SettingsDialogTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var savedModel = AiProvider.GEMINI.defaultModel

    private val actions = object : SettingsDialog.AiSettingsActions {
        override fun setAiEnabled(enabled: Boolean) = Unit
        override fun confirmConsentAndEnable(provider: AiProvider) = Unit
        override fun selectProviderWhileDisabled(provider: AiProvider) = Unit
        override fun setAiAutoTranslate(enabled: Boolean) = Unit
        override fun getAiModel(provider: AiProvider): String = savedModel
        override fun setAiModel(provider: AiProvider, model: String) { savedModel = model }
        override fun hasApiKey(provider: AiProvider): Boolean = true
        override fun saveApiKey(provider: AiProvider, rawKey: String): Boolean = true
        override fun deleteApiKey(provider: AiProvider) = Unit
        override fun testConnection(provider: AiProvider, model: String, onResult: (AiErrorCategory?) -> Unit) = Unit
    }

    @Test
    fun modelListOpensAndTappingAnEntrySavesIt() {
        instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val state = MainUiState(
            aiEnabled = true,
            aiAutoTranslate = true,
            aiProvider = AiProvider.GEMINI,
            aiConsentedProvider = AiProvider.GEMINI,
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var dialog: AlertDialog
            scenario.onActivity { activity ->
                dialog = SettingsDialog.show(
                    context = activity,
                    uiStateFlow = MutableStateFlow(state),
                    modelStateFlow = MutableStateFlow<ModelState>(ModelState.Ready),
                    aiActions = actions,
                    onToggleCapture = {},
                    onSetAutoTranslate = {},
                    onToggleViewMode = {},
                    onSaveRate = {},
                    onRedownload = {},
                )
            }
            instrumentation.waitForIdleSync()
            capture("settings_top")
            val picker = dialog.findViewById<MaterialAutoCompleteTextView>(R.id.actvAiModel)!!
            instrumentation.runOnMainSync {
                val status = dialog.findViewById<TextView>(R.id.tvTranslationStatusLine1)!!.text.toString()
                assertTrue(status, status.contains("ML Kit") && status.contains("Gemini"))
                assertEquals(AiProvider.GEMINI.defaultModel, picker.text.toString())
                picker.requestRectangleOnScreen(android.graphics.Rect(0, -200, picker.width, 900), true)
                picker.requestFocus()
                picker.showDropDown()
            }
            val entry = waitForText("gemini-3.5-flash-lite")
            capture("settings_models")
            var node: AccessibilityNodeInfo? = entry
            while (node != null && !node.isClickable) node = node.parent
            assertTrue((node ?: entry).performAction(AccessibilityNodeInfo.ACTION_CLICK))
            SystemClock.sleep(500)
            capture("settings_chosen")
            instrumentation.runOnMainSync {
                assertEquals("gemini-3.5-flash-lite", savedModel)
                assertEquals("gemini-3.5-flash-lite", picker.text.toString())
                val detail = dialog.findViewById<TextView>(R.id.tvTranslationStatusLine2)!!.text.toString()
                assertTrue("상태 문구가 고른 모델로 바뀌지 않음: $detail", detail.contains("gemini-3.5-flash-lite"))
                val room = picker.width - picker.compoundPaddingLeft - picker.compoundPaddingRight
                assertTrue("모델 이름이 칸에서 잘림", picker.lineCount == 1 && picker.layout.getLineWidth(0) <= room)
                dialog.dismiss()
            }
        }
    }

    @Test
    fun selectingTextSizeAppliesImmediately() {
        val stateFlow = MutableStateFlow(MainUiState())
        var chosenScale: OverlayLayout.TextScale? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var dialog: AlertDialog
            scenario.onActivity { activity ->
                dialog = SettingsDialog.show(
                    context = activity,
                    uiStateFlow = stateFlow,
                    modelStateFlow = MutableStateFlow<ModelState>(ModelState.Ready),
                    aiActions = actions,
                    onToggleCapture = {},
                    onSetAutoTranslate = {},
                    onToggleViewMode = {},
                    onSetTextScale = { scale ->
                        chosenScale = scale
                        stateFlow.value = stateFlow.value.copy(textScale = scale)
                    },
                    onSaveRate = {},
                    onRedownload = {},
                )
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val group = dialog.findViewById<MaterialButtonToggleGroup>(R.id.toggleTextSize)!!
                assertEquals(R.id.btnTextSizeNormal, group.checkedButtonId)

                dialog.findViewById<MaterialButton>(R.id.btnTextSizeLarge)!!.performClick()
                assertEquals(OverlayLayout.TextScale.LARGE, chosenScale)
                assertEquals(R.id.btnTextSizeLarge, group.checkedButtonId)

                dialog.findViewById<MaterialButton>(R.id.btnTextSizeSmall)!!.performClick()
                assertEquals(OverlayLayout.TextScale.SMALL, chosenScale)
                assertEquals(R.id.btnTextSizeSmall, group.checkedButtonId)

                dialog.dismiss()
            }
        }
    }

    private fun waitForText(text: String): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            for (window in instrumentation.uiAutomation.windows) {
                window.root?.findAccessibilityNodeInfosByText(text)?.firstOrNull()?.let { return it }
            }
            SystemClock.sleep(200)
        }
        throw AssertionError("모델 목록에 $text 항목이 보이지 않음")
    }

    private fun capture(name: String) {
        SystemClock.sleep(700)
        val shot = instrumentation.uiAutomation.takeScreenshot() ?: return
        File(instrumentation.targetContext.filesDir, "$name.png").outputStream().use {
            shot.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
