// Encodes OGG Vorbis files with libvorbis, for OggVorbisWriter.kt

#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

#include <jni.h>
#include <vorbis/vorbisenc.h>

namespace {

/**
 * An OGG Vorbis stream written to a file.
 *
 * Throws std::runtime_error if the file can't be opened or written, or the encoder can't be set up.
 */
class Writer {
    std::unique_ptr<FILE, int (*)(FILE *)> file;
    const int channelCount;

    ogg_stream_state stream{};
    vorbis_info info{};
    vorbis_comment comment{};
    vorbis_dsp_state dsp{};
    vorbis_block block{};

    void writePage(const ogg_page &page) {
        fwrite(page.header, 1, page.header_len, file.get());
        fwrite(page.body, 1, page.body_len, file.get());
        if (ferror(file.get())) {
            throw std::runtime_error("Failed to write the OGG");
        }
    }

    /**
     * Encodes what the encoder has buffered into pages and writes them.
     */
    void writeEncoded() {
        ogg_packet packet;
        ogg_page page;
        while (vorbis_analysis_blockout(&dsp, &block) == 1) {
            vorbis_analysis(&block, nullptr);
            vorbis_bitrate_addblock(&block);
            while (vorbis_bitrate_flushpacket(&dsp, &packet)) {
                ogg_stream_packetin(&stream, &packet);
                while (ogg_stream_pageout(&stream, &page)) {
                    writePage(page);
                }
            }
        }
    }

public:
    Writer(const char *path, int channelCount, long sampleRate, float quality,
           const std::vector<std::string> &comments)
            : file(fopen(path, "wb"), fclose), channelCount(channelCount) {
        if (!file) {
            throw std::runtime_error(std::string("Failed to open ") + path + ": " + std::strerror(errno));
        }
        vorbis_info_init(&info);
        if (vorbis_encode_init_vbr(&info, channelCount, sampleRate, quality) != 0) {
            vorbis_info_clear(&info);
            throw std::runtime_error("Failed to set up the Vorbis encoder");
        }
        vorbis_comment_init(&comment);
        for (const std::string &tagAndValue: comments) {
            vorbis_comment_add(&comment, tagAndValue.c_str());
        }
        vorbis_analysis_init(&dsp, &info);
        vorbis_block_init(&dsp, &block);
        std::srand(static_cast<unsigned>(std::time(nullptr)));
        ogg_stream_init(&stream, std::rand());
    }

    ~Writer() {
        ogg_stream_clear(&stream);
        vorbis_block_clear(&block);
        vorbis_dsp_clear(&dsp);
        vorbis_comment_clear(&comment);
        vorbis_info_clear(&info);
    }

    Writer(const Writer &) = delete;
    Writer &operator=(const Writer &) = delete;

    /**
     * Writes the headers, before anything else.
     */
    void writeHeaders() {
        ogg_packet header;
        ogg_packet commentHeader;
        ogg_packet codeHeader;
        vorbis_analysis_headerout(&dsp, &comment, &header, &commentHeader, &codeHeader);
        ogg_stream_packetin(&stream, &header);
        ogg_stream_packetin(&stream, &commentHeader);
        ogg_stream_packetin(&stream, &codeHeader);
        // The audio starts on a page of its own
        ogg_page page;
        while (ogg_stream_flush(&stream, &page)) {
            writePage(page);
        }
    }

    /**
     * @param samples Interleaved. Only whole frames are written, and writing none would end the
     * stream, so nothing is written then
     */
    void write(const std::vector<float> &samples) {
        const int frameCount = static_cast<int>(samples.size()) / channelCount;
        if (frameCount == 0) {
            return;
        }
        float **buffer = vorbis_analysis_buffer(&dsp, frameCount);
        for (int frame = 0; frame < frameCount; ++frame) {
            for (int channel = 0; channel < channelCount; ++channel) {
                buffer[channel][frame] = samples[frame * channelCount + channel];
            }
        }
        vorbis_analysis_wrote(&dsp, frameCount);
        writeEncoded();
    }

    /**
     * Ends the stream and closes the file.
     */
    void finish() {
        vorbis_analysis_wrote(&dsp, 0);
        writeEncoded();
        // Closing writes what's still buffered
        if (fclose(file.release()) != 0) {
            throw std::runtime_error("Failed to write the OGG");
        }
    }
};

/**
 * Runs run, throwing what it throws on to Java as a java.io.IOException.
 *
 * @return What run returns, or a value-initialized result if it throws
 */
template<typename TRun>
auto rethrowAsIOException(JNIEnv *env, TRun run) -> decltype(run()) {
    try {
        return run();
    } catch (const std::exception &e) {
        env->ThrowNew(env->FindClass("java/io/IOException"), e.what());
        return decltype(run())();
    }
}

std::string toString(JNIEnv *env, jstring string) {
    const char *chars = env->GetStringUTFChars(string, nullptr);
    std::string copy(chars);
    env->ReleaseStringUTFChars(string, chars);
    return copy;
}

} // namespace

extern "C"
JNIEXPORT jlong JNICALL
Java_io_hapticlabs_engine_OggVorbisWriter_open(JNIEnv *env, jobject thiz, jstring path,
                                               jint channel_count, jint sample_rate,
                                               jfloat quality, jobjectArray comments) {
    const std::string pathString = toString(env, path);
    std::vector<std::string> commentStrings;
    for (jsize index = 0; index < env->GetArrayLength(comments); ++index) {
        auto comment = static_cast<jstring>(env->GetObjectArrayElement(comments, index));
        commentStrings.push_back(toString(env, comment));
        env->DeleteLocalRef(comment);
    }
    return rethrowAsIOException(env, [&] {
        auto writer = std::make_unique<Writer>(pathString.c_str(), channel_count, sample_rate,
                                               quality, commentStrings);
        writer->writeHeaders();
        return reinterpret_cast<jlong>(writer.release());
    });
}

extern "C"
JNIEXPORT void JNICALL
Java_io_hapticlabs_engine_OggVorbisWriter_write(JNIEnv *env, jobject thiz, jlong pointer,
                                                jfloatArray frames) {
    auto *writer = reinterpret_cast<Writer *>(pointer);
    std::vector<float> samples(env->GetArrayLength(frames));
    env->GetFloatArrayRegion(frames, 0, static_cast<jsize>(samples.size()), samples.data());
    rethrowAsIOException(env, [&] { writer->write(samples); });
}

extern "C"
JNIEXPORT void JNICALL
Java_io_hapticlabs_engine_OggVorbisWriter_close(JNIEnv *env, jobject thiz, jlong pointer) {
    // Deleted even if finishing fails
    const std::unique_ptr<Writer> writer(reinterpret_cast<Writer *>(pointer));
    rethrowAsIOException(env, [&] { writer->finish(); });
}
