#include <jni.h>
#include <stdint.h>
#include <opus.h>

#define ENC(h) ((OpusEncoder *) (intptr_t) (h))
#define DEC(h) ((OpusDecoder *) (intptr_t) (h))

JNIEXPORT jlong JNICALL
Java_com_bluecom_audio_OpusNative_encoderCreate(JNIEnv *env, jclass clazz, jint sample_rate, jint max_bandwidth, jint bitrate,
                                                jint complexity, jboolean fec, jint loss_percent) {
    int error = 0;
    OpusEncoder *encoder = opus_encoder_create(sample_rate, 1, OPUS_APPLICATION_VOIP, &error);
    if (error != OPUS_OK || encoder == NULL) return 0;
    opus_encoder_ctl(encoder, OPUS_SET_BITRATE(bitrate));
    opus_encoder_ctl(encoder, OPUS_SET_MAX_BANDWIDTH(max_bandwidth));
    opus_encoder_ctl(encoder, OPUS_SET_COMPLEXITY(complexity));
    opus_encoder_ctl(encoder, OPUS_SET_SIGNAL(OPUS_SIGNAL_VOICE));
    opus_encoder_ctl(encoder, OPUS_SET_INBAND_FEC(fec ? 1 : 0));
    opus_encoder_ctl(encoder, OPUS_SET_PACKET_LOSS_PERC(loss_percent));
    opus_encoder_ctl(encoder, OPUS_SET_DTX(0));
    return (jlong) (intptr_t) encoder;
}

JNIEXPORT jint JNICALL
Java_com_bluecom_audio_OpusNative_encoderSetBitrate(JNIEnv *env, jclass clazz, jlong handle, jint bitrate) {
    return opus_encoder_ctl(ENC(handle), OPUS_SET_BITRATE(bitrate));
}

JNIEXPORT jint JNICALL
Java_com_bluecom_audio_OpusNative_encode(JNIEnv *env, jclass clazz, jlong handle, jshortArray pcm, jint frame_size,
                                         jbyteArray out) {
    jsize out_len = (*env)->GetArrayLength(env, out);
    if ((*env)->GetArrayLength(env, pcm) < frame_size) return OPUS_BAD_ARG;
    jshort *in = (*env)->GetShortArrayElements(env, pcm, NULL);
    jbyte *dst = (*env)->GetByteArrayElements(env, out, NULL);
    int result = opus_encode(ENC(handle), in, frame_size, (unsigned char *) dst, out_len);
    (*env)->ReleaseByteArrayElements(env, out, dst, 0);
    (*env)->ReleaseShortArrayElements(env, pcm, in, JNI_ABORT);
    return result;
}

JNIEXPORT void JNICALL
Java_com_bluecom_audio_OpusNative_encoderDestroy(JNIEnv *env, jclass clazz, jlong handle) {
    if (handle != 0) opus_encoder_destroy(ENC(handle));
}

JNIEXPORT jlong JNICALL
Java_com_bluecom_audio_OpusNative_decoderCreate(JNIEnv *env, jclass clazz, jint sample_rate) {
    int error = 0;
    OpusDecoder *decoder = opus_decoder_create(sample_rate, 1, &error);
    if (error != OPUS_OK || decoder == NULL) return 0;
    return (jlong) (intptr_t) decoder;
}

/* data == NULL runs packet loss concealment; fec != 0 rebuilds the previous frame from data's FEC. */
JNIEXPORT jint JNICALL
Java_com_bluecom_audio_OpusNative_decode(JNIEnv *env, jclass clazz, jlong handle, jbyteArray data, jshortArray pcm,
                                         jint frame_size, jboolean fec) {
    if ((*env)->GetArrayLength(env, pcm) < frame_size) return OPUS_BAD_ARG;
    jshort *out = (*env)->GetShortArrayElements(env, pcm, NULL);
    int result;
    if (data == NULL) {
        result = opus_decode(DEC(handle), NULL, 0, out, frame_size, 0);
    } else {
        jsize len = (*env)->GetArrayLength(env, data);
        jbyte *in = (*env)->GetByteArrayElements(env, data, NULL);
        result = opus_decode(DEC(handle), (const unsigned char *) in, len, out, frame_size, fec ? 1 : 0);
        (*env)->ReleaseByteArrayElements(env, data, in, JNI_ABORT);
    }
    (*env)->ReleaseShortArrayElements(env, pcm, out, 0);
    return result;
}

JNIEXPORT void JNICALL
Java_com_bluecom_audio_OpusNative_decoderDestroy(JNIEnv *env, jclass clazz, jlong handle) {
    if (handle != 0) opus_decoder_destroy(DEC(handle));
}

JNIEXPORT jstring JNICALL
Java_com_bluecom_audio_OpusNative_version(JNIEnv *env, jclass clazz) {
    return (*env)->NewStringUTF(env, opus_get_version_string());
}
