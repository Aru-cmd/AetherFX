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

add_library(aether_media_hal STATIC
    media_hal/decoder_pool.cpp
    media_hal/ffmpeg_media.cpp
)
target_include_directories(aether_media_hal PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/include
)

add_library(aether_audio_hal STATIC
    audio_hal/oboe_audio_engine.cpp
)
target_include_directories(aether_audio_hal PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/include
)

if(ANDROID_NDK)
    target_compile_definitions(aether_render_hal PUBLIC AETHER_HAS_GLES3=1)
    target_link_libraries(aether_render_hal PUBLIC GLESv3 EGL log android)

    get_filename_component(AETHER_REPO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/.." ABSOLUTE)
    set(AETHER_FFMPEG_DIR "${AETHER_REPO_ROOT}/third_party/prebuilt/ffmpeg-android/${ANDROID_ABI}")
    set(AETHER_OBOE_DIR "${AETHER_REPO_ROOT}/third_party/prebuilt/oboe")

    if(EXISTS "${AETHER_FFMPEG_DIR}/lib/libavformat.a")
        target_compile_definitions(aether_media_hal PUBLIC AETHER_HAS_FFMPEG=1)
        target_include_directories(aether_media_hal PUBLIC "${AETHER_FFMPEG_DIR}/include")
        target_link_libraries(aether_media_hal PUBLIC
            "${AETHER_FFMPEG_DIR}/lib/libavformat.a"
            "${AETHER_FFMPEG_DIR}/lib/libavcodec.a"
            "${AETHER_FFMPEG_DIR}/lib/libswresample.a"
            "${AETHER_FFMPEG_DIR}/lib/libswscale.a"
            "${AETHER_FFMPEG_DIR}/lib/libavutil.a"
            "${AETHER_FFMPEG_DIR}/lib/libx264.a"
            z
            m
            log
        )
    endif()

    if(EXISTS "${AETHER_OBOE_DIR}/CMakeLists.txt")
        add_subdirectory("${AETHER_OBOE_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/oboe" EXCLUDE_FROM_ALL)
        target_compile_definitions(aether_audio_hal PUBLIC AETHER_HAS_OBOE=1)
        target_link_libraries(aether_audio_hal PUBLIC oboe log aaudio OpenSLES)
    endif()
else()
    find_package(PkgConfig QUIET)
    if(PkgConfig_FOUND)
        pkg_check_modules(FFMPEG QUIET
            libavformat
            libavcodec
            libswresample
            libswscale
            libavutil
        )
        if(FFMPEG_FOUND)
            target_compile_definitions(aether_media_hal PUBLIC AETHER_HAS_FFMPEG=1)
            target_include_directories(aether_media_hal PUBLIC ${FFMPEG_INCLUDE_DIRS})
            target_link_libraries(aether_media_hal PUBLIC ${FFMPEG_LIBRARIES})
        endif()
    endif()
endif()

if(AETHER_BUILD_HOST_TESTS AND NOT ANDROID_NDK)
    enable_testing()
    add_executable(test_hal_contract tests/test_hal_contract.cpp)
    target_link_libraries(test_hal_contract PRIVATE aether_render_hal aether_audio_hal)
    add_test(NAME hal_contract COMMAND test_hal_contract)

    add_executable(test_decoder_pool tests/test_decoder_pool.cpp)
    target_link_libraries(test_decoder_pool PRIVATE aether_media_hal)
    add_test(NAME decoder_pool COMMAND test_decoder_pool)

    if(FFMPEG_FOUND)
        add_executable(test_ffmpeg_export tests/test_ffmpeg_export.cpp)
        target_link_libraries(test_ffmpeg_export PRIVATE aether_media_hal)
        add_test(NAME ffmpeg_export COMMAND test_ffmpeg_export)
    endif()
endif()
