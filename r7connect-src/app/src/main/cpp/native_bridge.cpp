#include <jni.h>
#include <cstdlib>
#include <cstring>

#include "raw_decoder.h"
#include "jpeg_encoder.h"

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_r7connect_app_raw_RawEngine_open(JNIEnv* env, jobject /*thiz*/,
                                          jstring path, jboolean halfSize) {
    const char* p = env->GetStringUTFChars(path, nullptr);
    if (!p) return 0;
    int w = 0, h = 0;
    long handle = raw_open(p, halfSize ? 1 : 0, &w, &h);
    env->ReleaseStringUTFChars(path, p);
    return static_cast<jlong>(handle);
}

JNIEXPORT jintArray JNICALL
Java_com_r7connect_app_raw_RawEngine_getSize(JNIEnv* env, jobject /*thiz*/, jlong handle) {
    auto* h = reinterpret_cast<RawHandle*>(handle);
    jintArray out = env->NewIntArray(2);
    if (out) {
        jint vals[2] = { h ? h->width : 0, h ? h->height : 0 };
        env->SetIntArrayRegion(out, 0, 2, vals);
    }
    return out;
}

JNIEXPORT jbyteArray JNICALL
Java_com_r7connect_app_raw_RawEngine_develop(JNIEnv* env, jobject /*thiz*/, jlong handle,
                                             jfloat exposure, jfloat wbR, jfloat wbG,
                                             jfloat wbB, jfloat contrast,
                                             jfloatArray lutArr, jint lutSize) {
    auto* h = reinterpret_cast<RawHandle*>(handle);
    if (!h || h->width <= 0 || h->height <= 0) return nullptr;

    float* lut = nullptr;
    if (lutArr != nullptr) {
        lut = env->GetFloatArrayElements(lutArr, nullptr);
    }

    jsize total = static_cast<jsize>(h->width) * h->height * 3;
    jbyteArray out = env->NewByteArray(total);
    if (!out) {
        if (lut) env->ReleaseFloatArrayElements(lutArr, lut, JNI_ABORT);
        return nullptr;
    }

    uint8_t* buf = static_cast<uint8_t*>(malloc(total));
    if (buf) {
        int rc = raw_develop(handle, exposure, wbR, wbG, wbB, contrast, lut,
                             static_cast<int>(lutSize), buf);
        if (rc == 0) {
            env->SetByteArrayRegion(out, 0, total, reinterpret_cast<jbyte*>(buf));
        }
        free(buf);
    }

    if (lut) env->ReleaseFloatArrayElements(lutArr, lut, JNI_ABORT);
    return out;
}

JNIEXPORT void JNICALL
Java_com_r7connect_app_raw_RawEngine_close(JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    raw_close(handle);
}

JNIEXPORT jbyteArray JNICALL
Java_com_r7connect_app_raw_RawEngine_encodeJpeg(JNIEnv* env, jobject /*thiz*/,
                                                jbyteArray rgb, jint width,
                                                jint height, jint quality) {
    jsize len = env->GetArrayLength(rgb);
    jbyte* data = env->GetByteArrayElements(rgb, nullptr);
    if (!data) return nullptr;

    uint8_t* jpeg = nullptr;
    int size = jpeg_encode_rgb888(reinterpret_cast<const uint8_t*>(data),
                                  width, height, quality, &jpeg);
    env->ReleaseByteArrayElements(rgb, data, JNI_ABORT);

    jbyteArray out = env->NewByteArray(size > 0 ? size : 0);
    if (size > 0 && jpeg && out) {
        env->SetByteArrayRegion(out, 0, size, reinterpret_cast<jbyte*>(jpeg));
    }
    if (jpeg) free(jpeg);
    return out;
}

} // extern "C"
