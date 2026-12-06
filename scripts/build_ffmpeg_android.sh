#!/usr/bin/env bash
set -euo pipefail

# Builds trimmed GPLv3 FFmpeg 6.1.2 + x264 static PIC libraries (16 KB page-aligned, API 28+)
# for arm64-v8a & armeabi-v7a, plus fetches Google Oboe 1.9.0 source for CMake integration.
# Cached by GitHub Actions (actions/cache@v4) so subsequent builds restore in <3 seconds.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
PREBUILT_DIR="${REPO_ROOT}/third_party/prebuilt"
FFMPEG_OUT="${PREBUILT_DIR}/ffmpeg-android"
OBOE_OUT="${PREBUILT_DIR}/oboe"

FFMPEG_VERSION="6.1.2"
X264_COMMIT="31e19f92f00c7003fa115047ce50978bc98c3a0d"
OBOE_VERSION="1.9.0"

if [[ -f "${FFMPEG_OUT}/arm64-v8a/lib/libavformat.a" && \
      -f "${FFMPEG_OUT}/arm64-v8a/lib/libx264.a" && \
      -f "${FFMPEG_OUT}/armeabi-v7a/lib/libavformat.a" && \
      -f "${FFMPEG_OUT}/armeabi-v7a/lib/libx264.a" && \
      -f "${OBOE_OUT}/CMakeLists.txt" ]]; then
    echo "[AetherFX] Prebuilt FFmpeg ${FFMPEG_VERSION} + x264 + Oboe ${OBOE_VERSION} cache HIT — skipping build."
    exit 0
fi

ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "${ANDROID_NDK_HOME}" || ! -d "${ANDROID_NDK_HOME}" ]]; then
    echo "ERROR: ANDROID_NDK_HOME must point to Android NDK r27+." >&2
    exit 1
fi

HOST_OS="$(uname -s | tr '[:upper:]' '[:lower:]')"
TOOLCHAIN="${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/${HOST_OS}-x86_64"
if [[ ! -d "${TOOLCHAIN}" ]]; then
    echo "ERROR: NDK LLVM toolchain not found at ${TOOLCHAIN}" >&2
    exit 1
fi

NPROC="$(nproc 2>/dev/null || echo 4)"
WORK_DIR="$(mktemp -d /tmp/aether_ffmpeg_build.XXXXXX)"
trap 'rm -rf "${WORK_DIR}"' EXIT

mkdir -p "${FFMPEG_OUT}" "${PREBUILT_DIR}"

echo "[AetherFX] Downloading FFmpeg ${FFMPEG_VERSION}, x264, and Google Oboe ${OBOE_VERSION}..."
curl -fsSL "https://ffmpeg.org/releases/ffmpeg-${FFMPEG_VERSION}.tar.xz" -o "${WORK_DIR}/ffmpeg.tar.xz"
curl -fsSL "https://code.videolan.org/videolan/x264/-/archive/${X264_COMMIT}/x264-${X264_COMMIT}.tar.gz" -o "${WORK_DIR}/x264.tar.gz"
curl -fsSL "https://github.com/google/oboe/archive/refs/tags/${OBOE_VERSION}.tar.gz" -o "${WORK_DIR}/oboe.tar.gz"

tar -xf "${WORK_DIR}/ffmpeg.tar.xz" -C "${WORK_DIR}"
tar -xf "${WORK_DIR}/x264.tar.gz" -C "${WORK_DIR}"
tar -xf "${WORK_DIR}/oboe.tar.gz" -C "${WORK_DIR}"

rm -rf "${OBOE_OUT}"
mv "${WORK_DIR}/oboe-${OBOE_VERSION}" "${OBOE_OUT}"

FFMPEG_SRC="${WORK_DIR}/ffmpeg-${FFMPEG_VERSION}"
X264_SRC="${WORK_DIR}/x264-${X264_COMMIT}"

build_abi() {
    local ABI="$1"
    local PREFIX="${FFMPEG_OUT}/${ABI}"
    rm -rf "${PREFIX}"
    mkdir -p "${PREFIX}"

    local CC CXX AR RANLIB STRIP NM
    AR="${TOOLCHAIN}/bin/llvm-ar"
    RANLIB="${TOOLCHAIN}/bin/llvm-ranlib"
    STRIP="${TOOLCHAIN}/bin/llvm-strip"
    NM="${TOOLCHAIN}/bin/llvm-nm"

    local X264_HOST X264_ASM_FLAG FF_ARCH FF_CPU FF_ASM_FLAGS EXTRA_CFLAGS EXTRA_LDFLAGS
    if [[ "${ABI}" == "arm64-v8a" ]]; then
        CC="${TOOLCHAIN}/bin/aarch64-linux-android28-clang"
        CXX="${TOOLCHAIN}/bin/aarch64-linux-android28-clang++"
        X264_HOST="aarch64-linux-android"
        X264_ASM_FLAG=""
        FF_ARCH="aarch64"
        FF_CPU="armv8-a"
        FF_ASM_FLAGS="--enable-neon"
        EXTRA_CFLAGS="-O3 -fPIC -ffunction-sections -fdata-sections"
        EXTRA_LDFLAGS="-Wl,-z,max-page-size=16384"
    elif [[ "${ABI}" == "armeabi-v7a" ]]; then
        CC="${TOOLCHAIN}/bin/armv7a-linux-androideabi28-clang"
        CXX="${TOOLCHAIN}/bin/armv7a-linux-androideabi28-clang++"
        X264_HOST="armv7a-linux-androideabi"
        # Disable 32-bit ARMv7 hand-written ASM to guarantee zero TEXTREL / R_ARM_REL32 errors on Android API 28+
        X264_ASM_FLAG="--disable-asm"
        FF_ARCH="arm"
        FF_CPU="armv7-a"
        FF_ASM_FLAGS="--disable-asm"
        EXTRA_CFLAGS="-O3 -fPIC -march=armv7-a -mfloat-abi=softfp -mfpu=neon -ffunction-sections -fdata-sections"
        EXTRA_LDFLAGS="-Wl,--fix-cortex-a8"
    else
        echo "Unsupported ABI: ${ABI}" >&2
        exit 1
    fi

    echo "=== [${ABI}] Building static PIC libx264 ==="
    local X264_BUILD="${WORK_DIR}/build_x264_${ABI}"
    mkdir -p "${X264_BUILD}"
    pushd "${X264_BUILD}" >/dev/null
    CC="${CC}" AS="${CC}" AR="${AR}" RANLIB="${RANLIB}" STRIP="${STRIP}" \
        "${X264_SRC}/configure" \
        --prefix="${PREFIX}" \
        --host="${X264_HOST}" \
        --enable-static \
        --enable-pic \
        --disable-cli \
        --disable-opencl \
        --disable-lavf \
        --disable-ffms \
        --disable-gpac \
        --disable-lsmash \
        ${X264_ASM_FLAG} \
        --extra-cflags="${EXTRA_CFLAGS}" \
        --extra-ldflags="${EXTRA_LDFLAGS}"
    make -j"${NPROC}"
    make install-lib-static
    popd >/dev/null

    echo "=== [${ABI}] Building trimmed static PIC FFmpeg ${FFMPEG_VERSION} ==="
    local FF_BUILD="${WORK_DIR}/build_ffmpeg_${ABI}"
    mkdir -p "${FF_BUILD}"
    pushd "${FF_BUILD}" >/dev/null
    PKG_CONFIG_LIBDIR="${PREFIX}/lib/pkgconfig" \
        "${FFMPEG_SRC}/configure" \
        --prefix="${PREFIX}" \
        --target-os=android \
        --arch="${FF_ARCH}" \
        --cpu="${FF_CPU}" \
        --enable-cross-compile \
        --cc="${CC}" \
        --cxx="${CXX}" \
        --ar="${AR}" \
        --ranlib="${RANLIB}" \
        --strip="${STRIP}" \
        --nm="${NM}" \
        --pkg-config=pkg-config \
        --pkg-config-flags="--static" \
        --enable-pic \
        --enable-static \
        --disable-shared \
        --enable-gpl \
        --enable-version3 \
        --enable-libx264 \
        --enable-zlib \
        --disable-programs \
        --disable-doc \
        --disable-debug \
        --disable-avdevice \
        --disable-postproc \
        --disable-avfilter \
        --disable-network \
        --disable-vulkan \
        --disable-hwaccels \
        --disable-everything \
        --enable-protocol=file,pipe \
        --enable-demuxer=mov,matroska,mp3,wav,aac,flac,ogg,mpegts,avi,image2 \
        --enable-muxer=mp4,mov,adts,wav \
        --enable-decoder=h264,hevc,vp8,vp9,mpeg4,mjpeg,png,webp,bmp,aac,mp3,mp3float,opus,vorbis,flac,pcm_s16le,pcm_s24le,pcm_f32le,alac,ac3,eac3 \
        --enable-encoder=libx264,aac,pcm_s16le \
        --enable-parser=h264,hevc,vp8,vp9,aac,mpegaudio,opus,vorbis,flac,mpeg4video \
        --enable-bsf=h264_mp4toannexb,hevc_mp4toannexb,aac_adtstoasc,extract_extradata \
        ${FF_ASM_FLAGS} \
        --extra-cflags="${EXTRA_CFLAGS} -I${PREFIX}/include" \
        --extra-ldflags="${EXTRA_LDFLAGS} -L${PREFIX}/lib"
    make -j"${NPROC}"
    make install
    popd >/dev/null
}

build_abi "arm64-v8a"
build_abi "armeabi-v7a"

echo "[AetherFX] Prebuilt FFmpeg ${FFMPEG_VERSION} + x264 + Oboe ${OBOE_VERSION} installed to ${PREBUILT_DIR}."
