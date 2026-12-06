#pragma once

#include "engine_ffi.h"

#include <jni.h>

#include <cstdint>
#include <string>
#include <vector>

namespace aether::android {

struct ExportRequest {
    EngineHandle* engine = nullptr;  // Ownership taken & released via engine_destroy before return
    std::string temp_mp4_path;
    uint32_t width = 1080;
    uint32_t height = 1920;
    uint32_t fps = 30;
    int64_t duration_us = 1'000'000;
    std::vector<uint64_t> image_asset_keys;
    jobject asset_provider_global = nullptr;  // Owned global ref released before return
    jobject callback_global = nullptr;        // Owned global ref released before return
};

/// Runs WYSIWYG deterministic MP4 export (AMediaCodec HW Surface + AAC + AMediaMuxer,
/// with automatic FFmpeg libx264 + AAC software fallback).
/// Returns empty string on success, "CANCELLED" if cancelled, or error message.
std::string run_wysiwyg_export(JavaVM* jvm, ExportRequest& req);

}  // namespace aether::android
