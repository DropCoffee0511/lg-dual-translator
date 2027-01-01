package com.dualtranslator.app.translate.ai

/**
 * 최근 [maxEntries]개 문구의 AI 번역 결과만 메모리에 보관하며 디스크에는 절대 기록하지 않는다.
 * 키는 서비스+모델+원문(`AiProtocol.phraseCacheKey`)이다.
 */
class AiMemoryCache(private val maxEntries: Int = 1_000) {
    /** [session]은 번역이 만들어진 화면의 번호다. 다른 화면의 맥락으로 만든 번역인지 가리는 데 쓴다. */
    data class Entry(val translation: String, val session: Int)

    private val lock = Any()
    private val lru = object : LinkedHashMap<String, Entry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > maxEntries
    }

    fun entry(key: String): Entry? = synchronized(lock) {
        lru[key]
    }

    fun get(key: String): String? = entry(key)?.translation

    fun put(key: String, translation: String, session: Int = 0) {
        synchronized(lock) {
            lru[key] = Entry(translation, session)
        }
    }

    fun remove(key: String) {
        synchronized(lock) {
            lru.remove(key)
        }
    }

    fun clear() {
        synchronized(lock) {
            lru.clear()
        }
    }
}
