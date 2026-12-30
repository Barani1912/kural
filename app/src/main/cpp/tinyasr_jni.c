#define _GNU_SOURCE
#include <jni.h>
#include <sched.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>
#include "tinyasr.h"
#include "tinylid.h"

#define LOG_TAG "TinyAsrJNI"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

static int pin_to_big_cores(void) {
    int cap[CPU_SETSIZE];
    int n = 0, max = 0, big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max) max = cap[n];
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) {
        if (max > 0 && cap[i] * 10 >= max * 9) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0) {
        sched_setaffinity(0, sizeof set, &set);
    }
    return big;
}

static uint8_t *read_entire_file(const char *path, size_t *out_len) {
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    if (fseek(f, 0, SEEK_END) != 0) {
        fclose(f);
        return NULL;
    }
    long sz = ftell(f);
    if (sz <= 0) {
        fclose(f);
        return NULL;
    }
    rewind(f);
    uint8_t *buf = (uint8_t *)malloc((size_t)sz);
    if (!buf) {
        fclose(f);
        return NULL;
    }
    size_t got = fread(buf, 1, (size_t)sz, f);
    fclose(f);
    if (got != (size_t)sz) {
        free(buf);
        return NULL;
    }
    *out_len = (size_t)sz;
    return buf;
}

JNIEXPORT jlong JNICALL
Java_com_whisperflow_mobile_asr_TinyAsrEngine_nativeLoad(
        JNIEnv *env,
        jobject thiz,
        jstring asrPath,
        jstring vadPath,
        jstring paraPath) {
    const char *c_asr = (*env)->GetStringUTFChars(env, asrPath, NULL);
    const char *c_vad = (*env)->GetStringUTFChars(env, vadPath, NULL);
    const char *c_para = paraPath ? (*env)->GetStringUTFChars(env, paraPath, NULL) : NULL;

    char err[512] = {0};
    tinyasr_models *m = tinyasr_load_file(c_asr, c_vad, err, sizeof err);
    if (m == NULL) {
        LOGE("tinyasr_load_file failed: %s", err);
    } else {
        if (c_para != NULL && c_para[0] != '\0') {
            if (!tinyasr_set_para_file(m, c_para, err, sizeof err)) {
                LOGE("tinyasr_set_para_file failed (continuing without para): %s", err);
            }
        }
        int big = pin_to_big_cores();
        int threads = big > 0 ? big : 2;
        tinyasr_set_threads(m, (uint32_t)threads);
        LOGI("Loaded tinyasr models (pinned=%d, threads=%d)", big, threads);
    }

    (*env)->ReleaseStringUTFChars(env, asrPath, c_asr);
    (*env)->ReleaseStringUTFChars(env, vadPath, c_vad);
    if (paraPath && c_para) {
        (*env)->ReleaseStringUTFChars(env, paraPath, c_para);
    }

    return (jlong)(uintptr_t)m;
}

JNIEXPORT void JNICALL
Java_com_whisperflow_mobile_asr_TinyAsrEngine_nativeFree(
        JNIEnv *env,
        jobject thiz,
        jlong modelHandle) {
    tinyasr_models *m = (tinyasr_models *)(uintptr_t)modelHandle;
    if (m != NULL) {
        tinyasr_free(m);
    }
}

JNIEXPORT jlong JNICALL
Java_com_whisperflow_mobile_asr_TinyAsrEngine_nativeSessionNew(
        JNIEnv *env,
        jobject thiz,
        jlong modelHandle,
        jstring lang) {
    tinyasr_models *m = (tinyasr_models *)(uintptr_t)modelHandle;
    if (m == NULL) return 0;

    const char *c_lang = (*env)->GetStringUTFChars(env, lang, NULL);
    char err[512] = {0};
    tinyasr_session *s = tinyasr_session_new(m, c_lang, NULL, 4, 0, err, sizeof err);
    if (s == NULL) {
        LOGE("tinyasr_session_new failed for %s: %s", c_lang, err);
    }
    (*env)->ReleaseStringUTFChars(env, lang, c_lang);
    return (jlong)(uintptr_t)s;
}

JNIEXPORT jstring JNICALL
Java_com_whisperflow_mobile_asr_TinyAsrEngine_nativeSessionPush(
        JNIEnv *env,
        jobject thiz,
        jlong sessionHandle,
        jfloatArray pcm) {
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)sessionHandle;
    if (s == NULL || pcm == NULL) {
        return (*env)->NewStringUTF(env, "[]");
    }

    jsize len = (*env)->GetArrayLength(env, pcm);
    jfloat *buf = (*env)->GetFloatArrayElements(env, pcm, NULL);
    const char *json = tinyasr_session_push(s, buf, (size_t)len);
    (*env)->ReleaseFloatArrayElements(env, pcm, buf, JNI_ABORT);

    return (*env)->NewStringUTF(env, json ? json : "[]");
}

JNIEXPORT jstring JNICALL
Java_com_whisperflow_mobile_asr_TinyAsrEngine_nativeSessionFinish(
        JNIEnv *env,
        jobject thiz,
        jlong sessionHandle) {
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)sessionHandle;
    if (s == NULL) {
        return (*env)->NewStringUTF(env, "[]");
    }
    const char *json = tinyasr_session_finish(s);
    return (*env)->NewStringUTF(env, json ? json : "[]");
}

JNIEXPORT void JNICALL
Java_com_whisperflow_mobile_asr_TinyAsrEngine_nativeSessionFree(
        JNIEnv *env,
        jobject thiz,
        jlong sessionHandle) {
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)sessionHandle;
    if (s != NULL) {
        tinyasr_session_free(s);
    }
}

JNIEXPORT jlong JNICALL
Java_com_whisperflow_mobile_asr_TinyAsrEngine_nativeLidLoad(
        JNIEnv *env,
        jobject thiz,
        jstring lidPath,
        jstring vadPath) {
    const char *c_lid = (*env)->GetStringUTFChars(env, lidPath, NULL);
    const char *c_vad = (*env)->GetStringUTFChars(env, vadPath, NULL);

    size_t lid_len = 0, vad_len = 0;
    uint8_t *lid_buf = read_entire_file(c_lid, &lid_len);
    uint8_t *vad_buf = read_entire_file(c_vad, &vad_len);

    TinylidModel *lid = NULL;
    if (lid_buf != NULL) {
        lid = tinylid_load(lid_buf, lid_len);
        free(lid_buf);
        if (lid != NULL && vad_buf != NULL) {
            if (tinylid_set_vad(lid, vad_buf, vad_len) != 0) {
                LOGE("tinylid_set_vad failed");
            }
        }
        if (lid != NULL) {
            int big = pin_to_big_cores();
            tinylid_set_threads(lid, (uint32_t)(big > 0 ? big : 2));
            LOGI("Loaded tinylid model (%zu bytes)", lid_len);
        } else {
            LOGE("tinylid_load failed");
        }
    } else {
        LOGE("Failed to read tinylid file: %s", c_lid);
    }

    if (vad_buf != NULL) free(vad_buf);
    (*env)->ReleaseStringUTFChars(env, lidPath, c_lid);
    (*env)->ReleaseStringUTFChars(env, vadPath, c_vad);
    return (jlong)(uintptr_t)lid;
}

JNIEXPORT jstring JNICALL
Java_com_whisperflow_mobile_asr_TinyAsrEngine_nativeLidDetect(
        JNIEnv *env,
        jobject thiz,
        jlong lidHandle,
        jfloatArray pcm,
        jstring candidates) {
    TinylidModel *lid = (TinylidModel *)(uintptr_t)lidHandle;
    if (lid == NULL || pcm == NULL || candidates == NULL) {
        return (*env)->NewStringUTF(env, "");
    }

    jsize len = (*env)->GetArrayLength(env, pcm);
    jfloat *buf = (*env)->GetFloatArrayElements(env, pcm, NULL);
    const char *c_cand = (*env)->GetStringUTFChars(env, candidates, NULL);

    char lang_out[32] = {0};
    float prob = 0.0f;
    int32_t rc = tinylid_detect(lid, buf, (size_t)len, c_cand, lang_out, sizeof lang_out, &prob);

    (*env)->ReleaseFloatArrayElements(env, pcm, buf, JNI_ABORT);
    (*env)->ReleaseStringUTFChars(env, candidates, c_cand);

    if (rc == 1 && lang_out[0] != '\0') {
        LOGI("tinylid_detect -> %s (p=%.2f)", lang_out, prob);
        return (*env)->NewStringUTF(env, lang_out);
    }
    return (*env)->NewStringUTF(env, "");
}

JNIEXPORT void JNICALL
Java_com_whisperflow_mobile_asr_TinyAsrEngine_nativeLidFree(
        JNIEnv *env,
        jobject thiz,
        jlong lidHandle) {
    TinylidModel *lid = (TinylidModel *)(uintptr_t)lidHandle;
    if (lid != NULL) {
        tinylid_free(lid);
    }
}
