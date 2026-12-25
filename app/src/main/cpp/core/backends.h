#pragma once

#include <string>
#include <vector>

#include "ggml-backend.h"

namespace mneme {

// The cores that are worth using for heavy work. Phones mix fast and slow
// cores; one slow core in the team makes every fast core wait for it.
struct CpuTopology {
    int total = 0;
    std::vector<int> fast_cores;  // ids, fastest first
};

const CpuTopology & cpu_topology();

// Loads the ggml CPU backend built for the instruction set of this device
// (dotprod, fp16, i8mm, SVE2, SME, ...). Safe to call many times.
bool load_cpu_backend(const std::string & lib_dir);

// Loads the OpenCL backend for Adreno GPUs. Returns the GPU device, or nullptr
// when this device has none that ggml can use. Compiled kernels are cached in
// cache_dir so that only the very first start is slow.
ggml_backend_dev_t load_gpu_backend(const std::string & lib_dir, const std::string & cache_dir);

ggml_backend_dev_t gpu_device();

// For example "armv8.6 · dotprod · i8mm".
std::string cpu_features();

} // namespace mneme
