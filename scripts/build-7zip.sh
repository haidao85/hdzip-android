#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
version="26.06"
sha256="a4e374c8f864f51df48c2cfd0e1413ec3b2ea030deae852d6a655402ebb61ac4"
url="https://github.com/ip7z/7zip/releases/download/$version/7z2606-src.tar.xz"
patch_file="$repo_root/scripts/7zip-2606-stdin-mode.patch"

mode="android"
host_dir=""
if [[ $# -gt 0 ]]; then
  if [[ "$1" == "--host" && $# -eq 2 && -n "$2" ]]; then
    mode="host"
    host_dir="$2"
  else
    echo "Usage: $0 [--host <output-dir>]" >&2
    exit 1
  fi
fi

if [[ "$mode" == "host" ]]; then
  mkdir -p "$host_dir"
  tarball="$host_dir/7z2606-src.tar.xz"
  src="$host_dir/src"
else
  mkdir -p "$repo_root/app/build" "$repo_root/app/src/main/jniLibs/arm64-v8a"
  tarball="$repo_root/app/build/7z2606-src.tar.xz"
  src="$repo_root/app/build/engine"
fi

tmp_tarball=""
cleanup() {
  if [[ -n "$tmp_tarball" && -f "$tmp_tarball" ]]; then
    rm -f "$tmp_tarball"
  fi
}
trap cleanup EXIT

if [[ ! -f "$tarball" ]]; then
  tmp_tarball="$tarball.tmp"
  curl --proto '=https' --tlsv1.2 -fsSL --retry 3 "$url" -o "$tmp_tarball"
  echo "$sha256  $tmp_tarball" | sha256sum -c -
  mv -f "$tmp_tarball" "$tarball"
  tmp_tarball=""
fi
echo "$sha256  $tarball" | sha256sum -c -

rm -rf "$src"
mkdir -p "$src"
tar xf "$tarball" -C "$src"

# Apply contextual patch while matching CRLF line endings used in upstream Update.cpp.
awk '/^(--- |\+\+\+ |@@ )/ { sub(/\r$/, ""); print; next } { sub(/\r$/, ""); printf "%s\r\n", $0 }' "$patch_file" \
  | patch -d "$src" -p1 --binary --batch --forward --fuzz=0
grep -q 'di.mode = 0100644;' "$src/CPP/7zip/UI/Common/Update.cpp"

jobs="$(nproc 2>/dev/null || echo 4)"
if [[ "$mode" == "host" ]]; then
  make -C "$src/CPP/7zip/Bundles/Alone2" -f makefile.gcc -j"$jobs" CFLAGS_WARN_WALL=-Wall
  echo "Host 7zz ready: $src/CPP/7zip/Bundles/Alone2/_o/7zz"
  exit 0
fi

cp "$src"/DOC/{License,copying,unRarLicense}.txt "$repo_root/app/src/main/assets/"
tool="${ANDROID_NDK_HOME:?}/toolchains/llvm/prebuilt/linux-x86_64/bin"
make -C "$src/CPP/7zip/Bundles/Alone2" -f makefile.gcc -j"$jobs" O=_arm64 \
  CC="$tool/aarch64-linux-android26-clang" \
  CXX="$tool/aarch64-linux-android26-clang++" \
  CFLAGS_WARN_WALL=-Wall \
  CC_SHARED="-fPIE -fstack-protector-strong -D_FORTIFY_SOURCE=2 -mbranch-protection=standard" \
  LIB2="-ldl -llog" \
  LFLAGS_NOEXECSTACK="" \
  LDFLAGS="-static-libstdc++ -pie -Wl,-z,relro,-z,now -Wl,-z,noexecstack -Wl,-z,max-page-size=16384"
cp "$src/CPP/7zip/Bundles/Alone2/_arm64/7zz" "$repo_root/app/src/main/jniLibs/arm64-v8a/lib7zz.so"
