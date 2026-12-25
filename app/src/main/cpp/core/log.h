#pragma once

namespace mneme {

enum class LogLevel { Info = 4, Warn = 5, Error = 6 };

void log(LogLevel level, const char * fmt, ...) __attribute__((format(printf, 2, 3)));

// Sends the log output of ggml, llama.cpp and whisper.cpp to our own log.
void redirect_library_logs();

} // namespace mneme

#define MLOGI(...) ::mneme::log(::mneme::LogLevel::Info,  __VA_ARGS__)
#define MLOGW(...) ::mneme::log(::mneme::LogLevel::Warn,  __VA_ARGS__)
#define MLOGE(...) ::mneme::log(::mneme::LogLevel::Error, __VA_ARGS__)
