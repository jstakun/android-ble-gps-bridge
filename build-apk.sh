#!/usr/bin/env bash
# Local containerized Android APK build script using Podman (no Android Studio needed).
#
# Usage:
#   ./build-apk.sh          # Run unit tests and build debug APK
#   ./build-apk.sh clean    # Clean build directory first, then test & build

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IMAGE="ghcr.io/cirruslabs/android-sdk:35"
GRADLE_VERSION="8.10.2"
CACHE_VOLUME="android-ble-gps-bridge-gradle-cache"
EXTRA_TASKS=""

if [[ "${1:-}" == "clean" ]]; then
  EXTRA_TASKS="clean"
fi

if ! command -v podman >/dev/null 2>&1; then
  echo "ERROR: podman is required to run this containerized build." >&2
  exit 1
fi

echo "Building android-ble-gps-bridge APK using ${IMAGE} (Gradle ${GRADLE_VERSION})..."

podman run --rm \
  -v "${SCRIPT_DIR}:/project:Z" \
  -v "${CACHE_VOLUME}:/root/.gradle" \
  -v "${CACHE_VOLUME}-android:/root/.android" \
  -w /project \
  "${IMAGE}" \
  bash -ec "
    GRADLE_DIR=/root/.gradle/dist/gradle-${GRADLE_VERSION}
    if [ ! -x \"\${GRADLE_DIR}/bin/gradle\" ]; then
      mkdir -p /root/.gradle/dist
      curl -fsSL -o /tmp/gradle.zip https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip
      unzip -q /tmp/gradle.zip -d /root/.gradle/dist
      rm -f /tmp/gradle.zip
    fi
    \"\${GRADLE_DIR}/bin/gradle\" --no-daemon ${EXTRA_TASKS} testDebugUnitTest assembleDebug
  "

APK_PATH="${SCRIPT_DIR}/app/build/outputs/apk/debug/app-debug.apk"
DIST_APK="${SCRIPT_DIR}/dist/android-ble-gps-bridge.apk"
if [[ -f "${APK_PATH}" ]]; then
  mkdir -p "${SCRIPT_DIR}/dist"
  cp "${APK_PATH}" "${DIST_APK}"
  echo ""
  echo "Build succeeded:"
  ls -lh "${DIST_APK}"
else
  echo "ERROR: Expected APK not found at ${APK_PATH}" >&2
  exit 1
fi
