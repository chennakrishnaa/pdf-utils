#!/usr/bin/env bash
# Builds, tests and lints the app, then checks the debug and release APKs for:
#   - no declared or requested permissions,
#   - no exported component other than MainActivity,
#   - native libs only for arm64-v8a / x86_64, with MuPDF and Tesseract present for arm64-v8a,
#   - the bundled OCR model assets/tessdata/eng.traineddata with its expected SHA-256,
#   - the Enhanced OCR models and dictionary in assets/paddle/ with their expected SHA-256s,
#     ONNX Runtime's libraries for exactly arm64-v8a and x86_64, and exactly the app's own
#     components in the merged manifest (none from ONNX Runtime),
#   - no telemetry class in any dex and no Microsoft telemetry endpoint in libonnxruntime.so.
# Before building: the pinned ONNX Runtime AAR in app/libs/ (no Maven one), and the package-name
# guards (MuPDF, Tesseract, ONNX Runtime only where allowed under app/src/main).
set -euo pipefail

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

AAPT2="$ANDROID_HOME/build-tools/36.0.0/aapt2"
APKANALYZER="$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
ALLOWED_EXPORTED="app.venkat.offkit.MainActivity"
# tessdata_fast 4.1.0 eng.traineddata (must match engine/ocr/OcrModel.kt).
OCR_MODEL_SHA256="7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2"
# PP-OCRv5 models (RapidOCR 3.10.0 ONNX, converted to ORT format for the minimal runtime) and the
# English character list, as shipped in the APK
# (must match app/src/test/resources/paddle/README.md).
PADDLE_ASSETS=(
    "assets/paddle/ch_PP-OCRv5_det_mobile.ort e69ee8240f9878f7ab8d4077c2789c90f8fb829054d27ec05251e62cbee015ba"
    "assets/paddle/en_PP-OCRv5_rec_mobile.ort 273dd7a1b7597d3ba1f90d53b3cbf39b2ec51506b2b3e0268d8e3f01b9fa157b"
    "assets/paddle/en_dict.txt e025a66d31f327ba0c232e03f407ae8d105e1e709e7ccb3f408aa778c24e70d6"
)
# Every component of the merged manifest (anything new, for example from a library AAR, fails).
EXPECTED_COMPONENTS="activity app.venkat.offkit.MainActivity
provider androidx.core.content.FileProvider
provider androidx.startup.InitializationProvider
service app.venkat.offkit.engine.remote.EngineService"

fail() {
    echo "VERIFY FAIL: $*" >&2
    exit 1
}

# Pipes into early-exit readers (RD-3). Under `set -o pipefail`, `producer | grep -q` (or `| head`)
# lets the reader exit at the first line it needs; a producer still writing then dies of SIGPIPE, the
# pipeline returns 141, and an `if` or `||` reads a hit as a miss (or a pass as a failure). So no check
# here pipes into grep -q or head: the producer's output is captured into a variable first and grep -q
# reads that as a here-string (no pipe), or the reader is one that reads all its input. Every remaining
# pipe was checked against this rule:
#   main_refs: grep -rlE | sed | LC_ALL=C sort       sed and sort read everything
#   MUPDF/TESS/PADDLE_REFS: main_refs | grep -v      grep -v reads everything
#   dexdump | sed -n                                 sed -n reads everything
#   unzip -p | sha256sum | cut                       sha256sum and cut read everything
# bad_abi_entries ENTRIES: the lib/ entries of an APK listing that lie outside arm64-v8a and x86_64.
bad_abi_entries() {
    local libs
    libs="$(grep -E '^lib/' <<<"$1" || true)"
    grep -vE '^lib/(arm64-v8a|x86_64)/' <<<"$libs" || true
}
# zip_entry_stored ZIP NAME: true if NAME is stored (not compressed) in ZIP; false if it is compressed
# or unzip cannot read it.
zip_entry_stored() {
    local info
    info="$(unzip -Zv "$1" "$2")" || return 2
    grep -qE 'compression method: +none \(stored\)' <<<"$info"
}

DEXDUMP="$ANDROID_HOME/build-tools/36.0.0/dexdump"
for tool in "$AAPT2" "$APKANALYZER" "$DEXDUMP"; do
    [[ -x "$tool" ]] || fail "required tool not found: $tool"
done
command -v strings >/dev/null || fail "strings (binutils) is required to read the native libraries"
command -v python3 >/dev/null || fail "python3 is required to parse the manifest"
command -v unzip >/dev/null || fail "unzip is required to list APK entries"

# ONNX Runtime is the minimal, telemetry-free build made from source by scripts/build-onnxruntime.sh,
# committed as app/libs/; the app must link exactly that file and no Maven ONNX Runtime AAR.
ORT_AAR="app/libs/onnxruntime-android-offkit-1.32.0.aar"
ORT_AAR_SHA256="78a97fed4227f740acb09321a78a9cbf8b8841fc361697ecca86892e9f7ccfbe"
[[ -f "$ROOT/$ORT_AAR" ]] || fail "$ORT_AAR is missing"
got_aar_sha="$(sha256sum "$ROOT/$ORT_AAR" | cut -d' ' -f1)"
[[ "$got_aar_sha" == "$ORT_AAR_SHA256" ]] || fail "$ORT_AAR has SHA-256 $got_aar_sha, expected $ORT_AAR_SHA256"
if grep -nE 'com\.microsoft\.onnxruntime:onnxruntime-android|name = "onnxruntime-android"|libs\.onnxruntime\.android' "$ROOT/gradle/libs.versions.toml" "$ROOT/app/build.gradle.kts" "$ROOT/build.gradle.kts" "$ROOT/settings.gradle.kts"; then
    fail "a Maven ONNX Runtime Android AAR is referenced (use $ORT_AAR)"
fi
echo "==> ONNX Runtime AAR is $ORT_AAR, SHA-256 $ORT_AAR_SHA256"

# Native libraries load only in the :engine process. The guards below search every file under
# app/src/main except the licence/privacy texts in assets/, for the package name anywhere in a line
# (import, fully qualified use, string, comment), not only on import lines.
# main_refs PATTERN: files under app/src/main (relative to the repo) naming PATTERN.
main_refs() {
    grep -rlE "$1" "$ROOT/app/src/main" --exclude-dir=assets | sed "s|^$ROOT/||" | LC_ALL=C sort || true
}

# MuPDF: no file outside engine/ may name it.
MUPDF_REFS="$(main_refs 'com\.artifex\.mupdf' | grep -v '^app/src/main/java/app/venkat/offkit/engine/' || true)"
[[ -z "$MUPDF_REFS" ]] || fail "com.artifex.mupdf named outside engine/: $MUPDF_REFS"
echo "==> No com.artifex.mupdf name outside engine/"

# Tesseract / Leptonica (OCR): no file outside engine/ may name them.
TESS_REFS="$(main_refs 'com\.googlecode\.(tesseract|leptonica)' | grep -v '^app/src/main/java/app/venkat/offkit/engine/' || true)"
[[ -z "$TESS_REFS" ]] || fail "com.googlecode.tesseract / leptonica named outside engine/: $TESS_REFS"
echo "==> No com.googlecode.tesseract / com.googlecode.leptonica name outside engine/"
grep -qF "$OCR_MODEL_SHA256" "$ROOT/app/src/main/java/app/venkat/offkit/engine/ocr/OcrModel.kt" \
    || fail "OCR model hash in verify.sh and engine/ocr/OcrModel.kt differ"

# ONNX Runtime (Enhanced OCR): exactly one file, engine/ocr/paddle/OrtInference.kt, names its
# package; and nothing outside engine/ names the classes that load it.
ORT_FILE="app/src/main/java/app/venkat/offkit/engine/ocr/paddle/OrtInference.kt"
ORT_REFS="$(main_refs 'ai\.onnxruntime')"
[[ "$ORT_REFS" == "$ORT_FILE" ]] \
    || fail "ai.onnxruntime must be named only by $ORT_FILE (found: $(tr '\n' ' ' <<<"${ORT_REFS:-none}"))"
PADDLE_REFS="$(main_refs 'PaddleRecognizer|OrtPaddleModels|OrtInference|engine\.ocr\.paddle' | grep -v '^app/src/main/java/app/venkat/offkit/engine/' || true)"
[[ -z "$PADDLE_REFS" ]] || fail "the Enhanced OCR engine is named outside engine/: $PADDLE_REFS"
echo "==> ai.onnxruntime named only by $ORT_FILE; Enhanced engine classes only in engine/"
for entry in "${PADDLE_ASSETS[@]}"; do
    grep -qF "${entry#* }" "$ROOT/app/src/test/resources/paddle/README.md" \
        || fail "hash of ${entry% *} in verify.sh and app/src/test/resources/paddle/README.md differ"
done

# VERIFY_APKS_ONLY=1 skips the build and checks the APKs already in app/build/outputs (for trying a
# check quickly); it never prints VERIFY OK, because nothing was built or tested.
if [[ "${VERIFY_APKS_ONLY:-}" == 1 ]]; then
    echo "==> VERIFY_APKS_ONLY=1: build, tests and lint skipped"
else
    echo "==> ./gradlew assembleDebug assembleRelease testDebugUnitTest lintDebug"
    ./gradlew --console=plain assembleDebug assembleRelease testDebugUnitTest lintDebug \
        || fail "gradle build/test/lint failed"
fi

# Reads a manifest XML on stdin; prints one fully-qualified name per exported component.
list_exported() {
    python3 -I -c '
import sys
import xml.etree.ElementTree as ET

A = "{http://schemas.android.com/apk/res/android}"
root = ET.fromstring(sys.stdin.read())
pkg = root.get("package", "")
app = root.find("application")
if app is None:
    sys.exit(0)
for el in app:
    if el.tag not in ("activity", "activity-alias", "service", "receiver", "provider"):
        continue
    exported = el.get(A + "exported")
    if exported is None:
        # Pre-API-31 implicit export: a component with an intent filter is exported.
        exported = "true" if el.find("intent-filter") is not None else "false"
    if exported.lower() == "true":
        name = el.get(A + "name", "")
        if name.startswith("."):
            name = pkg + name
        elif "." not in name:
            name = pkg + "." + name
        print(name)
'
}

check_apk() {
    local label="$1" apk="$2"
    echo "==> Checking $label APK: $apk"
    [[ -f "$apk" ]] || fail "$label APK not found at $apk"

    # 1. Permissions.
    local perms
    perms="$("$AAPT2" dump permissions "$apk")" || fail "$label: aapt2 dump permissions failed"
    echo "--- aapt2 dump permissions ($label):"
    echo "$perms"
    if grep -qE 'uses-permission|permission:' <<<"$perms"; then
        fail "$label APK declares or requests permissions: $(grep -E 'uses-permission|permission:' <<<"$perms" | tr '\n' ' ')"
    fi

    # 2. Exported components.
    local manifest exported
    manifest="$("$APKANALYZER" manifest print "$apk")" || fail "$label: apkanalyzer manifest print failed"
    exported="$(list_exported <<<"$manifest")" || fail "$label: could not parse manifest"
    echo "--- exported components ($label):"
    echo "${exported:-<none>}"
    local comp
    while IFS= read -r comp; do
        [[ -z "$comp" ]] && continue
        [[ "$comp" == "$ALLOWED_EXPORTED" ]] || fail "$label APK has unexpected exported component: $comp"
    done <<<"$exported"
    grep -qxF "$ALLOWED_EXPORTED" <<<"$exported" || fail "$label APK: $ALLOWED_EXPORTED is not exported"

    # 2b. The PDF engine service runs in its own unexported :engine process (PI1/PI2).
    local engine_service
    engine_service="$(python3 -I -c '
import sys
import xml.etree.ElementTree as ET
A = "{http://schemas.android.com/apk/res/android}"
app = ET.fromstring(sys.stdin.read()).find("application")
for el in (app if app is not None else []):
    if el.tag == "service" and el.get(A + "name", "").endswith("engine.remote.EngineService"):
        print(el.get(A + "process", ""), el.get(A + "exported", ""))
' <<<"$manifest")" || fail "$label: could not parse manifest for EngineService"
    echo "--- EngineService process/exported ($label): ${engine_service:-<missing>}"
    [[ "$engine_service" == ":engine false" ]] \
        || fail "$label APK: EngineService must be declared with process=\":engine\" exported=\"false\" (got '${engine_service:-missing}')"

    # 2c. Exactly the expected components (a library AAR can merge in providers or receivers;
    # ONNX Runtime's telemetry provider must stay removed).
    local components
    components="$(python3 -I -c '
import sys
import xml.etree.ElementTree as ET
A = "{http://schemas.android.com/apk/res/android}"
app = ET.fromstring(sys.stdin.read()).find("application")
for el in sorted((app if app is not None else []), key=lambda e: (e.tag, e.get(A + "name", ""))):
    if el.tag in ("activity", "activity-alias", "service", "receiver", "provider"):
        print(el.tag, el.get(A + "name", ""))
' <<<"$manifest")" || fail "$label: could not parse manifest components"
    echo "--- components ($label):"
    echo "$components"
    [[ "$components" == "$EXPECTED_COMPONENTS" ]] \
        || fail "$label APK components differ from the expected list: $(tr '\n' ';' <<<"$components")"

    # 3. Native ABIs.
    local entries
    entries="$(unzip -Z1 "$apk")" || fail "$label: cannot list APK entries"
    if grep -qE '^lib/(armeabi-v7a|x86)/' <<<"$entries"; then
        fail "$label APK contains disallowed ABI entries: $(grep -E '^lib/(armeabi-v7a|x86)/' <<<"$entries" | tr '\n' ' ')"
    fi
    local bad_abi
    bad_abi="$(bad_abi_entries "$entries")"
    [[ -z "$bad_abi" ]] || fail "$label APK contains native libs outside arm64-v8a / x86_64: $(tr '\n' ' ' <<<"$bad_abi")"
    grep -qxF 'lib/arm64-v8a/libmupdf_java.so' <<<"$entries" \
        || fail "$label APK lacks lib/arm64-v8a/libmupdf_java.so"
    grep -qxF 'lib/arm64-v8a/libtesseract.so' <<<"$entries" \
        || fail "$label APK lacks lib/arm64-v8a/libtesseract.so"

    local abi lib
    for abi in arm64-v8a x86_64; do
        for lib in libonnxruntime.so libonnxruntime4j_jni.so; do
            grep -qxF "lib/$abi/$lib" <<<"$entries" || fail "$label APK lacks lib/$abi/$lib"
        done
    done
    [[ "$(grep -cE '^lib/[^/]+/libonnxruntime(4j_jni)?\.so$' <<<"$entries")" == 4 ]] \
        || fail "$label APK: ONNX Runtime libraries for other ABIs: $(grep -E 'libonnxruntime' <<<"$entries" | tr '\n' ' ')"

    # 3b. No telemetry code (PD-1): no class in any dex whose name contains "telemetry" (any case),
    # and ONNX Runtime's native libraries hold no Microsoft telemetry endpoint.
    local tmp dex classes ort_classes tele
    tmp="$(mktemp -d)"
    unzip -q -o "$apk" 'classes*.dex' -d "$tmp" || { rm -rf "$tmp"; fail "$label: cannot extract dex files"; }
    classes=""
    for dex in "$tmp"/classes*.dex; do
        classes+="$("$DEXDUMP" "$dex" | sed -n "s/^  Class descriptor  : 'L\(.*\);'$/\1/p")"$'\n' \
            || { rm -rf "$tmp"; fail "$label: dexdump failed on $(basename "$dex")"; }
    done
    ort_classes="$(grep -c '^ai/onnxruntime/' <<<"$classes" || true)"
    echo "--- dex ($label): $(grep -c . <<<"$classes") classes, $ort_classes in ai/onnxruntime/"
    [[ "$ort_classes" -gt 0 ]] || { rm -rf "$tmp"; fail "$label: no ai/onnxruntime class found in the dex (is the check reading the right files?)"; }
    tele="$(grep -iE 'telemetry|TelemetryInitializer' <<<"$classes" || true)"
    [[ -z "$tele" ]] || { rm -rf "$tmp"; fail "$label APK has telemetry classes: $(tr '\n' ' ' <<<"$tele")"; }
    for abi in arm64-v8a x86_64; do
        unzip -p "$apk" "lib/$abi/libonnxruntime.so" >"$tmp/libonnxruntime.so" \
            || { rm -rf "$tmp"; fail "$label: cannot read lib/$abi/libonnxruntime.so"; }
        # grep -c, not -q: with pipefail, -q's early exit kills strings (SIGPIPE) and a match
        # would read as "no match".
        if [[ "$(strings -a "$tmp/libonnxruntime.so" | grep -ciE 'events\.data\.microsoft\.com|OneCollector' || true)" != 0 ]]; then
            rm -rf "$tmp"; fail "$label APK: lib/$abi/libonnxruntime.so contains a Microsoft telemetry endpoint"
        fi
    done
    rm -rf "$tmp"
    echo "--- no telemetry class in the dex, no telemetry endpoint in libonnxruntime.so ($label)"

    # 4. The OCR model.
    local model_sha
    model_sha="$(unzip -p "$apk" assets/tessdata/eng.traineddata | sha256sum | cut -d' ' -f1)" \
        || fail "$label: cannot read assets/tessdata/eng.traineddata"
    echo "--- assets/tessdata/eng.traineddata SHA-256 ($label): $model_sha"
    [[ "$model_sha" == "$OCR_MODEL_SHA256" ]] \
        || fail "$label APK: assets/tessdata/eng.traineddata has SHA-256 $model_sha, expected $OCR_MODEL_SHA256"
    local entry name want got
    for entry in "${PADDLE_ASSETS[@]}"; do
        name="${entry% *}"; want="${entry#* }"
        got="$(unzip -p "$apk" "$name" | sha256sum | cut -d' ' -f1)" || fail "$label: cannot read $name"
        echo "--- $name SHA-256 ($label): $got"
        [[ "$got" == "$want" ]] || fail "$label APK: $name has SHA-256 $got, expected $want"
    done
    # The models are memory-mapped from the APK (AssetManager.openFd): they must be stored.
    for name in assets/paddle/ch_PP-OCRv5_det_mobile.ort assets/paddle/en_PP-OCRv5_rec_mobile.ort; do
        zip_entry_stored "$apk" "$name" || fail "$label APK: $name is compressed (needs noCompress) or unreadable"
    done
    echo "--- native libs ($label):"
    grep '^lib/' <<<"$entries" || true
}

check_apk debug "$ROOT/app/build/outputs/apk/debug/app-debug.apk"
# The release APK is app-release-unsigned.apk without a signing key and app-release.apk with one
# (see RELEASING.md); take the name of the one just built from AGP's output metadata.
RELEASE_DIR="$ROOT/app/build/outputs/apk/release"
RELEASE_APK_NAME="$(python3 -I -c '
import json, sys
print(json.load(open(sys.argv[1]))["elements"][0]["outputFile"])
' "$RELEASE_DIR/output-metadata.json")" || fail "cannot read $RELEASE_DIR/output-metadata.json"
check_apk release "$RELEASE_DIR/$RELEASE_APK_NAME"

if [[ "${VERIFY_APKS_ONLY:-}" == 1 ]]; then
    echo "APK CHECKS OK (VERIFY_APKS_ONLY=1: not a full verify)"
    exit 0
fi
echo "VERIFY OK"
