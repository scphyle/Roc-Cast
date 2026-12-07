#!/usr/bin/env bash
# Build libroc.so (roc-toolkit) from source for Android with a 16 KB page aligned
# NDK (r28+). Output goes to roc/libroc/{include,lib}/<abi>/, which the :roc module
# links against and packages.
#
# Usage: roc/build-libroc.sh [abi ...]       (default: arm64-v8a armeabi-v7a x86_64)
#
# Needs: git, cmake, make, python3 (scons is installed into a local venv if missing),
# ragel (optional; built from the bundled source if missing, needing a host C++ compiler),
# and the Android NDK (ANDROID_NDK_ROOT, or ANDROID_HOME/ANDROID_SDK_ROOT +
# NDK_VERSION, or ~/Android/Sdk).
#
# Builds offline: roc-toolkit is the roc/roc-toolkit submodule (pinned to v0.2.6), and
# its 3rdparty/_distfiles submodule bundles the libuv, OpenFEC, SpeexDSP and Ragel
# sources, so nothing is downloaded. Clone with --recurse-submodules.

set -euo pipefail

# roc-java 0.2.1 (vendored in src/main) targets the roc-toolkit 0.2.x C API, which is
# why the submodule is pinned to v0.2.6.
NDK_VERSION="${NDK_VERSION:-28.2.13676358}"
API=29   # = minSdk

here="$(cd "$(dirname "$0")" && pwd)"
work="$here/build"
src="$here/roc-toolkit"
out="$here/libroc"

abis=("$@")
[ ${#abis[@]} -eq 0 ] && abis=(arm64-v8a armeabi-v7a x86_64)

# --- NDK ---
if [ -n "${ANDROID_NDK_ROOT:-}" ]; then
    ndk="$ANDROID_NDK_ROOT"
else
    sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
    ndk="$sdk/ndk/$NDK_VERSION"
fi
toolchain="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
[ -d "$toolchain" ] || { echo "error: NDK toolchain not found at $toolchain" >&2; exit 1; }

# --- scons ---
mkdir -p "$work"
if ! command -v scons >/dev/null; then
    [ -x "$work/venv/bin/scons" ] || {
        python3 -m venv "$work/venv"
        "$work/venv/bin/pip" install -q scons
    }
    export PATH="$work/venv/bin:$PATH"
fi
export PATH="$toolchain:$PATH"

# Third-party CMake projects (libuv 1.35) declare cmake_minimum_required < 3.5,
# which CMake 4 rejects without this.
export CMAKE_POLICY_VERSION_MINIMUM=3.5

# --- roc-toolkit source: submodule, patched ---
if [ ! -f "$src/SConstruct" ] || [ ! -d "$src/3rdparty/_distfiles/tarballs" ]; then
    git -C "$here/.." submodule update --init --recursive roc/roc-toolkit
fi
# Start from a clean tree each run (keeps the bundled sources), then patch:
# build against API 29 instead of 21, since libuv needs pthread_barrier_* (API 24+).
git -C "$src" checkout -q -- .
git -C "$src" clean -q -fdx -e 3rdparty/_distfiles
git -C "$src" apply "$here/patches/roc-toolkit-android-api29.patch"

host_for() {
    case "$1" in
        arm64-v8a)   echo "aarch64-linux-android$API" ;;
        armeabi-v7a) echo "armv7a-linux-androideabi$API" ;;
        x86)         echo "i686-linux-android$API" ;;
        x86_64)      echo "x86_64-linux-android$API" ;;
        *) echo "error: unknown ABI $1" >&2; exit 1 ;;
    esac
}

# Ragel is a build-time code generator: use the system one if present (F-Droid
# installs it), else build it from the bundled source, which needs a host C++ compiler.
thirdparty=libuv,openfec,speexdsp
command -v ragel >/dev/null || thirdparty+=",ragel"

for abi in "${abis[@]}"; do
    host="$(host_for "$abi")"
    args=(
        -C "$src"
        --compiler=clang
        # Given explicitly: roc detects it from /usr/bin/gcc or clang, which a
        # minimal build machine may not have. The NDK path above is linux-x86_64 too.
        --build=x86_64-pc-linux-gnu
        --host="$host"
        --incdir="$out/include/$abi"
        --libdir="$out/lib/$abi"
        --mandir="$work/man"
        --disable-soversion
        --disable-tools
        --disable-pulseaudio
        --disable-sox
        --disable-openssl
        --build-3rdparty="$thirdparty"
    )
    echo ">>> building libroc for $abi ($host)"
    scons -Q -j"$(nproc)" "${args[@]}"
    scons -Q "${args[@]}" install
    rm -rf "$out/lib/$abi/pkgconfig"
done

# Leave the submodule as checked out: drop build trees (extracted third-party
# sources, CMake probe binaries) and the patch, so nothing generated stays behind.
git -C "$src" checkout -q -- .
git -C "$src" clean -q -fdx -e 3rdparty/_distfiles
rm -rf "$work/man"

echo ">>> done: $out"
