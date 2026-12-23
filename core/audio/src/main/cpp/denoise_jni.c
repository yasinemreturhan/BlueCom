#include <jni.h>
#include <stdint.h>
#include <rnnoise.h>

JNIEXPORT jlong JNICALL
Java_com_bluecom_audio_RnNoiseNative_create(JNIEnv *env, jclass clazz) {
    return (jlong) (intptr_t) rnnoise_create(NULL);
}

JNIEXPORT jint JNICALL
Java_com_bluecom_audio_RnNoiseNative_frameSize(JNIEnv *env, jclass clazz) {
    return rnnoise_get_frame_size();
}

/* Denoises one frame of 48 kHz float samples (16-bit range) in place; returns voice probability. */
JNIEXPORT jfloat JNICALL
Java_com_bluecom_audio_RnNoiseNative_process(JNIEnv *env, jclass clazz, jlong handle, jfloatArray frame) {
    if ((*env)->GetArrayLength(env, frame) < rnnoise_get_frame_size()) return -1.0f;
    jfloat *samples = (*env)->GetFloatArrayElements(env, frame, NULL);
    float vad = rnnoise_process_frame((DenoiseState *) (intptr_t) handle, samples, samples);
    (*env)->ReleaseFloatArrayElements(env, frame, samples, 0);
    return vad;
}

JNIEXPORT void JNICALL
Java_com_bluecom_audio_RnNoiseNative_destroy(JNIEnv *env, jclass clazz, jlong handle) {
    if (handle != 0) rnnoise_destroy((DenoiseState *) (intptr_t) handle);
}
