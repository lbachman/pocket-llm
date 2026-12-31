cmake_minimum_required(VERSION 3.22)
project(pocketllm LANGUAGES C CXX)

include(FetchContent)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
# Keep the native math kernels optimized even in an Android debug APK.
add_compile_options("$<$<CONFIG:Debug>:-O2>")
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
# Keep a portable ARM64 CPU baseline; no device-specific -march flags.
set_property(GLOBAL PROPERTY JOB_POOLS native_compile=2)
set(CMAKE_JOB_POOL_COMPILE native_compile)

# llama.cpp v1.3.0, pinned by commit and archive checksum for reproducible builds.
FetchContent_Declare(llama_cpp
    URL https://codeload.github.com/ggml-org/llama.cpp/tar.gz/e805ea6e42950253a1e01e3eb66f7fb147d5648b
    URL_HASH SHA256=97b87379c8cc8dfd5774186c2b259e420ce7adff41bc38927a2203c7f1f43e55
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
)
FetchContent_MakeAvailable(llama_cpp)

add_library(pocketllm SHARED pocketllm.cpp)
target_compile_features(pocketllm PRIVATE cxx_std_17)
target_link_libraries(pocketllm PRIVATE llama android log)
# Android 15+ devices can use 16 KB pages.
target_link_options(pocketllm PRIVATE "-Wl,-z,max-page-size=16384")
