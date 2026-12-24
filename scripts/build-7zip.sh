#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=26.06
src="$PWD/app/build/engine"
mkdir -p "$src" app/src/main/jniLibs/arm64-v8a
url="https://github.com/ip7z/7zip/releases/download/$version/7z2606-src.tar.xz"
if [[ ! -f "$src/source.tar.xz" ]]; then
  curl -fsSL --retry 3 "$url" -o "$src/source.tar.xz"
fi
echo "a4e374c8f864f51df48c2cfd0e1413ec3b2ea030deae852d6a655402ebb61ac4  $src/source.tar.xz" | sha256sum -c -
tar xf "$src/source.tar.xz" -C "$src"
# HDZip, 2026-12-24: a SAF document sent over stdin represents a regular
# file, not the FIFO carrying its bytes. Do not store pipe attributes.
sed -i '/di.Name = options.StdInFileName;/a\    di.mode = 0100644; // HDZip: stream an ordinary file' "$src/CPP/7zip/UI/Common/Update.cpp"
grep -q 'di.mode = 0100644' "$src/CPP/7zip/UI/Common/Update.cpp"
cp "$src"/DOC/{License,copying,unRarLicense}.txt app/src/main/assets/
tool="${ANDROID_NDK_HOME:?}/toolchains/llvm/prebuilt/linux-x86_64/bin"
make -C "$src/CPP/7zip/Bundles/Alone2" -f makefile.gcc -j4 O=_arm64 \
  CC="$tool/aarch64-linux-android26-clang" CXX="$tool/aarch64-linux-android26-clang++" \
  CFLAGS_WARN_WALL=-Wall LIB2="-ldl -llog" LDFLAGS="-static-libstdc++ -pie -Wl,-z,max-page-size=16384"
cp "$src/CPP/7zip/Bundles/Alone2/_arm64/7zz" app/src/main/jniLibs/arm64-v8a/lib7zz.so
