#pragma once

#include <jni.h>

#include <algorithm>
#include <string>
#include <vector>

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

// Lists of texts travel with the unit separator between them: it is never part of speech or of a path.
inline std::vector<std::string> to_list(const std::string & text) {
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

} // namespace mneme::jni
