#!/usr/bin/env bash
# Build iperf3 executable from official esnet/iperf source via Android NDK
# and place it at lib/<abi>/libiperf3.so for Android SELinux nativeLibraryDir execution.
#
# Supports both:
#   - Online CI mode (downloads SHA-256 verified esnet/iperf tarball)
#   - Offline F-Droid mode (set IPERF3_SRC=/path/to/iperf3-src from srclibs)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
IPERF_VER="${IPERF_VER:-3.17.1}"
IPERF_SHA256="${IPERF_SHA256:-105b4fe7fbce31c9b94a3fec10c46e3b4b298adc076e1e3af52b990e1faf2db9}"
IPERF_URL="https://github.com/esnet/iperf/archive/refs/tags/${IPERF_VER}.tar.gz"
ABIS="${ABIS:-arm64-v8a}"
API_LEVEL="${NDK_API:-24}"

# Locate Android NDK
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-${ANDROID_NDK:-}}}"
if [ -z "$NDK" ] && [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME/ndk" ]; then
    NDK="$(ls -d "$ANDROID_HOME/ndk/"* 2>/dev/null | sort -V | tail -n 1)"
fi
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
    echo "Error: Android NDK not found. Set ANDROID_NDK_HOME or ANDROID_HOME." >&2
    exit 1
fi

HOST_OS="$(uname -s | tr '[:upper:]' '[:lower:]')"
HOST_ARCH="$(uname -m)"
if [ "$HOST_OS" = "darwin" ]; then
    HOST_TAG="darwin-x86_64"
else
    HOST_TAG="linux-x86_64"
fi
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG"
if [ ! -d "$TOOLCHAIN" ]; then
    echo "Error: NDK LLVM toolchain not found at $TOOLCHAIN" >&2
    exit 1
fi

WORK="$ROOT/build/iperf3-work"
rm -rf "$WORK"
mkdir -p "$WORK"

if [ -n "${IPERF3_SRC:-}" ] && [ -d "$IPERF3_SRC" ]; then
    echo "[iperf3] Using local source: $IPERF3_SRC"
    cp -R "$IPERF3_SRC" "$WORK/src"
else
    TARBALL="$WORK/iperf-${IPERF_VER}.tar.gz"
    echo "[iperf3] Downloading esnet/iperf v${IPERF_VER}..."
    curl -fsSL "$IPERF_URL" -o "$TARBALL"
    if [ "${SKIP_SHA256:-0}" != "1" ]; then
        GOT_SHA="$(sha256sum "$TARBALL" 2>/dev/null | awk '{print $1}' || shasum -a 256 "$TARBALL" | awk '{print $1}')"
        echo "[iperf3] SHA-256: $GOT_SHA"
        if [ -n "$IPERF_SHA256" ] && [ "$GOT_SHA" != "$IPERF_SHA256" ]; then
            echo "[iperf3] Warning: expected $IPERF_SHA256, got $GOT_SHA" >&2
            exit 1
        fi
    fi
    tar -xzf "$TARBALL" -C "$WORK"
    mv "$WORK/iperf-${IPERF_VER}" "$WORK/src"
fi

for ABI in $ABIS; do
    case "$ABI" in
        arm64-v8a)
            TRIPLE="aarch64-linux-android"
            CLANG_PREFIX="aarch64-linux-android${API_LEVEL}"
            ;;
        armeabi-v7a)
            TRIPLE="arm-linux-androideabi"
            CLANG_PREFIX="armv7a-linux-androideabi${API_LEVEL}"
            ;;
        x86_64)
            TRIPLE="x86_64-linux-android"
            CLANG_PREFIX="x86_64-linux-android${API_LEVEL}"
            ;;
        *)
            echo "Unsupported ABI: $ABI" >&2
            exit 1
            ;;
    esac

    echo "[iperf3] Cross-compiling for $ABI ($CLANG_PREFIX)..."
    BUILD_DIR="$WORK/build-$ABI"
    rm -rf "$BUILD_DIR"
    cp -R "$WORK/src" "$BUILD_DIR"

    (
        cd "$BUILD_DIR"
        export CC="$TOOLCHAIN/bin/${CLANG_PREFIX}-clang"
        export AR="$TOOLCHAIN/bin/llvm-ar"
        export RANLIB="$TOOLCHAIN/bin/llvm-ranlib"
        export STRIP="$TOOLCHAIN/bin/llvm-strip"
        export CFLAGS="-O2 -fPIE"
        export LDFLAGS="-pie"
        ./configure \
            --host="$TRIPLE" \
            --disable-shared \
            --enable-static \
            --without-openssl \
            --disable-profiling >/dev/null
        make -j"$(nproc 2>/dev/null || sysctl -n hw.ncpu 2>/dev/null || echo 2)" >/dev/null
        "$STRIP" src/iperf3
        mkdir -p "$ROOT/lib/$ABI"
        cp src/iperf3 "$ROOT/lib/$ABI/libiperf3.so"
        chmod 755 "$ROOT/lib/$ABI/libiperf3.so"
    )
    ls -lh "$ROOT/lib/$ABI/libiperf3.so"
done

rm -rf "$WORK"
echo "[iperf3] Built successfully from source."
