#!/usr/bin/env bash
# Builds the native library of this module for a platform, into src/main/resources/native/<os>-<arch>.
# usage: build.sh [arch]   arch: x86_64 or aarch64, by default that of this machine; the os is that of this machine.
# Needs a C compiler: gcc on Linux and on Windows (MinGW), clang on macOS. CC chooses another one.
# On Linux the library is linked to the C library, and loads with glibc and with musl (Alpine).
# The committed libraries come from the workflow .github/workflows/vtserver-native.yml, which builds them all
# and checks that each one loads on its platform: see vtserver/README.md. Do not commit the result of this script.
set -euo pipefail
cd "$(dirname "$0")"
case "${1:-$(uname -m)}" in x86_64|amd64) arch=x86_64 ;; aarch64|arm64) arch=aarch64 ;; *) echo "unsupported: ${1:-$(uname -m)}"; exit 1 ;; esac
case "$(uname -s)" in
  Linux) os=linux; name=librhhttp.so; cc=${CC:-gcc} ;;
  Darwin) os=mac; name=librhhttp.dylib; cc="${CC:-clang} -arch $([ $arch = aarch64 ] && echo arm64 || echo x86_64)" ;;
  MINGW*|MSYS*|CYGWIN*) os=windows; name=rhhttp.dll; cc=${CC:-gcc} ;;
  *) echo "unsupported: $(uname -s)"; exit 1 ;;
esac
out=../resources/native/$os-$arch; mkdir -p "$out"; tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
# no fortified calls: Ubuntu turns them on, and __fprintf_chk and the like are in glibc only, not in musl
flags="-O3 -fvisibility=hidden -Illhttp -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=0"; [ $os = windows ] || flags="$flags -fPIC"
objects=()
if [ $arch = x86_64 ]; then
  $cc $flags -DLLHTTP_SSE42_DISPATCH -c llhttp/llhttp.c -o "$tmp/llhttp.o"
  $cc $flags -msse4.2 -c llhttp/llhttp_sse42.c -o "$tmp/llhttp_sse42.o"; objects+=("$tmp/llhttp_sse42.o")
else
  $cc $flags -c llhttp/llhttp.c -o "$tmp/llhttp.o"
fi
for f in llhttp/api.c llhttp/http.c; do $cc $flags -c $f -o "$tmp/$(basename $f .c).o"; done
$cc $flags -Wall -Wextra -c rh_http1.c -o "$tmp/rh_http1.o"
objects+=("$tmp"/{llhttp,api,http,rh_http1}.o)
case $os in
  linux)
    $cc -shared -s -o "$out/$name" "${objects[@]}"
    if nm -D --undefined-only "$out/$name" | grep -q '_chk'; then echo "the library must not use functions that only glibc has"; nm -D --undefined-only "$out/$name"; exit 1; fi ;;
  mac) $cc -dynamiclib -o "$out/$name" "${objects[@]}" ;;
  windows) $cc -shared -o "$out/$name" "${objects[@]}" ;;
esac
ls -la "$out"
