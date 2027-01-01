#!/bin/bash
# The Android player library (dev.jdtech.mpv) is built without FFmpeg's sound filters, and shaking the phone in the
# big moments of a film needs the player to measure the sound it plays (FilmPulse.kt). This builds libavfilter.so of the
# same FFmpeg release with just the filters for that; it takes the place of the library's own copy.
# Requires an Android NDK (ANDROID_NDK_HOME).
set -euo pipefail

# The version inside dev.jdtech.mpv:libmpv 1.0.0 (its buildscripts/include/depinfo.sh): change them together.
FFMPEG=n8.1
API=26
FILTERS=acompressor,aformat,ametadata,anull,anullsink,aresample,asetnsamples,asplit,astats,bandpass,dynaudnorm,highpass,lowpass,pan

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${ROOT}/.build/libavfilter-android"
OUT="${ROOT}/android/app/libs/libavfilter"
JOBS="$(nproc 2>/dev/null || sysctl -n hw.ncpu)"
export PATH="$(echo "${ANDROID_NDK_HOME}"/toolchains/llvm/prebuilt/*/bin):${PATH}"

rm -rf "${WORK}"
mkdir -p "${WORK}" "${OUT}"
git clone -q --depth 1 --branch "${FFMPEG}" https://github.com/FFmpeg/FFmpeg.git "${WORK}/ffmpeg"

build() { # ABI, clang triple, FFmpeg arch, cpu, compiler flags, more options
  local abi="$1" cc="$2${API}-clang"
  mkdir -p "${WORK}/${abi}" "${OUT}/${abi}"
  cd "${WORK}/${abi}"
  # Only what libavfilter itself needs: the other libraries stay the player library's own.
  "${WORK}/ffmpeg/configure" \
    --target-os=android --enable-cross-compile --cross-prefix=llvm- --cc="${cc}" --arch="$3" --cpu="$4" --nm=llvm-nm \
    --extra-cflags="$5" --extra-ldflags="-Wl,-O1,--icf=safe -Wl,-z,max-page-size=16384" \
    --disable-static --enable-shared --enable-gpl --enable-version3 --disable-vulkan --disable-v4l2-m2m \
    --disable-doc --disable-programs --disable-everything --disable-autodetect --enable-protocol=pipe \
    --enable-filter="${FILTERS}" ${6:-} >/dev/null || { tail -40 ffbuild/config.log; exit 1; }
  for f in ${FILTERS//,/ }; do
    grep -qi "^#define CONFIG_${f}_FILTER 1" config_components.h || { echo "FFmpeg left out ${f}"; exit 1; }
  done
  # ametadata writes through libavformat; FFmpeg only names that library for filters that read files.
  make -s -j"${JOBS}" libavformat/libavformat.so
  make -s -j"${JOBS}" libavfilter/libavfilter.so EXTRALIBS-avfilter="-Llibavformat -lavformat -lm"
  llvm-readelf -d libavfilter/libavfilter.so | grep -q 'libavformat.so' || { echo "libavfilter.so doesn't name libavformat.so"; exit 1; }
  llvm-strip --strip-unneeded -o "${OUT}/${abi}/libavfilter.so" libavfilter/libavfilter.so
  ls -l "${OUT}/${abi}/libavfilter.so"
}

for abi in ${ABIS:-arm64-v8a armeabi-v7a}; do
  case "${abi}" in
    arm64-v8a) build "${abi}" aarch64-linux-android aarch64 armv8-a "" ;;
    armeabi-v7a) build "${abi}" armv7a-linux-androideabi arm armv7-a "-mfpu=neon -mcpu=cortex-a8" ;;
    x86_64) build "${abi}" x86_64-linux-android x86_64 generic "" --disable-x86asm ;; # emulators only
  esac
done
