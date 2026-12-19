/* JNI wrapper for CureSynth mini core (GPLv3, (c) Keshikan). */
#include <jni.h>
#include <stdint.h>
#include <string.h>
#include "curelib_inc/curemidi.h"
#include "curelib_inc/curesynth.h"

static int initialized = 0;

JNIEXPORT void JNICALL
Java_to_chatnoir_news_CureSynth_nativeInit(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    if (!initialized) {
        cureMidiInit();
        initialized = 1;
    }
}

JNIEXPORT void JNICALL
Java_to_chatnoir_news_CureSynth_nativeSendMidi(JNIEnv *env, jobject thiz, jbyteArray data) {
    (void)thiz;
    if (!initialized) return;
    jsize len = (*env)->GetArrayLength(env, data);
    jbyte *bytes = (*env)->GetByteArrayElements(env, data, NULL);
    if (!bytes) return;
    for (jsize i = 0; i < len; i++) {
        if (cureMidiEventIsGenerated((uint8_t)bytes[i], SRC_USB)) {
            cureMidiAnalyzeEvent(SRC_USB);
        }
    }
    (*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
}

JNIEXPORT void JNICALL
Java_to_chatnoir_news_CureSynth_nativeRender(JNIEnv *env, jobject thiz, jshortArray buffer, jint frames) {
    (void)thiz;
    if (!initialized) return;
    jshort *out = (*env)->GetShortArrayElements(env, buffer, NULL);
    if (!out) return;
    for (jint i = 0; i < frames; i++) {
        int16_t lr[2];
        cureSynthGetOutput(lr);
        out[i * 2] = lr[0];
        out[i * 2 + 1] = lr[1];
    }
    (*env)->ReleaseShortArrayElements(env, buffer, out, 0);
}
