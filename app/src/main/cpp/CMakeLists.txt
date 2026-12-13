cmake_minimum_required(VERSION 3.22.1)
project(eyewear_llama LANGUAGES C CXX)

include(FetchContent)

# llama.cpp（plamo3 アーキテクチャ対応のタグを固定）
set(LLAMA_CPP_TAG "b11960" CACHE STRING "llama.cpp tag")
set(LLAMA_CPP_SOURCE_DIR "" CACHE PATH "既に展開済みの llama.cpp があればそのパス")

set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
if(ANDROID AND CMAKE_SYSTEM_PROCESSOR MATCHES "aarch64|arm64")
    # Snapdragon 8 Gen 3 は dotprod / i8mm / fp16 を持つ。Q4_0 の高速カーネルが効く。
    set(GGML_CPU_ARM_ARCH "armv8.6-a+fp16+dotprod+i8mm" CACHE STRING "" FORCE)
endif()

if(LLAMA_CPP_SOURCE_DIR)
    add_subdirectory(${LLAMA_CPP_SOURCE_DIR} llama_build)
else()
    FetchContent_Declare(
        llama_cpp
        URL https://github.com/ggml-org/llama.cpp/archive/refs/tags/${LLAMA_CPP_TAG}.tar.gz
        DOWNLOAD_EXTRACT_TIMESTAMP TRUE
    )
    FetchContent_MakeAvailable(llama_cpp)
endif()

add_library(eyewear_llama SHARED llama_jni.cpp)
target_link_libraries(eyewear_llama PRIVATE llama)
if(ANDROID)
    target_link_libraries(eyewear_llama PRIVATE android log)
endif()
