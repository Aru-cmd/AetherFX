cmake_minimum_required(VERSION 3.22)
project(aether_platform_hal LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

option(AETHER_BUILD_HOST_TESTS "Build C++20 host unit tests" ON)

add_library(aether_render_hal STATIC
    render_hal/gles3/gles3_executor.cpp
)

target_include_directories(aether_render_hal PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/include
)

if(ANDROID_NDK)
    target_compile_definitions(aether_render_hal PUBLIC AETHER_HAS_GLES3=1)
    target_link_libraries(aether_render_hal PUBLIC GLESv3 EGL log android)
endif()

if(AETHER_BUILD_HOST_TESTS AND NOT ANDROID_NDK)
    enable_testing()
    add_executable(test_hal_contract tests/test_hal_contract.cpp)
    target_link_libraries(test_hal_contract PRIVATE aether_render_hal)
    add_test(NAME hal_contract COMMAND test_hal_contract)
endif()
