package com.dualtranslator.app.translate

/** ML Kit 네이티브 번역기가 화면의 중국어 원문을 logcat에 남기지 못하게 막는다. Android 10에서는 막을 방법이 없다. */
object LogGuard {
    private val active: Boolean by lazy {
        try {
            System.loadLibrary("logguard")
            limitToWarnings()
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    fun enable(): Boolean = active

    private external fun limitToWarnings(): Boolean
}
