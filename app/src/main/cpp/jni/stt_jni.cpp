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
                                                                  jbyteArray language, jbyteArray initial_prompt,
                                                                  jboolean translate, jint threads, jobject listener) {
    SttConfig config;
    config.audio_path = to_string(env, audio);
    config.vad_model_path = to_string(env, vad);
    config.language = to_string(env, language);
    config.initial_prompt = to_string(env, initial_prompt);
    config.translate = translate;
    config.threads = threads;

    jclass cls = env->GetObjectClass(listener);
    jmethodID on_progress = env->GetMethodID(cls, "onProgress", "(F)V");
    jmethodID on_segment = env->GetMethodID(cls, "onSegment", "(JJFF[B[J)V");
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
        for (const Word & w : seg.words) {
            if (!text.empty()) {
                text += '\x1f';  // unit separator: never part of speech
            }
            text += w.text;
            times.push_back(w.t0_ms);
            times.push_back(w.t1_ms);
        }
        jbyteArray bytes = to_bytes(env, text);
        jlongArray array = env->NewLongArray((jsize) times.size());
        env->SetLongArrayRegion(array, 0, (jsize) times.size(), times.data());
        env->CallVoidMethod(listener, on_segment, (jlong) seg.t0_ms, (jlong) seg.t1_ms, (jfloat) seg.no_speech,
                            (jfloat) seg.confidence, bytes, array);
        env->DeleteLocalRef(bytes);
        env->DeleteLocalRef(array);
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
