#include <algorithm>
#include <cmath>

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

std::vector<Span> to_spans(JNIEnv * env, jlongArray array) {
    std::vector<jlong> flat((size_t) env->GetArrayLength(array));
    env->GetLongArrayRegion(array, 0, (jsize) flat.size(), flat.data());
    std::vector<Span> out;
    for (size_t i = 0; i + 1 < flat.size(); i += 2) {
        out.push_back({flat[i], flat[i + 1]});
    }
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

// Null when it is loaded, and else why not, see SttEngine::load.
JNIEXPORT jbyteArray JNICALL
Java_com_whisperlm_app_ml_whisper_WhisperNative_nativeLoad(JNIEnv * env, jclass, jbyteArray path, jboolean light) {
    std::string error;
    return engine().load(to_string(env, path), light, error) ? nullptr : to_bytes(env, error);
}

JNIEXPORT void JNICALL
Java_com_whisperlm_app_ml_whisper_WhisperNative_nativeUnload(JNIEnv *, jclass) {
    engine().unload();
}

// Stops the work that was, or will be, started with this ticket. Any thread may call it.
JNIEXPORT void JNICALL
Java_com_whisperlm_app_ml_whisper_WhisperNative_nativeCancel(JNIEnv *, jclass, jlong ticket) {
    engine().cancel((int64_t) ticket);
}

JNIEXPORT jbyteArray JNICALL
Java_com_whisperlm_app_ml_whisper_WhisperNative_nativeDescription(JNIEnv * env, jclass) {
    return to_bytes(env, engine().description());
}

JNIEXPORT jboolean JNICALL
Java_com_whisperlm_app_ml_whisper_WhisperNative_nativeMultilingual(JNIEnv *, jclass) {
    return engine().multilingual() ? JNI_TRUE : JNI_FALSE;
}

// Returns the detected language, "" when it was cancelled, "!" when the model does not work, null on any other failure.
JNIEXPORT jbyteArray JNICALL
Java_com_whisperlm_app_ml_whisper_WhisperNative_nativeTranscribe(JNIEnv * env, jclass, jbyteArray audio, jbyteArray vad,
                                                                  jbyteArray lexicon, jbyteArray language,
                                                                  jbyteArray names, jlongArray pieces, jboolean doubts,
                                                                  jlong ticket, jobject listener) {
    SttConfig config;
    config.ticket = (int64_t) ticket;
    config.audio_path = to_string(env, audio);
    config.vad_model_path = to_string(env, vad);
    config.language = to_string(env, language);
    config.lexicon_paths = to_list(to_string(env, lexicon));
    config.names = to_list(to_string(env, names));
    config.pieces = to_spans(env, pieces);
    config.doubts = doubts;

    jclass cls = env->GetObjectClass(listener);
    jmethodID on_progress = env->GetMethodID(cls, "onProgress", "(F)V");
    jmethodID on_segment = env->GetMethodID(cls, "onSegment", "(JJFF[B[J[F[ZIIF)V");
    jmethodID on_speech = env->GetMethodID(cls, "onSpeech", "([J)V");
    jmethodID on_again = env->GetMethodID(cls, "onAgain", "()V");
    jmethodID on_heard = env->GetMethodID(cls, "onHeard", "([J)V");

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
    sink.on_again = [&] {
        if (!failed()) {
            env->CallVoidMethod(listener, on_again);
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
        std::vector<jboolean> strange;
        for (const Word & w : seg.words) {
            if (!text.empty()) {
                text += '\x1f';
            }
            text += w.text;
            times.push_back(w.t0_ms);
            times.push_back(w.t1_ms);
            sure.push_back(w.confidence);
            strange.push_back(w.strange ? JNI_TRUE : JNI_FALSE);
        }
        jbyteArray bytes = to_bytes(env, text);
        jlongArray array = env->NewLongArray((jsize) times.size());
        env->SetLongArrayRegion(array, 0, (jsize) times.size(), times.data());
        jfloatArray certain = env->NewFloatArray((jsize) sure.size());
        env->SetFloatArrayRegion(certain, 0, (jsize) sure.size(), sure.data());
        jbooleanArray unknown = env->NewBooleanArray((jsize) strange.size());
        env->SetBooleanArrayRegion(unknown, 0, (jsize) strange.size(), strange.data());
        env->CallVoidMethod(listener, on_segment, (jlong) seg.t0_ms, (jlong) seg.t1_ms, (jfloat) seg.no_speech,
                            (jfloat) seg.confidence, bytes, array, certain, unknown, (jint) seg.piece, (jint) seg.reading,
                            (jfloat) seg.score);
        env->DeleteLocalRef(bytes);
        env->DeleteLocalRef(array);
        env->DeleteLocalRef(certain);
        env->DeleteLocalRef(unknown);
        failed();
    };

    const SttResult r = engine().transcribe(config, sink);
    if (env->ExceptionCheck()) {
        return nullptr;
    }
    if (r.cancelled) {
        return to_bytes(env, "");
    }
    if (!r.ok) {
        return to_bytes(env, "!" + r.problem);
    }
    // What became of the sound: the order is that of Heard.of in Models.kt.
    const Heard & h = r.heard;
    const jlong numbers[] = {
        (jlong) h.total_ms, (jlong) h.listened_ms, (jlong) h.voice_ms, (jlong) h.silent_ms, (jlong) h.pieces,
        (jlong) h.wordless, (jlong) h.words, (jlong) std::lround(h.quiet_db), (jlong) std::lround(h.voice_db),
        (jlong) h.clear, (jlong) h.twice, (jlong) h.drowned,
    };
    const jsize count = (jsize) (sizeof(numbers) / sizeof(numbers[0]));
    jlongArray array = env->NewLongArray(count);
    env->SetLongArrayRegion(array, 0, count, numbers);
    env->CallVoidMethod(listener, on_heard, array);
    env->DeleteLocalRef(array);
    if (env->ExceptionCheck()) {
        return nullptr;
    }
    return to_bytes(env, r.language.empty() ? "?" : r.language);
}

} // extern "C"
