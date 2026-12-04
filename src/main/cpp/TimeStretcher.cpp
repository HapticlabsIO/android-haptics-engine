// Stretches PCM in time with Sonic, for TimeStretcher.kt

#include <cstdint>
#include <vector>

#include <jni.h>
#include <sonic.h>

#include "JniBytes.hpp"

namespace {

void throwOutOfMemory(JNIEnv *env, const char *message) {
    env->ThrowNew(env->FindClass("java/lang/OutOfMemoryError"), message);
}

/**
 * @return The stretched samples that stream has ready, taken from it
 */
jbyteArray takeReadySamples(JNIEnv *env, sonicStream stream) {
    const int channelCount = sonicGetNumChannels(stream);
    std::vector<short> samples(static_cast<std::size_t>(sonicSamplesAvailable(stream)) * channelCount);
    const int frameCount = sonicReadShortFromStream(stream, samples.data(),
                                                    static_cast<int>(samples.size()) / channelCount);
    const auto byteCount = static_cast<jsize>(frameCount * channelCount * sizeof(short));
    jbyteArray bytes = env->NewByteArray(byteCount);
    if (bytes != nullptr) {
        env->SetByteArrayRegion(bytes, 0, byteCount, reinterpret_cast<const jbyte *>(samples.data()));
    }
    return bytes;
}

} // namespace

extern "C"
JNIEXPORT jlong JNICALL
Java_io_hapticlabs_engine_TimeStretcher_newStream(JNIEnv *env, jobject thiz, jint sample_rate,
                                                  jint channel_count, jfloat speed) {
    sonicStream stream = sonicCreateStream(sample_rate, channel_count);
    if (stream == nullptr) {
        throwOutOfMemory(env, "Failed to create a Sonic stream");
        return 0;
    }
    sonicSetSpeed(stream, speed);
    return reinterpret_cast<jlong>(stream);
}

extern "C"
JNIEXPORT void JNICALL
Java_io_hapticlabs_engine_TimeStretcher_deleteStream(JNIEnv *env, jobject thiz, jlong pointer) {
    sonicDestroyStream(reinterpret_cast<sonicStream>(pointer));
}

extern "C"
JNIEXPORT jbyteArray JNICALL
Java_io_hapticlabs_engine_TimeStretcher_stretch(JNIEnv *env, jobject thiz, jlong pointer,
                                                jbyteArray pcm) {
    auto stream = reinterpret_cast<sonicStream>(pointer);
    const std::vector<std::uint8_t> bytes = toBytes(env, pcm);
    const int frameCount = static_cast<int>(bytes.size() / (sizeof(short) * sonicGetNumChannels(stream)));
    if (!sonicWriteShortToStream(stream, reinterpret_cast<const short *>(bytes.data()), frameCount)) {
        throwOutOfMemory(env, "Failed to buffer PCM to stretch");
        return nullptr;
    }
    return takeReadySamples(env, stream);
}

extern "C"
JNIEXPORT jbyteArray JNICALL
Java_io_hapticlabs_engine_TimeStretcher_flush(JNIEnv *env, jobject thiz, jlong pointer) {
    auto stream = reinterpret_cast<sonicStream>(pointer);
    if (!sonicFlushStream(stream)) {
        throwOutOfMemory(env, "Failed to buffer the rest of the stretched PCM");
        return nullptr;
    }
    return takeReadySamples(env, stream);
}
