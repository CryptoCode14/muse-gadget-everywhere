// JNI shim for the upstream Muse Gadget SDK Hey Muse wake-word runner
// (vendor/muse-gadget-sdk/esp32/components/muse_wakeword, Apache-2.0).
// The runner sources are compiled unmodified into libmusewake.so by
// scripts/build-wakeword-android.sh; this file only bridges ww_runner.h
// to Kotlin. One detector instance, owned by WakeService's listen thread.
#include <jni.h>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>

#include "ww_runner.h"

namespace {
ww_runner_t* g_runner = nullptr;
uint8_t* g_model = nullptr;  // custom model bytes, kept for runner lifetime
volatile float g_last_score = 0.0f;
volatile float g_peak_score = 0.0f;

void score_hook(void*, float probability) {
    g_last_score = probability;
    if (probability > g_peak_score) g_peak_score = probability;
}

void destroy_locked() {
    if (g_runner) {
        ww_runner_destroy(g_runner);
        g_runner = nullptr;
    }
    free(g_model);
    g_model = nullptr;
}
}  // namespace

extern "C" {

// sensitivity: 0=low (0.26), 1=default (0.22), 2=high (0.13).
// model_path: NULL/empty = embedded hey_muse.pte; otherwise a .pte file
// with the same contract (custom phrase slot), read once and kept alive.
JNIEXPORT jboolean JNICALL
Java_ai_muse_gadgeteverywhere_WakeDetector_nativeCreate(
        JNIEnv* env, jobject, jint sensitivity, jstring model_path) {
    destroy_locked();
    g_last_score = 0.0f;
    g_peak_score = 0.0f;
    ww_config_t cfg{};
    cfg.sample_rate_hz = 16000;
    cfg.sensitivity = sensitivity <= 0 ? WW_SENSITIVITY_LOW
                      : sensitivity >= 2 ? WW_SENSITIVITY_HIGH
                                         : WW_SENSITIVITY_DEFAULT;
    cfg.vad = WW_VAD_ENERGY;
    if (model_path != nullptr) {
        const char* path = env->GetStringUTFChars(model_path, nullptr);
        if (path != nullptr && path[0] != '\0') {
            FILE* f = fopen(path, "rb");
            if (f != nullptr) {
                fseek(f, 0, SEEK_END);
                long len = ftell(f);
                fseek(f, 0, SEEK_SET);
                // Sanity cap: embedded model is ~23 KB; refuse absurd files.
                if (len > 0 && len <= 4 * 1024 * 1024) {
                    g_model = static_cast<uint8_t*>(aligned_alloc(16, (len + 15) & ~15L));
                    if (g_model != nullptr &&
                        fread(g_model, 1, static_cast<size_t>(len), f) ==
                            static_cast<size_t>(len)) {
                        cfg.model = g_model;
                        cfg.model_len = static_cast<size_t>(len);
                    } else {
                        free(g_model);
                        g_model = nullptr;
                    }
                }
                fclose(f);
            }
        }
        if (path != nullptr) env->ReleaseStringUTFChars(model_path, path);
        if (cfg.model == nullptr) return JNI_FALSE;  // custom model unreadable
    }
    g_runner = ww_runner_create(&cfg);
    if (g_runner == nullptr || !ww_runner_ok(g_runner)) {
        destroy_locked();
        return JNI_FALSE;
    }
    ww_runner_set_score_hook(g_runner, score_hook, nullptr);
    ww_runner_set_listening(g_runner, true);
    return JNI_TRUE;
}

// Returns ww_event_t: 0 none, 1 wake. pcm is 16 kHz mono s16.
JNIEXPORT jint JNICALL
Java_ai_muse_gadgeteverywhere_WakeDetector_nativeFeed(
        JNIEnv* env, jobject, jshortArray pcm, jint frames) {
    if (g_runner == nullptr || pcm == nullptr || frames <= 0) return 0;
    jsize len = env->GetArrayLength(pcm);
    if (frames > len) frames = len;
    jshort* buf = env->GetShortArrayElements(pcm, nullptr);
    if (buf == nullptr) return 0;
    ww_event_t event = ww_runner_feed(
        g_runner, reinterpret_cast<const int16_t*>(buf),
        static_cast<size_t>(frames));
    env->ReleaseShortArrayElements(pcm, buf, JNI_ABORT);
    return static_cast<jint>(event);
}

JNIEXPORT void JNICALL
Java_ai_muse_gadgeteverywhere_WakeDetector_nativeReset(JNIEnv*, jobject) {
    if (g_runner != nullptr) ww_runner_reset(g_runner);
    g_peak_score = 0.0f;
}

JNIEXPORT jboolean JNICALL
Java_ai_muse_gadgeteverywhere_WakeDetector_nativeOk(JNIEnv*, jobject) {
    return (g_runner != nullptr && ww_runner_ok(g_runner)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jfloat JNICALL
Java_ai_muse_gadgeteverywhere_WakeDetector_nativeLastScore(JNIEnv*, jobject) {
    return g_last_score;
}

JNIEXPORT jfloat JNICALL
Java_ai_muse_gadgeteverywhere_WakeDetector_nativePeakScore(JNIEnv*, jobject) {
    return g_peak_score;
}

JNIEXPORT void JNICALL
Java_ai_muse_gadgeteverywhere_WakeDetector_nativeDestroy(JNIEnv*, jobject) {
    destroy_locked();
}

}  // extern "C"
