#!/usr/bin/env bash
# Builds the app's Media3 decoder and lossless-source conversion JNI library.
# All third-party source archives are pinned by version and SHA-256.
set -euo pipefail

LIBREMPEG_URL=https://github.com/librempeg/librempeg
LIBREMPEG_COMMIT=8e8b221e207f685119fcfe276ae28c94ff6f5aa0
API=26
LAME_VERSION=3.100
OGG_VERSION=1.3.6
VORBIS_VERSION=1.3.7
OPUS_VERSION=1.5.2

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
WORK="${WORK:-$REPO/build/ffmpeg}"
NDK="${ANDROID_NDK:?ANDROID_NDK must point to an installed Android NDK}"
NDK="$(cd "$NDK" && pwd)"
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) HOST=windows-x86_64; EXE=.exe ;;
    Darwin) HOST=darwin-x86_64; EXE= ;;
    *) HOST=linux-x86_64; EXE= ;;
esac
TC="$NDK/toolchains/llvm/prebuilt/$HOST/bin"
JOBS="${JOBS:-$(nproc 2>/dev/null || echo 8)}"
DECODERS=ac4,alac,ac3,eac3,truehd,mlp,dca,flac,mp3float,aac,vorbis,opus,pcm_alaw,pcm_mulaw,pcm_u8,pcm_s16le,pcm_s24le,pcm_s32le,pcm_s64le,pcm_f32le,pcm_f64le
SOURCE_CACHE="$WORK/downloads"
mkdir -p "$SOURCE_CACHE"

fetch_source() {
    local file=$1 url=$2 sha=$3 directory=$4
    if [ ! -f "$SOURCE_CACHE/$file" ]; then
        curl --fail --location --retry 3 --output "$SOURCE_CACHE/$file" "$url"
    fi
    echo "$sha  $SOURCE_CACHE/$file" | sha256sum --check --status
    rm -rf "$WORK/$directory"
    mkdir -p "$WORK/$directory"
    tar -xf "$SOURCE_CACHE/$file" --strip-components=1 -C "$WORK/$directory"
}

fetch_source "lame-$LAME_VERSION.tar.gz" \
    "https://downloads.sourceforge.net/lame/lame-$LAME_VERSION.tar.gz" \
    ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e "lame-$LAME_VERSION"
fetch_source "libogg-$OGG_VERSION.tar.xz" \
    "https://downloads.xiph.org/releases/ogg/libogg-$OGG_VERSION.tar.xz" \
    5c8253428e181840cd20d41f3ca16557a9cc04bad4a3d04cce84808677fa1061 "libogg-$OGG_VERSION"
fetch_source "libvorbis-$VORBIS_VERSION.tar.xz" \
    "https://downloads.xiph.org/releases/vorbis/libvorbis-$VORBIS_VERSION.tar.xz" \
    b33cc4934322bcbf6efcbacf49e3ca01aadbea4114ec9589d1b1e9d20f72954b "libvorbis-$VORBIS_VERSION"
fetch_source "opus-$OPUS_VERSION.tar.gz" \
    "https://downloads.xiph.org/releases/opus/opus-$OPUS_VERSION.tar.gz" \
    65c1d2f78b9f2fb20082c38cbe47c951ad5839345876e46941612ee87f9a7ce1 "opus-$OPUS_VERSION"

SRC="$WORK/librempeg"
if [ ! -d "$SRC/.git" ]; then
    mkdir -p "$WORK"
    git -c core.autocrlf=false clone "$LIBREMPEG_URL" "$SRC"
fi
git -C "$SRC" -c core.autocrlf=false fetch --depth 1 origin "$LIBREMPEG_COMMIT" 2>/dev/null || true
git -C "$SRC" -c advice.detachedHead=false checkout -q "$LIBREMPEG_COMMIT"

build_abi() {
    local abi=$1 triple=$2 arch=$3 cpu=$4 extra=$5 extra_config=$6
    local prefix="$WORK/prefix/$abi"
    local cc="$TC/clang$EXE --target=$triple$API"
    echo "==> $abi: encoding dependencies"
    rm -rf "$prefix"
    mkdir -p "$prefix"

    build_autotools() {
        local name=$1 host=$2; shift 2
        local directory="$WORK/$name"
        cd "$directory"
        make distclean >/dev/null 2>&1 || true
        CC="$cc" CFLAGS="-fPIC -O2 $extra" \
        CPPFLAGS="-I$prefix/include" LDFLAGS="-L$prefix/lib" ./configure \
            --host="$host" --prefix="$prefix" --enable-static --disable-shared \
            --with-pic "$@" >/dev/null
        make -j"$JOBS" >/dev/null
        make install >/dev/null
    }
    build_autotools "lame-$LAME_VERSION" "$triple" --disable-frontend
    build_autotools "libogg-$OGG_VERSION" "$triple"
    build_autotools "libvorbis-$VORBIS_VERSION" "$triple" \
        --with-ogg="$prefix" --disable-oggtest
    build_autotools "opus-$OPUS_VERSION" "$triple" \
        --disable-extra-programs --disable-doc

    echo "==> $abi: librempeg"
    cd "$SRC"
    [ -f ffbuild/config.mak ] && make -s distclean >/dev/null 2>&1 || true
    PKG_CONFIG_PATH="$prefix/lib/pkgconfig" \
    PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig" \
    ./configure \
        --prefix="$prefix" \
        --enable-cross-compile --target-os=android --arch="$arch" --cpu="$cpu" \
        --host-cc="${HOST_CC:-gcc}" \
        --pkg-config-flags=--static \
        --cc="$TC/clang$EXE" --cxx="$TC/clang++$EXE" \
        --ar="$TC/llvm-ar$EXE" --nm="$TC/llvm-nm$EXE" \
        --ranlib="$TC/llvm-ranlib$EXE" --strip="$TC/llvm-strip$EXE" \
        --extra-cflags="--target=$triple$API -fPIC -O2 -I$prefix/include $extra" \
        --extra-ldflags="--target=$triple$API -L$prefix/lib" \
        --enable-gpl --enable-version3 \
        --enable-static --disable-shared --enable-pic \
        --disable-autodetect --disable-programs --disable-doc \
        --disable-avdevice --disable-swscale \
        --enable-avfilter --enable-avformat \
        --disable-network --disable-everything \
        --enable-decoder="$DECODERS" \
        --enable-encoder=aac,libmp3lame,libvorbis,libopus \
        --enable-muxer=mp3,ipod,ogg \
        --enable-demuxer=flac,wav \
        --enable-protocol=file \
        --enable-libmp3lame --enable-libvorbis --enable-libopus \
        $extra_config ${EXTRA_CONFIGURE:-} >"$prefix/librempeg-configure.log" 2>&1 || {
            echo "pkg-config diagnostics for $abi:" >&2
            find "$prefix" -type f -name '*.pc' -print >&2
            PKG_CONFIG_PATH="$prefix/lib/pkgconfig" PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig" pkg-config --modversion opus >&2 || true
            PKG_CONFIG_PATH="$prefix/lib/pkgconfig" PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig" pkg-config --cflags --libs opus >&2 || true
            PKG_CONFIG_PATH="$prefix/lib/pkgconfig" PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig" pkg-config --static --libs opus >&2 || true
            find "$SRC" -maxdepth 4 -name config.log -type f -exec sh -c 'echo "--- $1"; tail -n 100 "$1"' _ {} \; >&2
            tail -n 120 "$prefix/librempeg-configure.log" >&2
            echo "librempeg configure failed for $abi" >&2
            exit 1
        }
    make -j"$JOBS" >/dev/null
    make install >/dev/null

    local out="$REPO/app/src/main/jniLibs/$abi"
    mkdir -p "$out"
    local native_prefix="$prefix"
    command -v cygpath >/dev/null && native_prefix="$(cygpath -m "$prefix")"
    "$TC/clang++$EXE" --target="$triple$API" -shared -fPIC -O2 -fvisibility=hidden \
        -I"$native_prefix/include" "$HERE/ffmpeg_jni.cc" "$HERE/ffmpeg_transcode_jni.cc" \
        -L"$native_prefix/lib" \
        -Wl,--start-group -lavformat -lavcodec -lavfilter -lavutil \
          -lmp3lame -lvorbisenc -lvorbis -logg -lopus -Wl,--end-group -llog -lm \
        -static-libstdc++ -Wl,--no-undefined -Wl,--exclude-libs,ALL -Wl,--gc-sections \
        -Wl,-z,max-page-size=16384 -Wl,-soname,libffmpegJNI.so \
        -o "$out/libffmpegJNI.so"
    "$TC/llvm-strip$EXE" --strip-unneeded "$out/libffmpegJNI.so"
    echo "    $(wc -c < "$out/libffmpegJNI.so") bytes -> $out/libffmpegJNI.so"
}

ABIS="${ABIS:-arm64-v8a armeabi-v7a x86_64}"
for abi in $ABIS; do
    case $abi in
        arm64-v8a) build_abi arm64-v8a aarch64-linux-android aarch64 armv8-a "" "" ;;
        armeabi-v7a) build_abi armeabi-v7a armv7a-linux-androideabi arm armv7-a "-mfpu=neon -mfloat-abi=softfp" "--enable-neon" ;;
        x86_64) build_abi x86_64 x86_64-linux-android x86_64 x86-64 "" "--enable-x86asm" ;;
        *) echo "unknown ABI $abi" >&2; exit 1 ;;
    esac
done
