// Small bridge to whisper.cpp: load a model, transcribe 16 kHz mono floats, return "lang\ntext".
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "whisper.h"

JNIEXPORT jlong JNICALL Java_app_azaan_Whisper_nativeInit(JNIEnv *env, jclass cls, jstring path) {
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    struct whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    struct whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    (*env)->ReleaseStringUTFChars(env, path, p);
    return (jlong) ctx;
}

JNIEXPORT void JNICALL Java_app_azaan_Whisper_nativeFree(JNIEnv *env, jclass cls, jlong ctx) {
    if (ctx) whisper_free((struct whisper_context *) ctx);
}

JNIEXPORT jstring JNICALL Java_app_azaan_Whisper_nativeRun(JNIEnv *env, jclass cls, jlong ctxp, jfloatArray pcm,
                                                          jint threads, jboolean translate) {
    struct whisper_context *ctx = (struct whisper_context *) ctxp;
    if (!ctx) return NULL;
    jsize n = (*env)->GetArrayLength(env, pcm);
    jfloat *data = (*env)->GetFloatArrayElements(env, pcm, NULL);
    struct whisper_full_params wp = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wp.n_threads = threads;
    wp.translate = translate;
    wp.language = "auto";
    wp.no_context = true;
    wp.no_timestamps = true;
    wp.print_progress = false;
    wp.print_realtime = false;
    wp.print_special = false;
    wp.print_timestamps = false;
    wp.suppress_nst = true;
    int rc = whisper_full(ctx, wp, data, n);
    (*env)->ReleaseFloatArrayElements(env, pcm, data, JNI_ABORT);
    if (rc != 0) return NULL;
    size_t cap = 8192, len = 0;
    char *out = malloc(cap);
    const char *lang = whisper_lang_str(whisper_full_lang_id(ctx));
    len = snprintf(out, cap, "%s\n", lang ? lang : "");
    int segs = whisper_full_n_segments(ctx);
    for (int i = 0; i < segs; i++) {
        const char *t = whisper_full_get_segment_text(ctx, i);
        size_t tl = strlen(t);
        if (len + tl + 2 > cap) { cap = (len + tl + 2) * 2; out = realloc(out, cap); }
        memcpy(out + len, t, tl); len += tl;
        out[len] = 0;
    }
    jstring s = (*env)->NewStringUTF(env, out);
    free(out);
    return s;
}
