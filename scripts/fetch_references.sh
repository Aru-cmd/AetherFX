#!/usr/bin/env bash
# Fetches pinned reference repositories (LibreCuts & Open-Motion) into third_party/reference/
# (gitignored) for architecture/UX inspection.
# NOTE (ADR-002): DO NOT copy GLSL shaders from Open-Motion — AetherFX shaders are 100% clean-room.

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REF_DIR="${ROOT_DIR}/third_party/reference"
mkdir -p "${REF_DIR}"

LIBRECUTS_URL="https://github.com/tharunbirla/LibreCuts.git"
LIBRECUTS_SHA="a510390371fae96f0b44b833c941213bba8f3570"

OPENMOTION_URL="https://github.com/Hada45/Open-Motion.git"
OPENMOTION_SHA="4fc967517492d4d84dbfa431c9f11695bdaec537"

fetch_pinned() {
  local name="$1"
  local url="$2"
  local sha="$3"
  local dest="${REF_DIR}/${name}"

  if [ -d "${dest}/.git" ]; then
    echo "[ref] ${name} already exists at ${dest}"
  else
    echo "[ref] Cloning ${name} (${sha})..."
    git clone --filter=blob:limit=500k --no-checkout "${url}" "${dest}"
  fi
  git -C "${dest}" fetch --depth 1 origin "${sha}"
  git -C "${dest}" checkout -f "${sha}"
  echo "[ref] ${name} pinned at $(git -C "${dest}" rev-parse --short HEAD)"
}

fetch_pinned "LibreCuts" "${LIBRECUTS_URL}" "${LIBRECUTS_SHA}"
fetch_pinned "Open-Motion" "${OPENMOTION_URL}" "${OPENMOTION_SHA}"
