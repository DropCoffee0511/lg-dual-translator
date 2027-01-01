#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

// ML Kit 번역 라이브러리가 번역할 원문을 INFO·DEBUG 로그로 남긴다. 이 프로세스의 로그를 WARN 이상으로 제한한다.
// 제한 함수는 API 30부터 있으므로 minSdk 29에서도 로드되도록 실행 중에 찾는다.
JNIEXPORT jboolean JNICALL
Java_com_dualtranslator_app_translate_LogGuard_limitToWarnings(JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    typedef int32_t (*set_priority_fn)(int32_t);
    // liblog.so는 프로세스가 끝날 때까지 쓰이므로 닫지 않는다.
    void *liblog = dlopen("liblog.so", RTLD_NOW);
    if (liblog == NULL) return JNI_FALSE;
    set_priority_fn set_priority =
        (set_priority_fn) dlsym(liblog, "__android_log_set_minimum_priority");
    if (set_priority == NULL) return JNI_FALSE;
    set_priority(ANDROID_LOG_WARN);
    return JNI_TRUE;
}
