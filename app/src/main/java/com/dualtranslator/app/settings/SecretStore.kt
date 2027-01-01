package com.dualtranslator.app.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import com.dualtranslator.app.core.AiProvider
import java.security.KeyStore
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface SecretKeyValueStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

internal interface AesGcmCodec {
    fun encrypt(aad: ByteArray, plaintext: ByteArray): String
    fun decrypt(aad: ByteArray, encoded: String): ByteArray
}

/**
 * Android Keystore의 AES-256-GCM 키로 서비스별 API 키를 개별 암호화해 저장한다.
 * 태그 불일치·키 무효화·형식 오류일 때만 손상된 항목을 지우고, 그 밖의 예외는 지우지 않고 이번만 없는 것으로 본다.
 */
class SecretStore internal constructor(
    private val storage: SecretKeyValueStorage,
    private val codec: AesGcmCodec,
) {
    constructor(context: Context) : this(
        storage = SharedPrefsSecretStorage(context),
        codec = AndroidKeystoreAesGcmCodec(),
    )

    // 저장 여부 표시만으로 복호화하지 않도록 암호문이 있는지로만 판단한다.
    fun hasApiKey(provider: AiProvider): Boolean =
        !storage.getString(slotKey(provider)).isNullOrEmpty()

    fun hasStoredApiKey(provider: AiProvider): Boolean = hasApiKey(provider)

    fun getApiKey(provider: AiProvider): String? {
        val prefKey = slotKey(provider)
        val encoded = storage.getString(prefKey) ?: return null
        return try {
            val aad = provider.id.toByteArray(Charsets.UTF_8)
            val plainBytes = codec.decrypt(aad, encoded)
            val decoded = String(plainBytes, Charsets.UTF_8).trim()
            plainBytes.fill(0)
            if (decoded.isEmpty()) {
                storage.remove(prefKey)
                null
            } else {
                decoded
            }
        } catch (_: AEADBadTagException) {
            storage.remove(prefKey)
            null
        } catch (_: KeyPermanentlyInvalidatedException) {
            storage.remove(prefKey)
            null
        } catch (_: IllegalArgumentException) {
            // 잘못된 형식의 암호문은 지우고 다시 입력받는다.
            storage.remove(prefKey)
            null
        } catch (_: Exception) {
            // 일시적인 실패는 저장된 키를 지우지 않고 이번만 없는 것으로 본다.
            null
        }
    }

    fun saveApiKey(provider: AiProvider, rawKey: String): Boolean {
        val trimmed = rawKey.trim()
        val prefKey = slotKey(provider)
        if (trimmed.isEmpty()) {
            storage.remove(prefKey)
            return false
        }
        return try {
            val aad = provider.id.toByteArray(Charsets.UTF_8)
            val bytes = trimmed.toByteArray(Charsets.UTF_8)
            val encoded = codec.encrypt(aad, bytes)
            bytes.fill(0)
            storage.putString(prefKey, encoded)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun deleteApiKey(provider: AiProvider) {
        storage.remove(slotKey(provider))
    }

    private fun slotKey(provider: AiProvider): String = "api_key_${provider.id}"

    private class SharedPrefsSecretStorage(context: Context) : SecretKeyValueStorage {
        private val prefs = context.applicationContext.getSharedPreferences(
            SECRET_PREFS_NAME,
            Context.MODE_PRIVATE,
        )

        override fun getString(key: String): String? = prefs.getString(key, null)

        override fun putString(key: String, value: String) {
            prefs.edit().putString(key, value).apply()
        }

        override fun remove(key: String) {
            prefs.edit().remove(key).apply()
        }
    }

    internal class JceAesGcmCodec(private val keyProvider: () -> SecretKey) : AesGcmCodec {
        override fun encrypt(aad: ByteArray, plaintext: ByteArray): String {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
            cipher.updateAAD(aad)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext)
            val encoder = Base64.getEncoder()
            return "${encoder.encodeToString(iv)}:${encoder.encodeToString(ciphertext)}"
        }

        override fun decrypt(aad: ByteArray, encoded: String): ByteArray {
            val sep = encoded.indexOf(':')
            require(sep > 0 && sep < encoded.length - 1)
            val decoder = Base64.getDecoder()
            val iv = decoder.decode(encoded.substring(0, sep))
            val ciphertext = decoder.decode(encoded.substring(sep + 1))
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            return cipher.doFinal(ciphertext)
        }
    }

    private class AndroidKeystoreAesGcmCodec : AesGcmCodec {
        private val delegate = JceAesGcmCodec(::getOrCreateSecretKey)

        override fun encrypt(aad: ByteArray, plaintext: ByteArray): String =
            delegate.encrypt(aad, plaintext)

        override fun decrypt(aad: ByteArray, encoded: String): ByteArray =
            delegate.decrypt(aad, encoded)

        @Synchronized
        private fun getOrCreateSecretKey(): SecretKey {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
            if (existing != null) return existing

            val keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE,
            )
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGenerator.init(spec)
            return keyGenerator.generateKey()
        }
    }

    companion object {
        const val SECRET_PREFS_NAME = "dual_translator_ai_secrets"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "com.dualtranslator.app.ai_secret_aes_gcm_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}
