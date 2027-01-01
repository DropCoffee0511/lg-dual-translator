package com.dualtranslator.app.settings

import com.dualtranslator.app.core.AiProvider
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretStoreTest {

    private class InMemoryStorage : SecretKeyValueStorage {
        val map = HashMap<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    @Test
    fun encryptsPerProviderWithAesGcmAndWipesCorruptedOrSwappedCiphertext() {
        val secretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val storage = InMemoryStorage()
        val store = SecretStore(storage, SecretStore.JceAesGcmCodec { secretKey })

        assertTrue(store.saveApiKey(AiProvider.GEMINI, "gem-secret-123"))
        assertTrue(store.saveApiKey(AiProvider.CLAUDE, "sk-ant-secret-456"))
        assertFalse(store.hasApiKey(AiProvider.DEEPSEEK))

        // 저장된 원본 값에 평문 키가 노출되면 안 된다.
        storage.map.values.forEach { rawStored ->
            assertFalse(rawStored.contains("gem-secret-123"))
            assertFalse(rawStored.contains("sk-ant-secret-456"))
        }

        assertEquals("gem-secret-123", store.getApiKey(AiProvider.GEMINI))
        assertEquals("sk-ant-secret-456", store.getApiKey(AiProvider.CLAUDE))

        // 다른 서비스 슬롯으로 암호문을 바꿔치기하면 GCM AAD 검증에 실패하고 자동 삭제되어야 한다.
        val geminiCipher = storage.getString("api_key_gemini")
        assertNotNull(geminiCipher)
        storage.putString("api_key_deepseek", geminiCipher!!)
        assertNull(store.getApiKey(AiProvider.DEEPSEEK))
        assertNull(storage.getString("api_key_deepseek"))

        // 손상된 암호문도 복호화 실패 즉시 삭제되어야 한다.
        storage.putString("api_key_gemini", "corrupted:payload")
        assertNull(store.getApiKey(AiProvider.GEMINI))
        assertFalse(store.hasApiKey(AiProvider.GEMINI))
        assertNull(storage.getString("api_key_gemini"))

        // 개별 삭제는 다른 서비스 키에 영향을 주지 않는다.
        store.deleteApiKey(AiProvider.CLAUDE)
        assertFalse(store.hasApiKey(AiProvider.CLAUDE))
    }

    @Test
    fun transientDecryptFailureKeepsStoredKeyButFormatErrorDeletesIt() {
        val storage = InMemoryStorage()
        storage.putString("api_key_gemini", "aXY=:Y2lwaGVy")
        val transientStore = SecretStore(
            storage,
            object : AesGcmCodec {
                override fun encrypt(aad: ByteArray, plaintext: ByteArray): String = ""
                override fun decrypt(aad: ByteArray, encoded: String): ByteArray =
                    throw RuntimeException("transient keystore failure")
            },
        )

        assertNull(transientStore.getApiKey(AiProvider.GEMINI))
        assertNotNull(storage.getString("api_key_gemini"))

        val formatStore = SecretStore(
            storage,
            object : AesGcmCodec {
                override fun encrypt(aad: ByteArray, plaintext: ByteArray): String = ""
                override fun decrypt(aad: ByteArray, encoded: String): ByteArray =
                    throw IllegalArgumentException("bad format")
            },
        )
        assertNull(formatStore.getApiKey(AiProvider.GEMINI))
        assertNull(storage.getString("api_key_gemini"))
    }
}
