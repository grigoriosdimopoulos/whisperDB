cmake_minimum_required(VERSION 3.22.1)
project(mneme LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# Sources are fetched at pinned commits by scripts/fetch-deps.sh
get_filename_component(REPO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
set(THIRD_PARTY "${REPO_ROOT}/third_party")
foreach (dep llama.cpp whisper.cpp)
    if (NOT EXISTS "${THIRD_PARTY}/${dep}/CMakeLists.txt")
        message(FATAL_ERROR "third_party/${dep} is missing. Run scripts/fetch-deps.sh first.")
    endif ()
endforeach ()

# --- one ggml for both engines ------------------------------------------------
# llama.cpp and whisper.cpp each carry a copy of ggml and use whichever target
# exists first. llama.cpp goes first, so its newer ggml and the options below
# are the ones that count for both.
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)

set(GGML_NATIVE       OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE    OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP       OFF CACHE BOOL "" FORCE)  # ggml's own threads can be kept on the fast cores
set(GGML_BUILD_TESTS  OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)

if (ANDROID)
    # Backends are plugins: the app loads the one that fits the phone at run time.
    set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
    if (ANDROID_ABI STREQUAL "arm64-v8a")
        # One CPU library per ARM generation (dotprod, fp16, i8mm, SVE2, SME).
        # Without this the engine would run on plain 2011 NEON instructions.
        set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)

        set(GGML_OPENCL ON CACHE BOOL "" FORCE)
        set(GGML_OPENCL_EMBED_KERNELS ON CACHE BOOL "" FORCE)
        set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)
        set(GGML_OPENCL_USE_ADRENO_BIN_KERNELS OFF CACHE BOOL "" FORCE)

        add_library(opencl_link_stub SHARED opencl_link_stub.c)
        set_target_properties(opencl_link_stub PROPERTIES
            OUTPUT_NAME OpenCL
            LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/link-only")
        set(OpenCL_INCLUDE_DIR "${THIRD_PARTY}/OpenCL-Headers" CACHE PATH "" FORCE)
        set(OpenCL_LIBRARY opencl_link_stub CACHE STRING "" FORCE)
    else ()
        # x86_64 is only for the emulator: the baseline of the Android ABI.
        set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
        set(GGML_SSE42 ON CACHE BOOL "" FORCE)
        foreach (feature AVX AVX2 AVX_VNNI BMI2 FMA F16C AVX512 AVX512_VBMI AVX512_VNNI AVX512_BF16)
            set(GGML_${feature} OFF CACHE BOOL "" FORCE)
        endforeach ()
    endif ()
endif ()

set(LLAMA_BUILD_COMMON   ON  CACHE BOOL "" FORCE)  # chat templates (Jinja)
set(LLAMA_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP      OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL        OFF CACHE BOOL "" FORCE)
add_subdirectory("${THIRD_PARTY}/llama.cpp" llama.cpp)

set(WHISPER_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
add_subdirectory("${THIRD_PARTY}/whisper.cpp" whisper.cpp EXCLUDE_FROM_ALL)
if (ANDROID AND ANDROID_ABI STREQUAL "x86_64")
    # An emulator without hardware support reads 16 bytes for CVTPS2PD instead of 8,
    # and dies when they are the last ones before a page it may not touch.
    target_compile_options(whisper PRIVATE -fno-vectorize -fno-slp-vectorize)
endif ()

# --- our engine ---------------------------------------------------------------
set(MNEME_CORE
    core/backends.cpp
    core/cohere.cpp
    core/letters.cpp
    core/lexicon.cpp
    core/llm.cpp
    core/log.cpp
    core/mel.cpp
    core/sound.cpp
    core/stt.cpp
    core/text.cpp
    core/wording.cpp)

if (ANDROID)
    add_library(mneme SHARED ${MNEME_CORE} jni/llm_jni.cpp jni/stt_jni.cpp)
    target_link_libraries(mneme PRIVATE llama-common llama whisper ggml log android)
    # Only the JNI entry points are visible from outside.
    set_target_properties(mneme PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON)
    if (TARGET ggml-opencl)
        add_dependencies(mneme ggml-opencl)
    endif ()
else ()
    # The same engine on a desktop computer, for tests with real models.
    add_library(mneme_core STATIC ${MNEME_CORE})
    target_include_directories(mneme_core PUBLIC core)
    target_link_libraries(mneme_core PUBLIC llama-common llama whisper ggml ${CMAKE_DL_LIBS})
    add_executable(mneme_cli tests/mneme_cli.cpp)
    target_link_libraries(mneme_cli PRIVATE mneme_core)
    add_executable(text_test tests/text_test.cpp core/letters.cpp core/lexicon.cpp core/text.cpp core/wording.cpp)
    target_include_directories(text_test PRIVATE core)
    add_executable(sound_test tests/sound_test.cpp core/sound.cpp)
    target_include_directories(sound_test PRIVATE core)
endif ()
