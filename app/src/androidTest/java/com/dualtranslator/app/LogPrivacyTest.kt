package com.dualtranslator.app

import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dualtranslator.app.translate.LogGuard
import com.dualtranslator.app.translate.MlKitTranslatorEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LogPrivacyTest {
    @Test
    fun translatingLeavesNoChineseTextInOwnLogs() = runBlocking {
        assertTrue("로그 제한 함수를 찾지 못함", LogGuard.enable())
        val engine = MlKitTranslatorEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        engine.ensureModel()
        // 캐시를 피해 실제 번역이 돌도록 매번 다른 문장을 쓴다.
        val translated = engine.translateBatch(listOf("衣服收到了,质量非常好${System.nanoTime()}"))
        engine.close()
        assertTrue(translated.single().isNotBlank())

        val log = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "--pid=${Process.myPid()}"))
            .inputStream.bufferedReader().use { it.readLines() }
        assertEquals(0, log.count { line -> line.any { it in '一'..'鿿' } })
    }
}
