#!/bin/bash
# The Android player library (dev.jdtech.mpv) can read every container but write none, and lining up subtitles
# needs the player to write out what it has already loaded (mpv's dump-cache, see SubtitleSync.kt).
# This builds the same FFmpeg release with the same options plus the Matroska writer, and keeps only
# libavformat.so, which takes the place of the library's own copy.
# Requires an Android NDK (ANDROID_NDK_HOME), meson and ninja.
set -euo pipefail

# The versions inside dev.jdtech.mpv:libmpv 1.0.0 (its buildscripts/include/depinfo.sh): change them together.
FFMPEG=n8.1
MBEDTLS=v3.6.6
LIBXML2=v2.15.2
API=26

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${ROOT}/.build/libavformat-android"
OUT="${ROOT}/android/app/libs/libavformat"
BIN="$(echo "${ANDROID_NDK_HOME}"/toolchains/llvm/prebuilt/*/bin)"
export PATH="${BIN}:${PATH}"
JOBS="$(nproc 2>/dev/null || sysctl -n hw.ncpu)"

rm -rf "${WORK}"
mkdir -p "${WORK}" "${OUT}"
cd "${WORK}"
git clone -q --depth 1 --branch "${FFMPEG}" https://github.com/FFmpeg/FFmpeg.git ffmpeg
git clone -q --depth 1 --branch "${MBEDTLS}" --recurse-submodules --shallow-submodules https://github.com/Mbed-TLS/mbedtls.git mbedtls
git clone -q --depth 1 --branch "${LIBXML2}" https://github.com/GNOME/libxml2.git libxml2

build() { # ABI, clang triple, FFmpeg arch, cpu, extra flags
  local abi="$1" triple="$2" arch="$3" cpu="$4" flags="$5"
  local prefix="${WORK}/prefix/${abi}" cc="$2${API}-clang"
  mkdir -p "${prefix}/lib" "${WORK}/${abi}"

  cp -R mbedtls "${WORK}/${abi}/mbedtls"
  make -s -C "${WORK}/${abi}/mbedtls" -j"${JOBS}" CC="${cc}" AR=llvm-ar RANLIB=llvm-ranlib CFLAGS="-O2 -fPIC ${flags}" lib
  make -s -C "${WORK}/${abi}/mbedtls" CC="${cc}" AR=llvm-ar RANLIB=llvm-ranlib DESTDIR="${prefix}" install_lib 2>/dev/null \
    || { cp -R "${WORK}/${abi}/mbedtls/include" "${prefix}/"; cp "${WORK}/${abi}/mbedtls/library/"*.a "${prefix}/lib/"; }

  cat > "${WORK}/${abi}/cross.txt" <<CROSS
[built-in options]
buildtype = 'release'
default_library = 'static'
wrap_mode = 'nodownload'
[binaries]
c = '${cc}'
ar = 'llvm-ar'
strip = 'llvm-strip'
[host_machine]
system = 'android'
cpu_family = '${arch}'
cpu = '${arch}'
endian = 'little'
CROSS
  meson setup "${WORK}/${abi}/libxml2" libxml2 --cross-file "${WORK}/${abi}/cross.txt" --prefix "${prefix}" --libdir lib \
    -Dminimum=true -Dpush=enabled -Dreader=enabled -Dsax1=enabled -Diso8859x=enabled -Dpattern=enabled >/dev/null
  ninja -C "${WORK}/${abi}/libxml2" install >/dev/null

  mkdir -p "${WORK}/${abi}/ffmpeg"
  cd "${WORK}/${abi}/ffmpeg"
  # The library's own options, without what only the decoders use, plus the writer.
  PKG_CONFIG_LIBDIR="${prefix}/lib/pkgconfig" "${WORK}/ffmpeg/configure" \
    --target-os=android --enable-cross-compile --cross-prefix=llvm- --cc="${cc}" --arch="${arch}" --cpu="${cpu}" \
    --pkg-config=pkg-config --nm=llvm-nm \
    --extra-cflags="-I${prefix}/include ${flags}" \
    --extra-ldflags="-L${prefix}/lib -Wl,-O1,--icf=safe -Wl,-z,max-page-size=16384" \
    --enable-jni --enable-mediacodec --enable-mbedtls --enable-libxml2 --disable-vulkan \
    --disable-static --enable-shared --enable-gpl --enable-version3 \
    --disable-doc --disable-programs --disable-muxers --disable-encoders --disable-devices --disable-filters --disable-v4l2-m2m \
    --enable-muxer=matroska >/dev/null || { tail -40 ffbuild/config.log; exit 1; }
  make -s -j"${JOBS}" libavformat/libavformat.so
  mkdir -p "${OUT}/${abi}"
  llvm-strip --strip-unneeded -o "${OUT}/${abi}/libavformat.so" libavformat/libavformat.so
  ls -l "${OUT}/${abi}/libavformat.so"
  cd "${WORK}"
}

for abi in ${ABIS:-arm64-v8a armeabi-v7a}; do
  case "${abi}" in
    arm64-v8a) build "${abi}" aarch64-linux-android aarch64 armv8-a "" ;;
    armeabi-v7a) build "${abi}" armv7a-linux-androideabi arm armv7-a "-mfpu=neon -mcpu=cortex-a8" ;;
    x86_64) build "${abi}" x86_64-linux-android x86_64 generic "" ;;
  esac
done
