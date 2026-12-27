#include <algorithm>

#include "../core/log.h"
#include "../core/stt.h"
#include "jni_util.h"

using namespace mneme;
using jni::to_bytes;
using jni::to_string;

namespace {

SttEngine & engine() {
    static SttEngine instance;
    return instance;
}

jlongArray spans_to_array(JNIEnv * env, const std::vector<Span> & spans) {
    std::vector<jlong> flat;
    flat.reserve(spans.size() * 2);
    for (const Span & s : spans) {
        flat.push_back(s.begin / 16);  // samples to milliseconds
        flat.push_back(s.end / 16);
    }
    jlongArray out = env->NewLongArray((jsize) flat.size());
    env->SetLongArrayRegion(out, 0, (jsize) flat.size(), flat.data());
    return out;
}

// Lists of texts travel with the unit separator between them: it is never part of speech or of a path.
std::vector<std::string> to_list(const std::string & text) {
    std::vector<std::string> out;
    size_t begin = 0;
    while (begin < text.size()) {
        const size_t end = std::min(text.find('\x1f', begin), text.size());
        if (end > begin) {
            out.push_back(text.substr(begin, end - begin));
        }
        begin = end + 1;
    }
    return out;
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_whisperlm_app_ml_whisper_WhisperNative_nativeLoad(JNIEnv * env, jclass, jbyteArray path) {
    return engine().load(to_string(env, path)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_whisperlm_app_ml_whisper_WhisperNative_nativeUnload(JNIEnv *, jclass) {
    engine().unload();
}

JNIEXPORT void JNICALL
Java_com_whisperlm_app_ml_whisper_WhisperNative_nativeCancel(JNIEnv *, jclass) {
    engine().cancel();
}

JNIEXPORT jbyteArray JNICALL
Java_com_whisperlm_app_ml_whisper_WhisperNative_nativeDescription(JNIEnv * env, jclass) {
    return to_bytes(env, engine().description());
}

JNIEXPORT jboolean JNICALL
Java_com_whisperlm_app_ml_whisper_WhisperNative_nativeMultilingual(JNIEnv *, jclass) {
    return engine().multilingual() ? JNI_TRUE : JNI_FALSE;
}

// Returns the detected language, "" when it was cancelled, null on failure.
JNIEXPORT jbyteArray JNICALL
Java_com_whisperlm_app_ml_whisper_WhisperNative_nativeTranscribe(JNIEnv * env, jclass, jbyteArray audio, jbyteArray vad,
                                                                  jbyteArray lexicon, jbyteArray language,
                                                                  jbyteArray names, jobject listener) {
    SttConfig config;
    config.audio_path = to_string(env, audio);
    config.vad_model_path = to_string(env, vad);
    config.language = to_string(env, language);
    config.lexicon_paths = to_list(to_string(env, lexicon));
    config.names = to_list(to_string(env, names));

    jclass cls = env->GetObjectClass(listener);
    jmethodID on_progress = env->GetMethodID(cls, "onProgress", "(F)V");
    jmethodID on_segment = env->GetMethodID(cls, "onSegment", "(JJFF[B[J[F)V");
    jmethodID on_speech = env->GetMethodID(cls, "onSpeech", "([J)V");

    SttSink sink;
    const auto failed = [&] {
        if (env->ExceptionCheck()) {
            engine().cancel();
            return true;
        }
        return false;
    };
    sink.on_progress = [&](float value) {
        if (!failed()) {
            env->CallVoidMethod(listener, on_progress, (jfloat) value);
            failed();
        }
    };
    sink.on_speech = [&](const std::vector<Span> & spans) {
        if (!failed()) {
            jlongArray array = spans_to_array(env, spans);
            env->CallVoidMethod(listener, on_speech, array);
            env->DeleteLocalRef(array);
            failed();
        }
    };
    sink.on_segment = [&](const Segment & seg) {
        if (failed()) {
            return;
        }
        std::string text;
        std::vector<jlong> times;
        std::vector<jfloat> sure;
        for (const Word & w : seg.words) {
            if (!text.empty()) {
                text += '\x1f';
            }
            text += w.text;
            times.push_back(w.t0_ms);
            times.push_back(w.t1_ms);
            sure.push_back(w.confidence);
        }
        jbyteArray bytes = to_bytes(env, text);
        jlongArray array = env->NewLongArray((jsize) times.size());
        env->SetLongArrayRegion(array, 0, (jsize) times.size(), times.data());
        jfloatArray certain = env->NewFloatArray((jsize) sure.size());
        env->SetFloatArrayRegion(certain, 0, (jsize) sure.size(), sure.data());
        env->CallVoidMethod(listener, on_segment, (jlong) seg.t0_ms, (jlong) seg.t1_ms, (jfloat) seg.no_speech,
                            (jfloat) seg.confidence, bytes, array, certain);
        env->DeleteLocalRef(bytes);
        env->DeleteLocalRef(array);
        env->DeleteLocalRef(certain);
        failed();
    };

    const SttResult r = engine().transcribe(config, sink);
    if (env->ExceptionCheck()) {
        return nullptr;
    }
    if (r.cancelled) {
        return to_bytes(env, "");
    }
    return r.ok ? to_bytes(env, r.language.empty() ? "?" : r.language) : nullptr;
}

JNIEXPORT jlongArray JNICALL
Java_com_whisperlm_app_ml_whisper_WhisperNative_nativeDetectSpeech(JNIEnv * env, jclass, jbyteArray audio, jbyteArray vad) {
    std::vector<Span> spans;
    if (!engine().detect_speech(to_string(env, audio), to_string(env, vad), spans)) {
        return nullptr;
    }
    return spans_to_array(env, spans);
}

} // extern "C"
