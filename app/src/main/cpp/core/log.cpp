#include "log.h"

#include <cstdarg>
#include <cstdio>
#include <cstdlib>

#include "ggml.h"
#include "llama.h"
#include "whisper.h"

#ifdef __ANDROID__
#include <android/log.h>
#endif

namespace mneme {

void log(LogLevel level, const char * fmt, ...) {
    va_list args;
    va_start(args, fmt);
#ifdef __ANDROID__
    __android_log_vprint(static_cast<int>(level), "Mneme", fmt, args);
#else
    if (level != LogLevel::Info || std::getenv("MNEME_VERBOSE") != nullptr) {
        std::vfprintf(stderr, fmt, args);
        std::fputc('\n', stderr);
    }
#endif
    va_end(args);
}

static void library_log(ggml_log_level level, const char * text, void *) {
    if (level == GGML_LOG_LEVEL_ERROR) {
        log(LogLevel::Error, "%s", text);
    } else if (level == GGML_LOG_LEVEL_WARN) {
        log(LogLevel::Warn, "%s", text);
    }
#ifndef NDEBUG
    else if (level == GGML_LOG_LEVEL_INFO) {
        log(LogLevel::Info, "%s", text);
    }
#endif
}

void redirect_library_logs() {
    ggml_log_set(library_log, nullptr);
    llama_log_set(library_log, nullptr);
    whisper_log_set(library_log, nullptr);
}

} // namespace mneme
