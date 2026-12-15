#!/usr/bin/env bash
# Cross-compile the upstream Muse Gadget SDK Hey Muse wake-word runner
# (Apache-2.0, vendor/muse-gadget-sdk) + app/src/main/cpp/wake_jni.cpp
# into app/src/main/jniLibs/<abi>/libmusewake.so for every ABI.
#
# Same sources, pinned archives and flags as the SDK's own host build
# (vendor/muse-gadget-sdk/linux/wakeword/build.sh) — keep the archive
# pins below in step with that file when the submodule bumps. The only
# Android differences: NDK clang per ABI (API 24), -static-libstdc++
# (no libc++_shared dependency), 16 KB max-page-size for arm64, and the
# JNI shim instead of ww-run. Model hey_muse.pte stays embedded.
#
# Usage: ANDROID_NDK_HOME=/path/to/ndk scripts/build-wakeword-android.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="$ROOT/vendor/muse-gadget-sdk"
WW="$SDK/esp32/components/muse_wakeword"
NDK="${ANDROID_NDK_HOME:-${ANDROID_HOME:-}/ndk/27.2.12479018}"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
[[ -x "$TOOLCHAIN/clang" ]] || { echo "NDK clang not found under $TOOLCHAIN" >&2; exit 1; }

WORK="${RUNNER_TEMP:-/tmp}/muse-wakeword-android"
SRC="$WORK/src"
mkdir -p "$SRC"
REGISTRY="https://components-file.espressif.com/components"
# name|version|archive|sha256 — in step with linux/wakeword/build.sh pins.
ARCHIVES=(
  "pytorch/executorch|1.6.0-dev.20261112|pytorch__executorch-v1.6.0-dev.20261112.zip|7885747a7a47fe81b72f52b52884c122439a3304b117d0774dc05af3e03ba312"
  "espressif/esp-nn|1.5.0|espressif__esp-nn-v1.5.0.zip|50bdc2b89b54c1fae5d308a5961bb7a261453bbcc4e384ff1c696dea7514e1ce"
  "esphome/esp-micro-speech-features|1.2.3|esphome__esp-micro-speech-features-v1.2.3.zip|052a8f32e7a82f49593bfdc067638a8cee6542443726d1a7e5b01b3bd9d67eac"
)
for entry in "${ARCHIVES[@]}"; do
  IFS='|' read -r name version file sha <<<"$entry"
  archive="$WORK/$file"
  if [[ ! -f "$archive" ]]; then
    curl -fsSL --retry 3 -o "$archive.part" "$REGISTRY/$name/$version/$file"
    mv "$archive.part" "$archive"
  fi
  echo "$sha  $archive" | sha256sum --check - >/dev/null
  dir="$SRC/${name#*/}"
  mkdir -p "$dir"
  unzip -q -o "$archive" -d "$dir"
done
ET="$SRC/executorch"; NN="$SRC/esp-nn"; MF="$SRC/esp-micro-speech-features"
mapfile -t et_core < <(sed -n '/^set(ET_CORE_SRCS/,/^)/p' "$ET/et_generated.cmake" | grep -o '"src/[^"]*"' | tr -d '"')
mapfile -t et_espnn < <(sed -n '/^set(ET_ESPNN_SRCS/,/^)/p' "$ET/et_generated.cmake" | grep -o '"src/[^"]*"' | tr -d '"')
(( ${#et_core[@]} > 10 && ${#et_espnn[@]} == 3 )) || { echo "unexpected ExecuTorch source lists" >&2; exit 1; }

COMMON=(-O2 -fPIC -ffunction-sections -fdata-sections -DNDEBUG -w)
ETDEF=(-DC10_USING_CUSTOM_GENERATED_MACROS -DET_USE_BUILTIN_FUNCTION_NAME=0
       -DFLATBUFFERS_MAX_ALIGNMENT=1024 -DET_ENABLE_PROGRAM_VERIFICATION=1
       -DET_LOG_ENABLED=0 -DET_MIN_LOG_LEVEL=Error)
CXXONLY=(-std=c++17 -fno-exceptions -fno-rtti -fno-threadsafe-statics)
INC_ET=(-I"$ET/include" -I"$ET/priv_include")
INC_NN=(-I"$NN/include" -I"$NN/src/common")
INC_MF=(-I"$MF/include")

build_abi() {
  local abi="$1" target="$2"
  local cc="$TOOLCHAIN/${target}24-clang" cxx="$TOOLCHAIN/${target}24-clang++"
  local obj="$WORK/obj-$abi"
  rm -rf "$obj"; mkdir -p "$obj" "$ROOT/app/src/main/jniLibs/$abi"
  local pids=() failed=0
  compile() {
    local lang="$1" src="$2"; shift 2
    local o="$obj/$(printf '%s' "$src" | sha256sum | cut -c1-12)-$(basename "$src").o"
    # aligned_alloc shim (bionic API<28); never for the .S model embed.
    local shim=()
    [[ "$src" == *.S ]] || shim=(-include "$ROOT/app/src/main/cpp/android_aligned_alloc_shim.h")
    if [[ "$lang" == c++ ]]; then
      "$cxx" "${COMMON[@]}" "${CXXONLY[@]}" "${shim[@]}" "$@" -c "$src" -o "$o" &
    else
      "$cc" "${COMMON[@]}" -std=c11 "${shim[@]}" "$@" -c "$src" -o "$o" &
    fi
    pids+=("$!")
    if (( ${#pids[@]} >= $(nproc) )); then
      wait "${pids[0]}" || failed=1
      pids=("${pids[@]:1}")
    fi
  }
  local f
  for f in "${et_core[@]}" "${et_espnn[@]}"; do
    compile c++ "$ET/$f" -I"$WW/host" "${INC_ET[@]}" "${INC_NN[@]}" "${ETDEF[@]}"
  done
  compile c++ "$WW/host/et_pal.cpp" "${INC_ET[@]}" "${ETDEF[@]}"
  for f in "$NN"/src/*/*_ansi.c "$NN"/src/convolution/esp_nn_conv_opt.c \
           "$NN"/src/convolution/esp_nn_depthwise_conv_opt.c \
           "$NN"/src/softmax/esp_nn_softmax_opt.c "$NN"/src/common/esp_nn_multicore.c; do
    compile cc "$f" -I"$WW/host" "${INC_NN[@]}" -DCONFIG_NN_OPTIMIZED=1
  done
  for f in "$MF"/src/*.c; do compile cc "$f" "${INC_MF[@]}" -I"$MF/src"; done
  compile cc "$WW/ww_frontend.c" -I"$WW" -I"$WW/include" "${INC_MF[@]}" -ffp-contract=off
  compile cc "$WW/ww_detector.c" -I"$WW" -I"$WW/include"
  compile c++ "$WW/ww_runner_espnn.cpp" -I"$WW" -I"$WW/include" "${INC_ET[@]}" "${ETDEF[@]}"
  local pte="$WW/models/hey_muse.pte"
  sed -e "s|@HEY_MUSE_PTE_PATH@|$pte|" -e "s|@HEY_MUSE_PTE_LEN@|$(stat -c %s "$pte")|" \
      "$WW/hey_muse_pte.S.in" > "$obj/hey_muse_pte.S"
  compile cc "$obj/hey_muse_pte.S"
  compile c++ "$ROOT/app/src/main/cpp/wake_jni.cpp" -I"$WW/include"
  local pid
  for pid in "${pids[@]}"; do wait "$pid" || failed=1; done
  (( ! failed )) || { echo "compilation failed for $abi" >&2; exit 1; }
  "$cxx" -shared -o "$ROOT/app/src/main/jniLibs/$abi/libmusewake.so" "$obj"/*.o \
      -Wl,--gc-sections -Wl,-O1 -Wl,-z,defs -Wl,-z,noexecstack \
      -Wl,-z,relro,-z,now -Wl,-z,max-page-size=16384 \
      -static-libstdc++ -lm -llog
  "$TOOLCHAIN/llvm-strip" "$ROOT/app/src/main/jniLibs/$abi/libmusewake.so"
  ls -la "$ROOT/app/src/main/jniLibs/$abi/libmusewake.so"
}

build_abi armeabi-v7a armv7a-linux-androideabi
build_abi arm64-v8a aarch64-linux-android
build_abi x86 i686-linux-android
build_abi x86_64 x86_64-linux-android
echo "libmusewake.so built for all ABIs"
