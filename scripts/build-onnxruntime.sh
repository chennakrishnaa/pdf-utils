#!/usr/bin/env bash
# Build a minimal, telemetry-free ONNX Runtime 1.32.0 for Android (arm64-v8a, x86_64) sized for the two
# PaddleOCR v5 models used by Offkit, plus the same configuration for linux x86_64 (host verification).
#
# Usage (from anywhere; nothing in the repository changes unless the "install" step is named):
#   scripts/build-onnxruntime.sh [WORK_DIR] [STEP ...]
#   WORK_DIR  source, venv, build trees and outputs (default: <repo>/build/onnxruntime, ignored by
#             version control); results land in WORK_DIR/out (AAR, .ort models, SHA256SUMS). WORK_DIR
#             must contain a "/" (for example ./ortwork) so it is not taken for a step name.
#   steps     src venv models android-arm64-v8a android-x86_64 aar host sums   (default: all, in order)
#             install   (never by default) copies WORK_DIR/out's AAR to app/libs/ and the two .ort
#                       models to app/src/main/assets/paddle/; then update the SHA-256 pins in
#                       scripts/verify.sh and app/src/test/resources/paddle/README.md by hand.
#             contents  (never by default) compares WORK_DIR/out's AAR with the committed one entry by
#                       entry (SHA-256 of each entry and of each class in classes.jar); see "Status".
# Takes about 30 minutes on 8 cores (each Android ABI ~8 min, the host build ~9 min; see "Status").
# Environment overrides: ORT_REMOTE (see below), MODELS_SRC (folder holding the two .onnx files; else
# downloaded from ModelScope; both ways checked against pinned SHA-256s), OPS_CONFIG (the reduced
# operator config; default scripts/onnxruntime/required_operators_and_types.config), CONFIG.
#
# The operator config decides which kernels are compiled in, so this runtime runs only these two
# models, as the .ort files the "models" step converts. A model change means: run "models", copy the
# new WORK_DIR/ortm/required_operators_and_types.config over the committed one, rebuild everything.
#
# Pinned inputs
#   ONNX Runtime commit fab30a46491a40f5e4c968b80e8a59acbbb91b53 (v1.32.0; the commit the stock Maven
#     AAR 1.32.0 reports in its "ORT Build Info" string). github.com/microsoft/onnxruntime answered 404 from
#     the build machine, so the commit is fetched by full SHA-1 from a fork in the same fork network
#     (intel/onnxruntime); the hash pins the content. Third-party deps come from cmake/deps.txt (SHA1-checked).
#   Android NDK 28.0.13004108 (r28), API level 26, Android SDK platform via sdkmanager
#   Python 3.12 venv (uv): onnxruntime==1.32.0 numpy==2.5.5 pillow==13.0.0 cmake==3.31.6 ninja==1.13.0
#     flatbuffers==25.9.23 onnx==1.23.2 protobuf==7.36.2 ml-dtypes==0.7.0
#   JDK 17 (apt openjdk-17-jdk-headless, 17.0.21.1+2-1~26.04.1 used); Gradle 8.7 via the tree's java/gradlew wrapper
#
# Status of this script (read before trusting it)
#   - The committed AAR (app/libs/, SHA-256 78a97fed...) was built on 2026-11-28 by an earlier copy of this
#     script (the R1a scratch copy, saved 25 s after that build, has the same src..aar step bodies as the
#     version first committed, apart from the work-dir and ops-config paths); it was then edited (WORK_DIR, install,
#     ops-config check), and after the review round RD (2026-11-29) again: deterministic AAR packaging,
#     JAVA_HOME no longer forced, the "contents" step, these comments. It has NOT been re-run end to end
#     since any of these edits. Checked only with bash -n and shellcheck, by running the offline
#     "contents" step, and by running the re-pack code on its own on the committed AAR (two runs gave the
#     same bytes, and the same contents as the committed AAR). The review's RD-7 fix (run it as
#     committed and diff the output against the committed AAR) is still to do, with the official-remote
#     rebuild.
#   - Times: the R1a logs give arm64-v8a ~8 min, x86_64 457 s, host 556 s, aar 49 s on 8 cores (the
#     "src", "venv" and "models" steps, which download, were not timed).
#   - Reproducibility. The committed AAR is NOT reproducible bit-for-bit: it predates the deterministic
#     packaging below, and its zip entries carry the build time (2026-11-28 18:06), so no rebuild can give
#     its pinned SHA-256. What can be reproduced is its contents. To compare a rebuild with it, run the
#     "contents" step (no network, no build): it prints the SHA-256 of every AAR entry, and of every entry
#     of the inner classes.jar, for WORK_DIR/out's AAR and the committed one, and diffs them. The four .so
#     files must then match byte for byte only if the compiler, NDK and flags are identical; that, and
#     byte-identical classes from javac/AGP, have not been tested. From now on the "aar" step re-packs the
#     AAR with sorted entries, fixed permissions and every timestamp set to SOURCE_DATE_EPOCH, so two runs
#     on the same inputs and tools should give the same AAR bytes (not tested either).
#
# How the Java telemetry classes and the manifest provider are left out (RD-7)
#   The native side: build.py --no_telemetry sets onnxruntime_USE_TELEMETRY=OFF, so no telemetry code or
#   endpoint is compiled into the .so files. The Java side is a separate switch, in the tree's
#   java/build-android.gradle (checked in the R1a source tree at fab30a46, lines 10-15, 100-102, 129-135,
#   173-175): `telemetryEnabled = System.properties['telemetryJavaSrcDir'] != null`. Only when Gradle is
#   given -DtelemetryJavaSrcDir and -DtelemetryResourceDir does it add src/main/android-telemetry/java
#   (TelemetryInitializer, ai.onnxruntime.telemetry.*) and the generated telemetry sources to the Java
#   sources, use src/main/android-telemetry/AndroidManifest.xml (the INTERNET permission and the
#   androidx.startup provider) instead of the plain src/main/AndroidManifest.xml, and add the proguard
#   rules and the androidx.annotation dependency. Upstream's
#   tools/ci_build/github/android/build_aar_package.py passes those two properties only when its build
#   parameters lack --no_telemetry (lines 71-72, 160-164, 196-199). step_aar below calls the same Gradle
#   build directly and never passes either property, so telemetryEnabled is false: that omission is the
#   whole mechanism. The R1a output confirms it (71 classes = stock 84 minus TelemetryInitializer and 12
#   ai.onnxruntime.telemetry.*; manifest only uses-sdk), and verify.sh re-checks it in every APK.
#   Open point: that this exact script text reproduces it has not been shown by a run (see Status).
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$(dirname "$HERE")
if [ $# -gt 0 ] && [[ $1 == */* ]]; then R=$1; shift; else R=$REPO/build/onnxruntime; fi
mkdir -p "$R"
R=$(cd "$R" && pwd)
ORT_COMMIT=fab30a46491a40f5e4c968b80e8a59acbbb91b53
# Official remote by default. Fallback (used on the first build machine, where the official repo answered
# HTTP 404): ORT_REMOTE=https://github.com/intel/onnxruntime.git (same fork network). Either way the
# full commit hash is fetched and compared after checkout (step_src), so a remote cannot swap the code.
# Before a release, build from the official remote on a network that reaches it.
ORT_REMOTE=${ORT_REMOTE:-https://github.com/microsoft/onnxruntime.git}
NDK_VER=28.0.13004108
API=26
CONFIG=${CONFIG:-MinSizeRel}
export ANDROID_HOME=${ANDROID_HOME:-/root/Android/Sdk}
export ANDROID_SDK_ROOT=$ANDROID_HOME
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/$NDK_VER
# JDK 17: the tree pins Android Gradle Plugin 7.4.2, whose jlink transform fails under JDK 21. A caller's
# JAVA_HOME is kept (step_aar warns if it is not a JDK 17).
export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}
SRC=$R/src/ort
VENV=$R/venv
B=$R/build
OUT=$R/out
DET_SHA=4d97c44a20d30a81aad087d6a396b08f786c4635742afc391f6621f5c6ae78ae
REC_SHA=c3461add59bb4323ecba96a492ab75e06dda42467c9e3d0c18db5d1d21924be8
DET_URL=https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv5/det/ch_PP-OCRv5_det_mobile.onnx
REC_URL=https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv5/rec/en_PP-OCRv5_rec_mobile.onnx
OPS_CONFIG=${OPS_CONFIG:-$HERE/onnxruntime/required_operators_and_types.config}
GEN_CONFIG=$R/ortm/required_operators_and_types.config
export PATH=$VENV/bin:$PATH
# Reproducibility: the "aar" step re-packs the AAR with every entry dated SOURCE_DATE_EPOCH (default
# 2025-11-13; zip cannot store dates before 1980) in sorted order; tools that honour SOURCE_DATE_EPOCH
# see it too. The committed AAR predates this (see "Status" above).
export SOURCE_DATE_EPOCH=${SOURCE_DATE_EPOCH:-1763013131}

log() { echo "[$(date +%H:%M:%S)] $*"; }

step_src() {
  log "source: $ORT_COMMIT"
  mkdir -p "$SRC"
  cd "$SRC"
  [ -d .git ] || git init -q .
  git fetch -q --depth 1 "$ORT_REMOTE" "$ORT_COMMIT"
  git checkout -q --detach FETCH_HEAD
  test "$(git rev-parse HEAD)" = "$ORT_COMMIT"
  git submodule update --init --depth 1 --recursive
  test "$(cat VERSION_NUMBER)" = "1.32.0"
}

step_venv() {
  log "venv"
  [ -x "$VENV/bin/python" ] || uv venv -q -p 3.12 "$VENV"
  uv pip install -q -p "$VENV/bin/python" onnxruntime==1.32.0 numpy==2.5.5 pillow==13.0.0 cmake==3.31.6 \
    ninja==1.13.0 flatbuffers==25.9.23 onnx==1.23.2 protobuf==7.36.2 ml-dtypes==0.7.0
  [ -x "$JAVA_HOME/bin/javac" ] || DEBIAN_FRONTEND=noninteractive apt-get install -y -q openjdk-17-jdk-headless
  yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --install "ndk;$NDK_VER" "platforms;android-34" >/dev/null
  test -d "$ANDROID_NDK_HOME"
}

step_models() {
  log "models: ORT format (Fixed, level all, target arm) + reduced-ops config with type reduction"
  mkdir -p "$R/models" "$R/ortm"
  for m in det rec; do
    if [ $m = det ]; then f=ch_PP-OCRv5_det_mobile.onnx; sha=$DET_SHA; url=$DET_URL
    else f=en_PP-OCRv5_rec_mobile.onnx; sha=$REC_SHA; url=$REC_URL; fi
    if [ ! -f "$R/models/$f" ]; then
      if [ -n "${MODELS_SRC:-}" ]; then cp "$MODELS_SRC/$f" "$R/models/$f"; else curl -fsSL -o "$R/models/$f" "$url"; fi
    fi
    echo "$sha  $R/models/$f" | sha256sum -c -
  done
  # --target_platform arm: no NCHWc (x86-only) layout ops get baked in, so one .ort pair serves both ABIs.
  (cd "$R" && "$VENV/bin/python" -I -m onnxruntime.tools.convert_onnx_models_to_ort \
     --output_dir "$R/ortm" --optimization_style Fixed --enable_type_reduction --target_platform arm "$R/models")
  sed -i '/^# - /d' "$GEN_CONFIG"   # drop absolute paths from the header
  if ! cmp -s "$GEN_CONFIG" "$OPS_CONFIG"; then
    echo "The models need a different operator set than $OPS_CONFIG:" >&2
    diff "$OPS_CONFIG" "$GEN_CONFIG" >&2 || true
    echo "Copy $GEN_CONFIG over it (and commit it) before building the runtime." >&2
    exit 1
  fi
}

common_flags() {
  echo --config "$CONFIG" --minimal_build --disable_ml_ops --disable_rtti \
    --disable_types float4 float8 optional \
    --include_ops_by_config "$OPS_CONFIG" --enable_reduced_operator_type_support \
    --no_telemetry --build_java --build_shared_lib --skip_tests --skip_submodule_sync \
    --cmake_generator Ninja --parallel 8 --compile_no_warning_as_error --allow_running_as_root \
    --cmake_extra_defines CMAKE_C_FLAGS_INIT=-ffile-prefix-map=$R=/r CMAKE_CXX_FLAGS_INIT=-ffile-prefix-map=$R=/r
}

step_android() {
  local abi=$1
  log "android $abi ($CONFIG)"
  # --enable_lto: link-time optimisation for size (Android only; the host build is for verification)
  (cd "$SRC" && "$VENV/bin/python" tools/ci_build/build.py --build_dir "$B/android-$abi" $(common_flags) \
     --enable_lto --android --android_sdk_path "$ANDROID_HOME" --android_ndk_path "$ANDROID_NDK_HOME" \
     --android_abi "$abi" --android_api $API)
}

step_aar() {
  log "aar (both ABIs, Gradle task mirroring tools/ci_build/github/android/build_aar_package.py, no telemetry)"
  local inter=$B/aar/intermediates
  rm -rf "$B/aar"
  mkdir -p "$inter/jnilibs"
  for abi in arm64-v8a x86_64; do
    mkdir -p "$inter/jnilibs/$abi"
    cp "$B/android-$abi/$CONFIG/libonnxruntime.so" "$B/android-$abi/$CONFIG/libonnxruntime4j_jni.so" "$inter/jnilibs/$abi/"
  done
  local jv
  jv=$("$JAVA_HOME/bin/java" -version 2>&1) || { echo "no java in JAVA_HOME=$JAVA_HOME" >&2; exit 1; }
  [[ $jv == *'version "17'* ]] || echo "warning: JAVA_HOME=$JAVA_HOME is not a JDK 17; AGP 7.4.2 may fail" >&2
  # No -DtelemetryJavaSrcDir / -DtelemetryResourceDir: without them build-android.gradle leaves out the
  # Java telemetry sources and uses the manifest without provider or permission (see the header, RD-7).
  local g=(./gradlew --no-daemon -b=build-android.gradle -c=settings-android.gradle
    -DjniLibsDir="$inter/jnilibs" -DbuildDir="$inter/aar" -DheadersDir="$B/android-arm64-v8a/$CONFIG/android/headers"
    -DpublishDir="$B/aar/out" -DminSdkVer="$API" -DtargetSdkVer=34 -DENABLE_TRAINING_APIS=0 -DreleaseVersionSuffix=)
  (cd "$SRC/java" && "${g[@]}" clean && "${g[@]}" build -x test && "${g[@]}" publish)
  mkdir -p "$OUT"
  local aars
  mapfile -t aars < <(find "$B/aar/out" -name '*.aar')
  [ ${#aars[@]} -eq 1 ] || { echo "expected one AAR under $B/aar/out, found ${#aars[@]}" >&2; exit 1; }
  # Deterministic re-pack (RD-6): sorted entries, fixed permissions, every date = SOURCE_DATE_EPOCH.
  "$VENV/bin/python" -I - "${aars[0]}" "$OUT/onnxruntime-android-offkit-1.32.0.aar" "$SOURCE_DATE_EPOCH" <<'PY'
import sys, time, zipfile
src, dst, epoch = sys.argv[1], sys.argv[2], max(int(sys.argv[3]), 315532800)  # zip has no date before 1980
date = time.gmtime(epoch)[:6]
with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w") as zout:
    for name in sorted(zin.namelist()):
        info = zipfile.ZipInfo(name, date_time=date)
        info.create_system = 3
        if name.endswith("/"):
            info.external_attr = (0o40755 << 16) | 0x10
            zout.writestr(info, b"")
        else:
            info.external_attr = 0o100644 << 16
            info.compress_type = zipfile.ZIP_DEFLATED
            zout.writestr(info, zin.read(name), compresslevel=9)
PY
}

# Prints the SHA-256 of every entry of AAR $1 and of every entry of its classes.jar (dates and order
# ignored), so that a rebuild's contents can be compared with the committed AAR (RD-6).
aar_contents() {
  python3 -I - "$1" <<'PY'
import hashlib, io, sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    for name in sorted(n for n in z.namelist() if not n.endswith("/")):
        data = z.read(name)
        print(hashlib.sha256(data).hexdigest(), name)
        if name == "classes.jar":
            with zipfile.ZipFile(io.BytesIO(data)) as j:
                for inner in sorted(n for n in j.namelist() if not n.endswith("/")):
                    print(hashlib.sha256(j.read(inner)).hexdigest(), "classes.jar!" + inner)
PY
}

step_contents() {
  log "contents: WORK_DIR/out AAR vs the committed app/libs AAR, per entry (no build, no network)"
  local new=$OUT/onnxruntime-android-offkit-1.32.0.aar old=$REPO/app/libs/onnxruntime-android-offkit-1.32.0.aar
  [ -f "$new" ] || { echo "no $new (run the aar step first)" >&2; exit 1; }
  if diff <(aar_contents "$old") <(aar_contents "$new"); then
    echo "same contents: every entry, and every class in classes.jar, has the same SHA-256"
  else
    echo "contents differ (lines above: < committed, > rebuilt)" >&2; exit 1
  fi
}

step_host() {
  log "host linux x86_64 ($CONFIG), same minimal config, for verification"
  # The headless JDK has no AWT; FindJNI insists on it, the JNI glue does not use it.
  (cd "$SRC" && "$VENV/bin/python" tools/ci_build/build.py --build_dir "$B/linux-x86_64" $(common_flags) \
     --cmake_extra_defines "JAVA_AWT_LIBRARY=$JAVA_HOME/lib/libjava.so" "JAVA_AWT_INCLUDE_PATH=$JAVA_HOME/include")
}

step_sums() {
  log "collect outputs"
  mkdir -p "$OUT/models" "$OUT/jni/arm64-v8a" "$OUT/jni/x86_64"
  cp "$R"/ortm/*.ort "$OUT/models/"
  cp "$OPS_CONFIG" "$OUT/"
  for abi in arm64-v8a x86_64; do
    cp "$B/android-$abi/$CONFIG/libonnxruntime.so" "$B/android-$abi/$CONFIG/libonnxruntime4j_jni.so" "$OUT/jni/$abi/"
  done
  unzip -o -q -j "$OUT/onnxruntime-android-offkit-1.32.0.aar" classes.jar -d "$OUT/"
  mv -f "$OUT/classes.jar" "$OUT/onnxruntime-android-offkit-1.32.0-classes.jar"
  # Licence texts of what is linked, if collected by hand in WORK_DIR/licences (from the tree's
  # ThirdPartyNotices.txt and cmake/deps.txt); the shipped copy is THIRD_PARTY_NOTICES.md section 6.
  if [ -d "$R/licences" ]; then rm -rf "$OUT/licences"; cp -r "$R/licences" "$OUT/licences"; fi
  (cd "$OUT" && find . -type f ! -name SHA256SUMS -printf '%P\n' | LC_ALL=C sort | xargs sha256sum > SHA256SUMS && cat SHA256SUMS)
}

step_install() {
  log "install into the repository"
  cp "$OUT/onnxruntime-android-offkit-1.32.0.aar" "$REPO/app/libs/"
  cp "$OUT"/models/*.ort "$REPO/app/src/main/assets/paddle/"
  (cd "$REPO" && sha256sum app/libs/onnxruntime-android-offkit-1.32.0.aar app/src/main/assets/paddle/*.ort)
  echo "Now update the SHA-256 pins in scripts/verify.sh and app/src/test/resources/paddle/README.md." >&2
}

STEPS=("$@")
[ ${#STEPS[@]} -gt 0 ] || STEPS=(src venv models android-arm64-v8a android-x86_64 aar host sums)
T0=$(date +%s)
for s in "${STEPS[@]}"; do
  case $s in
    src) step_src ;; venv) step_venv ;; models) step_models ;;
    android-arm64-v8a) step_android arm64-v8a ;; android-x86_64) step_android x86_64 ;;
    aar) step_aar ;; host) step_host ;; sums) step_sums ;; install) step_install ;; contents) step_contents ;;
    *) echo "unknown step $s" >&2; exit 2 ;;
  esac
done
log "done in $(( $(date +%s) - T0 )) s"
