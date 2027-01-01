#include "../core/backends.h"
#include "../core/llm.h"
#include "../core/log.h"
#include "jni_util.h"
#include "llama.h"

using namespace mneme;
using jni::to_bytes;
using jni::to_list;
using jni::to_string;

namespace {

LlmEngine & engine() {
    static LlmEngine instance;
    return instance;
}

std::vector<ChatMessage> read_messages(JNIEnv * env, jobjectArray roles, jobjectArray contents) {
    std::vector<ChatMessage> out;
    const jsize n = env->GetArrayLength(roles);
    out.reserve((size_t) n);
    for (jsize i = 0; i < n; ++i) {
        auto role = (jbyteArray) env->GetObjectArrayElement(roles, i);
        auto content = (jbyteArray) env->GetObjectArrayElement(contents, i);
        out.push_back({to_string(env, role), to_string(env, content)});
        env->DeleteLocalRef(role);
        env->DeleteLocalRef(content);
    }
    return out;
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_whisperlm_app_ml_NativeRuntime_nativeInit(JNIEnv * env, jclass, jbyteArray lib_dir) {
    redirect_library_logs();
    const bool ok = load_cpu_backend(to_string(env, lib_dir));
    if (ok) {
        llama_backend_init();
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_com_whisperlm_app_ml_NativeRuntime_nativeInitGpu(JNIEnv * env, jclass, jbyteArray lib_dir, jbyteArray cache_dir) {
    ggml_backend_dev_t dev = load_gpu_backend(to_string(env, lib_dir), to_string(env, cache_dir));
    return dev ? to_bytes(env, ggml_backend_dev_description(dev)) : nullptr;
}

JNIEXPORT jbyteArray JNICALL
Java_com_whisperlm_app_ml_NativeRuntime_nativeCpuFeatures(JNIEnv * env, jclass) {
    return to_bytes(env, cpu_features());
}

JNIEXPORT jintArray JNICALL
Java_com_whisperlm_app_ml_NativeRuntime_nativeCpuCores(JNIEnv * env, jclass) {
    const jint values[2] = {(jint) cpu_topology().total, (jint) cpu_topology().fast_cores.size()};
    jintArray out = env->NewIntArray(2);
    env->SetIntArrayRegion(out, 0, 2, values);
    return out;
}

// Returns null on success, otherwise an error code as text.
JNIEXPORT jbyteArray JNICALL
Java_com_whisperlm_app_ml_llm_LlamaNative_nativeLoad(JNIEnv * env, jclass, jbyteArray path, jint n_ctx, jint threads,
                                                      jint threads_batch, jboolean gpu, jboolean light, jbyteArray lexicon,
                                                      jobject listener) {
    LlmConfig config;
    config.model_path = to_string(env, path);
    config.n_ctx = n_ctx;
    config.threads = threads;
    config.threads_batch = threads_batch;
    config.gpu = gpu;
    config.light = light;
    config.lexicon_paths = to_list(to_string(env, lexicon));

    jmethodID on_progress = nullptr;
    if (listener) {
        on_progress = env->GetMethodID(env->GetObjectClass(listener), "onProgress", "(F)Z");
    }
    int last = -1;
    std::string error;
    const bool ok = engine().load(config, [&](float value) {
        const int percent = (int) (value * 100);
        if (!on_progress || percent == last) {
            return true;
        }
        last = percent;
        const jboolean go_on = env->CallBooleanMethod(listener, on_progress, (jfloat) value);
        return !env->ExceptionCheck() && go_on;
    }, error);
    return ok ? nullptr : to_bytes(env, error);
}

JNIEXPORT void JNICALL
Java_com_whisperlm_app_ml_llm_LlamaNative_nativeUnload(JNIEnv *, jclass) {
    engine().unload();
}

JNIEXPORT void JNICALL
Java_com_whisperlm_app_ml_llm_LlamaNative_nativeCancel(JNIEnv *, jclass) {
    engine().cancel();
}

JNIEXPORT void JNICALL
Java_com_whisperlm_app_ml_llm_LlamaNative_nativeSetThreads(JNIEnv *, jclass, jint threads, jint threads_batch) {
    engine().set_threads(threads, threads_batch);
}

// name \n description \n device
JNIEXPORT jbyteArray JNICALL
Java_com_whisperlm_app_ml_llm_LlamaNative_nativeInfoText(JNIEnv * env, jclass) {
    const ModelInfo info = engine().info();
    return to_bytes(env, info.name + "\n" + info.description + "\n" + info.device);
}

// size, parameters, n_ctx, n_ctx_train, threads, threads_batch, gpu
JNIEXPORT jlongArray JNICALL
Java_com_whisperlm_app_ml_llm_LlamaNative_nativeInfoNumbers(JNIEnv * env, jclass) {
    const ModelInfo info = engine().info();
    const jlong values[7] = {(jlong) info.size_bytes, (jlong) info.parameters, info.n_ctx, info.n_ctx_train,
                             info.threads, info.threads_batch, info.gpu ? 1 : 0};
    jlongArray out = env->NewLongArray(7);
    env->SetLongArrayRegion(out, 0, 7, values);
    return out;
}

JNIEXPORT jint JNICALL
Java_com_whisperlm_app_ml_llm_LlamaNative_nativeCountTokens(JNIEnv * env, jclass, jbyteArray text) {
    return engine().count_tokens(to_string(env, text));
}

JNIEXPORT jint JNICALL
Java_com_whisperlm_app_ml_llm_LlamaNative_nativeCountChatTokens(JNIEnv * env, jclass, jobjectArray roles,
                                                                 jobjectArray contents) {
    return engine().count_chat_tokens(read_messages(env, roles, contents));
}

JNIEXPORT jboolean JNICALL
Java_com_whisperlm_app_ml_llm_LlamaNative_nativeWarmUp(JNIEnv * env, jclass, jobjectArray roles, jobjectArray contents) {
    return engine().warm_up(read_messages(env, roles, contents)) ? JNI_TRUE : JNI_FALSE;
}

// Returns reason, prompt tokens, reused tokens, output tokens, prompt µs, output µs.
JNIEXPORT jlongArray JNICALL
Java_com_whisperlm_app_ml_llm_LlamaNative_nativeGenerate(JNIEnv * env, jclass, jobjectArray roles, jobjectArray contents,
                                                          jint max_tokens, jfloat temperature, jint top_k, jfloat top_p,
                                                          jfloat min_p, jfloat repeat_penalty, jint seed,
                                                          jobject listener) {
    SamplingConfig sampling;
    sampling.max_tokens = max_tokens;
    sampling.temperature = temperature;
    sampling.top_k = top_k;
    sampling.top_p = top_p;
    sampling.min_p = min_p;
    sampling.repeat_penalty = repeat_penalty;
    sampling.seed = (uint32_t) seed;

    jclass cls = env->GetObjectClass(listener);
    jmethodID on_prompt = env->GetMethodID(cls, "onPrompt", "(II)Z");
    jmethodID on_text = env->GetMethodID(cls, "onText", "([B)Z");

    GenerateSink sink;
    sink.on_prompt = [&](int done, int total) {
        const jboolean go_on = env->CallBooleanMethod(listener, on_prompt, (jint) done, (jint) total);
        return !env->ExceptionCheck() && go_on;
    };
    sink.on_text = [&](const std::string & text) {
        jbyteArray bytes = to_bytes(env, text);
        const jboolean go_on = env->CallBooleanMethod(listener, on_text, bytes);
        env->DeleteLocalRef(bytes);
        return !env->ExceptionCheck() && go_on;
    };
    const GenerateResult r = engine().generate(read_messages(env, roles, contents), sampling, sink);
    if (env->ExceptionCheck()) {
        return nullptr;
    }
    const jlong values[6] = {(jlong) r.reason, r.prompt_tokens, r.reused_tokens, r.output_tokens,
                             (jlong) (r.prompt_ms * 1000), (jlong) (r.output_ms * 1000)};
    jlongArray out = env->NewLongArray(6);
    env->SetLongArrayRegion(out, 0, 6, values);
    return out;
}

// One number for every text, or none at all.
JNIEXPORT jfloatArray JNICALL
Java_com_whisperlm_app_ml_llm_LlamaNative_nativeWeigh(JNIEnv * env, jclass, jbyteArray before, jobjectArray texts) {
    std::vector<std::string> list;
    for (jsize i = 0; i < env->GetArrayLength(texts); ++i) {
        auto text = (jbyteArray) env->GetObjectArrayElement(texts, i);
        list.push_back(to_string(env, text));
        env->DeleteLocalRef(text);
    }
    const std::vector<float> values = engine().weigh(to_string(env, before), list);
    jfloatArray out = env->NewFloatArray((jsize) values.size());
    env->SetFloatArrayRegion(out, 0, (jsize) values.size(), values.data());
    return out;
}

// Prompt speed, output speed, then the tokens of a short greedy continuation.
JNIEXPORT jfloatArray JNICALL
Java_com_whisperlm_app_ml_llm_LlamaNative_nativeBench(JNIEnv * env, jclass, jint prompt_tokens, jint output_tokens) {
    const BenchResult r = engine().bench(prompt_tokens, output_tokens);
    std::vector<jfloat> values = {(jfloat) r.prompt_tps, (jfloat) r.output_tps};
    for (const int32_t t : r.greedy) {
        values.push_back((jfloat) t);  // token ids are far below 2^24, exact in a float
    }
    jfloatArray out = env->NewFloatArray((jsize) values.size());
    env->SetFloatArrayRegion(out, 0, (jsize) values.size(), values.data());
    return out;
}

} // extern "C"
