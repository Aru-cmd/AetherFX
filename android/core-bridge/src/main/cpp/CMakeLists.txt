cmake_minimum_required(VERSION 3.22)
project(aether_core_bridge LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(REPO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../..")
set(PLATFORM_HAL_DIR "${REPO_ROOT}/platform-hal")

# Build C++20 RenderHAL from shared platform-hal
set(AETHER_BUILD_HOST_TESTS OFF CACHE BOOL "" FORCE)
add_subdirectory("${PLATFORM_HAL_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/platform-hal")

# Prebuilt Rust staticlib produced by cargo-ndk into src/main/jniLibs/${ANDROID_ABI}/
set(RUST_LIB_PATH "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libaether_engine_ffi.so")

add_library(aether_engine_ffi SHARED IMPORTED)
set_target_properties(aether_engine_ffi PROPERTIES
    IMPORTED_LOCATION "${RUST_LIB_PATH}"
)

add_library(aether_jni SHARED
    jni_bridge.cpp
)

# ADR-007: Enforce 16 KB ELF page alignment required for Android 15+ devices & Play Store
target_link_options(aether_jni PRIVATE "-Wl,-z,max-page-size=16384")

target_link_libraries(aether_jni
    PRIVATE
        aether_render_hal
        aether_engine_ffi
        GLESv3
        EGL
        android
        log
)
