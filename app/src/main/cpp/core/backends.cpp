#include "backends.h"

#include <dirent.h>
#include <dlfcn.h>
#include <unistd.h>

#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <mutex>

#include "ggml-cpu.h"
#include "log.h"

namespace mneme {

namespace {

std::mutex g_mutex;

long read_long(const char * path) {
    FILE * f = std::fopen(path, "r");
    if (!f) {
        return -1;
    }
    long v = -1;
    if (std::fscanf(f, "%ld", &v) != 1) {
        v = -1;
    }
    std::fclose(f);
    return v;
}

CpuTopology detect_topology() {
    CpuTopology t;
    t.total = std::max(1, (int) sysconf(_SC_NPROCESSORS_CONF));

    // Prefer the scheduler's own capacity figure: two cores with the same clock
    // can still differ a lot (an A720 at 3.0 GHz is not an X4 at 3.0 GHz).
    std::vector<std::pair<long, int>> speed;
    for (int pass = 0; pass < 2 && speed.empty(); ++pass) {
        const char * pattern = pass == 0 ? "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq"
                                         : "/sys/devices/system/cpu/cpu%d/cpu_capacity";
        for (int i = 0; i < t.total; ++i) {
            char path[128];
            std::snprintf(path, sizeof(path), pattern, i);
            const long v = read_long(path);
            if (v > 0) {
                speed.emplace_back(v, i);
            }
        }
        if ((int) speed.size() != t.total) {
            speed.clear();
        }
    }

    if (speed.empty()) {
        for (int i = 0; i < t.total; ++i) {
            t.fast_cores.push_back(i);
        }
        return t;
    }

    std::stable_sort(speed.begin(), speed.end(), [](const auto & a, const auto & b) { return a.first > b.first; });
    const long best = speed.front().first;
    for (const auto & s : speed) {
        if (s.first * 100 >= best * 78) {
            t.fast_cores.push_back(s.second);
        }
    }
    // A lone prime core is not a team: take the next cluster as well.
    if (t.fast_cores.size() < 2) {
        const size_t want = std::min<size_t>(speed.size(), 4);
        for (size_t i = t.fast_cores.size(); i < want; ++i) {
            t.fast_cores.push_back(speed[i].second);
        }
    }
    return t;
}

} // namespace

const CpuTopology & cpu_topology() {
    static const CpuTopology topology = detect_topology();
    return topology;
}

bool load_cpu_backend(const std::string & lib_dir) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU) != nullptr) {
        return true;  // already loaded, or linked in statically
    }

    DIR * dir = opendir(lib_dir.c_str());
    if (!dir) {
        MLOGE("cannot open library folder %s", lib_dir.c_str());
        return false;
    }
    int best_score = -1;
    std::string best;
    while (const dirent * e = readdir(dir)) {
        const std::string name = e->d_name;
        if (name.rfind("libggml-cpu", 0) != 0 || name.size() < 4 || name.compare(name.size() - 3, 3, ".so") != 0) {
            continue;
        }
        const std::string path = lib_dir + "/" + name;
        void * handle = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (!handle) {
            MLOGW("cannot load %s: %s", name.c_str(), dlerror());
            continue;
        }
        // Every variant can tell whether this CPU supports it (0 = no).
        auto score_fn = reinterpret_cast<int (*)()>(dlsym(handle, "ggml_backend_score"));
        const int score = score_fn ? score_fn() : 1;
        if (score > 0 && score > best_score) {
            best_score = score;
            best = path;
        }
        dlclose(handle);
    }
    closedir(dir);

    if (best.empty() || ggml_backend_load(best.c_str()) == nullptr) {
        MLOGE("no usable CPU backend in %s", lib_dir.c_str());
        return false;
    }
    MLOGI("CPU backend: %s", best.substr(best.rfind('/') + 1).c_str());
    return true;
}

ggml_backend_dev_t gpu_device() {
    for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        const auto type = ggml_backend_dev_type(dev);
        if (type == GGML_BACKEND_DEVICE_TYPE_GPU || type == GGML_BACKEND_DEVICE_TYPE_IGPU) {
            return dev;
        }
    }
    return nullptr;
}

ggml_backend_dev_t load_gpu_backend(const std::string & lib_dir, const std::string & cache_dir) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (ggml_backend_dev_t dev = gpu_device()) {
        return dev;
    }
    static bool tried = false;
    if (tried) {
        return nullptr;
    }
    tried = true;

    if (!cache_dir.empty()) {
        setenv("GGML_OPENCL_KERNEL_CACHE_DIR", cache_dir.c_str(), 1);
    }
    const std::string path = lib_dir + "/libggml-opencl.so";
    if (access(path.c_str(), R_OK) != 0) {
        return nullptr;
    }
    if (ggml_backend_load(path.c_str()) == nullptr) {
        MLOGW("the OpenCL backend did not load on this device");
        return nullptr;
    }
    return gpu_device();
}

std::string cpu_features() {
    ggml_backend_dev_t dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    if (!dev) {
        return "";
    }
    auto get_features = reinterpret_cast<ggml_backend_get_features_t>(
        ggml_backend_reg_get_proc_address(ggml_backend_dev_backend_reg(dev), "ggml_backend_get_features"));
    if (!get_features) {
        return "";
    }
    std::string out;
    for (const ggml_backend_feature * f = get_features(ggml_backend_dev_backend_reg(dev)); f && f->name; ++f) {
        const std::string name = f->name;
        if (std::string(f->value) == "0" || name == "NEON" || name == "ARM_FMA" || name == "SSE3" || name == "SSSE3" ||
            name == "REPACK" || name == "LLAMAFILE" || name == "FMA" || name == "F16C") {
            continue;
        }
        if (!out.empty()) {
            out += " · ";
        }
        out += name;
    }
    return out;
}

void * cpu_function(const char * name) {
    ggml_backend_dev_t dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    return dev ? ggml_backend_reg_get_proc_address(ggml_backend_dev_backend_reg(dev), name) : nullptr;
}

void ThreadTeam::start(ggml_backend_t backend, int threads) {
    stop();
    backend_ = backend;
    size_ = std::max(1, threads);
    if (auto set_threads = cpu_proc<ggml_backend_set_n_threads_t>("ggml_backend_set_n_threads")) {
        set_threads(backend, size_);
    }
    auto new_pool = cpu_proc<decltype(ggml_threadpool_new) *>("ggml_threadpool_new");
    auto set_pool = cpu_proc<decltype(ggml_backend_cpu_set_threadpool) *>("ggml_backend_cpu_set_threadpool");
    if (!new_pool || !set_pool) {
        return;
    }
    const CpuTopology & topo = cpu_topology();
    const int fast = (int) topo.fast_cores.size();
    ggml_threadpool_params params = ggml_threadpool_params_default(size_);
    if (size_ <= fast && fast < topo.total) {
        for (int core : topo.fast_cores) {
            if (core < GGML_MAX_N_THREADS) {
                params.cpumask[core] = true;
            }
        }
    }
    params.strict_cpu = false;
    pool_ = new_pool(&params);
    if (pool_) {
        set_pool(backend, pool_);
    }
}

void ThreadTeam::stop() {
    if (pool_) {
        if (auto set_pool = cpu_proc<decltype(ggml_backend_cpu_set_threadpool) *>("ggml_backend_cpu_set_threadpool")) {
            set_pool(backend_, nullptr);
        }
        if (auto free_pool = cpu_proc<decltype(ggml_threadpool_free) *>("ggml_threadpool_free")) {
            free_pool(pool_);
        }
    }
    pool_ = nullptr;
    backend_ = nullptr;
    size_ = 0;
}

} // namespace mneme
