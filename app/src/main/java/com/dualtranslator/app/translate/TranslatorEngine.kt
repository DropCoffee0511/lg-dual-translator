package com.dualtranslator.app.translate

interface TranslatorEngine {
    suspend fun translateBatch(texts: List<String>): List<String>
}
