#!/usr/bin/env bash
# Builds the native library of this module for the machine it runs on, into src/main/resources.
# The result is committed: a build of RESTHeart does not need a C compiler.
set -euo pipefail
cd "$(dirname "$0")"
case "$(uname -m)" in x86_64) arch=x86_64 ;; aarch64|arm64) arch=aarch64 ;; *) echo "unsupported: $(uname -m)"; exit 1 ;; esac
out=../resources/native/linux-$arch; mkdir -p "$out"; tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
flags="-O3 -fPIC -fvisibility=hidden -Illhttp"
objects=()
if [ $arch = x86_64 ]; then
  gcc $flags -DLLHTTP_SSE42_DISPATCH -c llhttp/llhttp.c -o "$tmp/llhttp.o"
  gcc $flags -msse4.2 -c llhttp/llhttp_sse42.c -o "$tmp/llhttp_sse42.o"; objects+=("$tmp/llhttp_sse42.o")
else
  gcc $flags -c llhttp/llhttp.c -o "$tmp/llhttp.o"
fi
for f in llhttp/api.c llhttp/http.c; do gcc $flags -c $f -o "$tmp/$(basename $f .c).o"; done
gcc $flags -fvisibility=default -Wall -Wextra -c rh_http1.c -o "$tmp/rh_http1.o"
gcc -shared -s -o "$out/librhhttp.so" "$tmp"/{llhttp,api,http,rh_http1}.o "${objects[@]}"
ls -la "$out"; nm -D --defined-only "$out/librhhttp.so"
