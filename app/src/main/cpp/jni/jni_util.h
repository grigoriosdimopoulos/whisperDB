#pragma once

#include <jni.h>

#include <string>

namespace mneme::jni {

// Text crosses the border as UTF-8 bytes, never as jstring: JNI strings use a
// "modified UTF-8" that aborts the app on emoji and on cut characters.
inline std::string to_string(JNIEnv * env, jbyteArray bytes) {
    if (!bytes) {
        return {};
    }
    const jsize n = env->GetArrayLength(bytes);
    std::string out((size_t) n, '\0');
    if (n > 0) {
        env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    }
    return out;
}

inline jbyteArray to_bytes(JNIEnv * env, const std::string & s) {
    jbyteArray out = env->NewByteArray((jsize) s.size());
    if (out && !s.empty()) {
        env->SetByteArrayRegion(out, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    }
    return out;
}

} // namespace mneme::jni
