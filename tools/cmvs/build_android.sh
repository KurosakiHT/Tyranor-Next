#!/usr/bin/env bash
# Reproducible CMVS Android runtime build.  The fork checkout is only a sync
# source: this script copies it to a temporary directory, applies the local
# build-time patches, and never writes into the fork.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
SRC="${CMVS_SOURCE:-/Volumes/HUAWEI-M2LITE/app/cmvs-rs}"
NDK="${ANDROID_NDK_HOME:-$HOME/Library/Android/sdk/ndk/28.0.13004108}"
OUT="${CMVS_OUT:-$ROOT/engine/src/main/jniLibs/arm64-v8a}"
PROFILES="${CMVS_PROFILES_OUT:-$ROOT/app/src/main/res/values/cmvs_profiles.xml}"
export LC_ALL=C
shopt -s nullglob
PATCHES=("$ROOT"/tools/cmvs/patches/*.patch)
if (( ${#PATCHES[@]} == 0 )); then
  echo "no CMVS build patches found" >&2
  exit 1
fi
if [[ ! -d "$NDK" ]]; then
  echo "missing NDK: $NDK" >&2
  exit 1
fi

case "$(uname -s)" in
  Linux) host=linux-x86_64 ;;
  Darwin) host=darwin-x86_64 ;;
  *) echo "unsupported NDK host" >&2; exit 1 ;;
esac
STRIP="$NDK/toolchains/llvm/prebuilt/$host/bin/llvm-strip"
if [[ ! -x "$STRIP" ]]; then
  echo "missing llvm-strip: $STRIP" >&2
  exit 1
fi

# CMVS_WORK may contain unrelated files. Only populate a fresh child directory.
WORK_ROOT="${CMVS_WORK:-${TMPDIR:-/tmp}}"
WORK_ROOT="$(python3 -c 'import os, sys; print(os.path.realpath(sys.argv[1]))' "$WORK_ROOT")"
SRC="$(cd "$SRC" && pwd -P)"
if [[ "$WORK_ROOT/" == "$SRC/"* ]]; then
  echo "CMVS work directory must be outside the source tree" >&2
  exit 1
fi
mkdir -p "$WORK_ROOT"
WORK="$(mktemp -d "$WORK_ROOT/cmvs-build.XXXXXX")"
rsync -a --exclude target --exclude .git "$SRC/" "$WORK/src/"
for patch_file in "${PATCHES[@]}"; do
  if [[ ! -f "$patch_file" ]]; then
    echo "not a regular patch file: $patch_file" >&2
    exit 1
  fi
  patch --batch -d "$WORK/src" -p1 < "$patch_file"
done
export ANDROID_NDK_HOME="$NDK"
export CARGO_TARGET_DIR="$WORK/target"
(cd "$WORK/src" && cargo ndk -t arm64-v8a --platform 26 -o "$WORK/jni" build --locked --release -p cmvs-android)
"$STRIP" --strip-unneeded "$WORK/jni/arm64-v8a/libcmvs_android.so"
python3 "$ROOT/tools/cmvs/export_profiles.py" "$WORK/src" "$PROFILES"
mkdir -p "$OUT"
cp "$WORK/jni/arm64-v8a/libcmvs_android.so" "$OUT/libcmvs_android.so"
echo "built $OUT/libcmvs_android.so"
echo "work dir: $WORK"
