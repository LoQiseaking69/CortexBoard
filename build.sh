#!/usr/bin/env bash
# CortexBoard local build for macOS and Linux (no GitHub Actions needed).
#
#   1. Finds a JDK 17+ (or downloads a portable Temurin 17 into .tools/).
#   2. Finds the Android SDK (or downloads Google's command-line tools).
#   3. Installs Android 36, build-tools 36.0.0, NDK 29.0.13113456 and CMake 3.31.6.
#   4. Fetches llama.cpp at the pinned tag into third_party/llama.cpp.
#   5. Optionally downloads and checks a GGUF model to bake into the APK.
#   6. Runs the unit tests, builds the release APK and copies it to dist/.
#
# Usage: ./build.sh [--accept-licenses] [--check] [--bundle-model] [--model-url URL] [--model-name NAME]
#                   [--install] [--clean] [--skip-tests]
#   --accept-licenses  accept the Android SDK licenses (needed once per computer)
#   --check            only report what is installed and what a build would download
#   --bundle-model     bake a GGUF into the APK (default: lite APK, the app downloads or imports one)
#   --model-url URL    GGUF to bake in (default: Qwen3-0.6B Q8_0 from Hugging Face)
#   --model-name NAME  display name for the bundled model (default: Qwen3-0.6B-Q8_0)
#   --install          install the APK on a USB-connected phone with adb
#   --clean            run gradle clean first
#   --skip-tests       skip the unit tests
#
# Signing: set CB_KEYSTORE_PATH, CB_KEYSTORE_PASSWORD, CB_KEY_ALIAS and CB_KEY_PASSWORD to sign
# with your release key. Without them the release APK is signed with the local debug key.
# Environment overrides: ANDROID_HOME (SDK location), JAVA_HOME (JDK location).

set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

PLATFORM="android-36"
BUILD_TOOLS="36.0.0"
NDK_VERSION="29.0.13113456"
CMAKE_VERSION="3.31.6"
CMDLINE_TOOLS_BUILD="13114758"
JDK_MAJOR=17
LLAMA_TAG="$(sed -n 's/^val llamaTag = "\(.*\)"/\1/p' app/build.gradle.kts | head -n1)"
LLAMA_TAG="${LLAMA_TAG:-b11549}"
MODEL_URL="https://huggingface.co/Qwen/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q8_0.gguf"
MODEL_NAME="Qwen3-0.6B-Q8_0"
ASSET="app/src/main/assets/models/model.gguf"

NEED_GB=15
CHECK=0; ACCEPT_LICENSES=0; BUNDLE=0; INSTALL=0; CLEAN=0; SKIP_TESTS=0
while (( $# )); do
  case "$1" in
    --accept-licenses) ACCEPT_LICENSES=1 ;;
    --check) CHECK=1 ;;
    --bundle-model) BUNDLE=1 ;;
    --model-url) shift; MODEL_URL="${1:?--model-url needs a value}"; BUNDLE=1 ;;
    --model-name) shift; MODEL_NAME="${1:?--model-name needs a value}" ;;
    --install) INSTALL=1 ;;
    --clean) CLEAN=1 ;;
    --skip-tests) SKIP_TESTS=1 ;;
    -h|--help) sed -n '2,26p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
  shift
done

log()  { printf '\033[1;36m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33mWARN:\033[0m %s\n' "$*" >&2; }
fail() { printf '\033[1;31mERROR:\033[0m %s\n' "$*" >&2; exit 1; }
need() { command -v "$1" >/dev/null 2>&1 || fail "'$1' is required but not installed."; }

need curl
need unzip
command -v git >/dev/null 2>&1 || log "git not found: llama.cpp will be downloaded as an archive instead"

case "$(uname -s)" in
  Linux)  OS=linux; SDK_OS=linux ;;
  Darwin) OS=mac;   SDK_OS=mac ;;
  *) fail "Unsupported OS $(uname -s). On Windows use build.cmd." ;;
esac
case "$(uname -m)" in
  x86_64|amd64) ARCH=x64 ;;
  arm64|aarch64) ARCH=aarch64 ;;
  *) fail "Unsupported CPU $(uname -m)." ;;
esac
# NDK 29 has no Linux arm64 host tools; stop before downloading about 1 GB that can't run here.
[[ "$OS" == linux && "$ARCH" == aarch64 ]] && fail "NDK $NDK_VERSION has no Linux arm64 host tools. Build on an x86_64 Linux machine, a Mac or Windows."

# ---- 0. Preflight --------------------------------------------------------------
free_gb="$(df -Pk "$ROOT" 2>/dev/null | awk 'NR==2 {print int($4/1048576)}')"
if [[ -n "$free_gb" ]]; then
  (( free_gb >= NEED_GB )) || fail "Only $free_gb GB free here. This build needs about $NEED_GB GB (SDK, NDK, Gradle caches and output)."
  log "$free_gb GB free"
fi

# ---- 1. JDK -----------------------------------------------------------------
java_major() {
  "$1" -version 2>&1 | awk -F'"' '/version/ {print $2; exit}' | awk -F. '{ if ($1 == "1") print $2; else print $1 }'
}

find_jdk() {
  local candidates=()
  [[ -n "${JAVA_HOME:-}" ]] && candidates+=("$JAVA_HOME")
  candidates+=("$ROOT/.tools/jdk")
  if command -v java >/dev/null 2>&1; then
    candidates+=("$(cd "$(dirname "$(readlink -f "$(command -v java)" 2>/dev/null || command -v java)")/.." && pwd)")
  fi
  if [[ "$OS" == mac ]] && [[ -x /usr/libexec/java_home ]]; then
    candidates+=("$(/usr/libexec/java_home -v "$JDK_MAJOR+" 2>/dev/null || true)")
  fi
  for home in "${candidates[@]}"; do
    [[ -n "$home" && -x "$home/bin/java" ]] || continue
    local v; v="$(java_major "$home/bin/java")"
    # app/build.gradle.kts sets jvmToolchain(17), so exactly JDK 17 is needed.
    if [[ -n "$v" && "$v" -eq "$JDK_MAJOR" ]]; then echo "$home"; return 0; fi
  done
  return 1
}

if JDK_HOME="$(find_jdk)"; then
  log "Using JDK at $JDK_HOME"
elif (( CHECK )); then
  log "No JDK $JDK_MAJOR found (this project needs exactly 17); a build would download a portable Temurin $JDK_MAJOR into .tools/jdk"
  JDK_HOME=""
else
  log "No JDK $JDK_MAJOR found (this project needs exactly 17). Downloading portable Temurin $JDK_MAJOR into .tools/jdk"
  mkdir -p "$ROOT/.tools"
  tmp="$(mktemp -d)"
  curl -fL --retry 3 -o "$tmp/jdk.tar.gz" \
    "https://api.adoptium.net/v3/binary/latest/$JDK_MAJOR/ga/$OS/$ARCH/jdk/hotspot/normal/eclipse"
  mkdir -p "$tmp/x"
  tar -xzf "$tmp/jdk.tar.gz" -C "$tmp/x"
  extracted="$(find "$tmp/x" -mindepth 1 -maxdepth 1 -type d | head -n1)"
  [[ -d "$extracted/Contents/Home" ]] && extracted="$extracted/Contents/Home"
  rm -rf "$ROOT/.tools/jdk"
  mv "$extracted" "$ROOT/.tools/jdk"
  rm -rf "$tmp"
  JDK_HOME="$ROOT/.tools/jdk"
fi
if [[ -n "$JDK_HOME" ]]; then
  export JAVA_HOME="$JDK_HOME"
  export PATH="$JAVA_HOME/bin:$PATH"
fi

# ---- 2. Android SDK ----------------------------------------------------------
sdk_from_local_props() {
  [[ -f local.properties ]] && sed -n 's/^sdk\.dir=//p' local.properties | head -n1 | sed 's/\\:/:/g; s/\\\\/\//g'
}

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$(sdk_from_local_props || true)}}"
if [[ -z "$SDK" ]]; then
  if [[ "$OS" == mac ]]; then SDK="$HOME/Library/Android/sdk"; else SDK="$HOME/Android/Sdk"; fi
fi
mkdir -p "$SDK"
SDK="$(cd "$SDK" && pwd)"
export ANDROID_HOME="$SDK"
log "Using Android SDK at $SDK"

SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
if [[ ! -x "$SDKMANAGER" ]] && (( CHECK )); then
  log "Android command-line tools not installed; a build would download them from Google"
elif [[ ! -x "$SDKMANAGER" ]]; then
  log "Android command-line tools not found. Downloading them from Google"
  tmp="$(mktemp -d)"
  curl -fL --retry 3 -o "$tmp/clt.zip" \
    "https://dl.google.com/android/repository/commandlinetools-$SDK_OS-${CMDLINE_TOOLS_BUILD}_latest.zip"
  unzip -q "$tmp/clt.zip" -d "$tmp/x"
  mkdir -p "$SDK/cmdline-tools"
  rm -rf "$SDK/cmdline-tools/latest"
  mv "$tmp/x/cmdline-tools" "$SDK/cmdline-tools/latest"
  rm -rf "$tmp"
fi

# ---- 3. SDK packages ---------------------------------------------------------
missing=()
[[ -d "$SDK/platform-tools" ]]             || missing+=("platform-tools")
[[ -d "$SDK/platforms/$PLATFORM" ]]        || missing+=("platforms;$PLATFORM")
[[ -d "$SDK/build-tools/$BUILD_TOOLS" ]]   || missing+=("build-tools;$BUILD_TOOLS")
[[ -d "$SDK/ndk/$NDK_VERSION" ]]           || missing+=("ndk;$NDK_VERSION")
[[ -d "$SDK/cmake/$CMAKE_VERSION" ]]       || missing+=("cmake;$CMAKE_VERSION")
if (( CHECK )); then
  [[ -f "$SDK/licenses/android-sdk-license" ]] && log "SDK licenses accepted" || log "SDK licenses not accepted yet (use --accept-licenses)"
  (( ${#missing[@]} )) && log "SDK packages a build would install: ${missing[*]}" || log "SDK packages installed"
  [[ -f third_party/llama.cpp/CMakeLists.txt ]] && log "llama.cpp present" || log "llama.cpp $LLAMA_TAG would be fetched"
  log "Check finished. Nothing was downloaded or built."
  exit 0
fi
if [[ "$ACCEPT_LICENSES" == 1 ]]; then
  log "Accepting Android SDK licenses (--accept-licenses)"
  yes | "$SDKMANAGER" --sdk_root="$SDK" --licenses >/dev/null || true
elif [[ ! -f "$SDK/licenses/android-sdk-license" ]]; then
  fail "The Android SDK licenses haven't been accepted on this computer yet.
       Read and accept them with:  \"$SDKMANAGER\" --sdk_root=\"$SDK\" --licenses
       or run this script again with --accept-licenses to accept them all."
fi
if (( ${#missing[@]} )); then
  log "Installing SDK packages: ${missing[*]} (the NDK is about 1 GB)"
  "$SDKMANAGER" --sdk_root="$SDK" "${missing[@]}"
else
  log "SDK packages already installed"
fi

# ---- 4. llama.cpp --------------------------------------------------------------
LLAMA_DIR="third_party/llama.cpp"
have_tag=""
if [[ -f "$LLAMA_DIR/.cortex-tag" ]]; then
  have_tag="$(tr -d ' \n' < "$LLAMA_DIR/.cortex-tag")"
elif [[ -d "$LLAMA_DIR/.git" ]]; then
  have_tag="$(git -C "$LLAMA_DIR" describe --tags --exact-match 2>/dev/null || true)"
fi
if [[ "$have_tag" != "$LLAMA_TAG" ]]; then
  # A checkout this script didn't make may hold your own work: keep it beside the new one.
  if [[ -d "$LLAMA_DIR" && ! -f "$LLAMA_DIR/.cortex-tag" ]]; then
    backup="$LLAMA_DIR.backup-$(date +%Y%m%d-%H%M%S)"
    mv "$LLAMA_DIR" "$backup"
    warn "third_party/llama.cpp was not at $LLAMA_TAG. It was moved to $backup (nothing deleted)."
  fi
  rm -rf "$LLAMA_DIR.partial"
  mkdir -p third_party
  if command -v git >/dev/null 2>&1; then
    log "Fetching llama.cpp $LLAMA_TAG with git"
    git clone --depth 1 --branch "$LLAMA_TAG" https://github.com/ggml-org/llama.cpp.git "$LLAMA_DIR.partial"
  else
    log "Downloading llama.cpp $LLAMA_TAG as an archive"
    tmp="$(mktemp -d)"
    curl -fL --retry 3 -o "$tmp/llama.tar.gz" "https://github.com/ggml-org/llama.cpp/archive/refs/tags/$LLAMA_TAG.tar.gz"
    mkdir -p "$tmp/x" && tar -xzf "$tmp/llama.tar.gz" -C "$tmp/x"
    mv "$(find "$tmp/x" -mindepth 1 -maxdepth 1 -type d | head -n1)" "$LLAMA_DIR.partial"
    rm -rf "$tmp"
  fi
  [[ -f "$LLAMA_DIR.partial/CMakeLists.txt" ]] || fail "The llama.cpp download looks incomplete (no CMakeLists.txt)."
  printf '%s\n' "$LLAMA_TAG" > "$LLAMA_DIR.partial/.cortex-tag"
  rm -rf "$LLAMA_DIR"
  mv "$LLAMA_DIR.partial" "$LLAMA_DIR"
else
  log "llama.cpp $LLAMA_TAG already present"
fi

# ---- 5. Model ----------------------------------------------------------------
check_gguf() { [[ -f "$1" && "$(head -c 4 "$1")" == "GGUF" ]]; }

PARKED=""
restore_asset() { if [[ -n "$PARKED" && -f "$PARKED" ]]; then mv "$PARKED" "$ASSET"; fi; return 0; }
trap restore_asset EXIT

if (( BUNDLE )); then
  mkdir -p "$(dirname "$ASSET")"
  stamp="$ASSET.url"
  if check_gguf "$ASSET" && [[ -f "$stamp" && "$(cat "$stamp")" == "$MODEL_URL" ]]; then
    log "Model already downloaded ($(du -h "$ASSET" | cut -f1))"
  else
    log "Downloading $MODEL_NAME"
    curl -fL --retry 4 --retry-delay 10 -o "$ASSET.part" "$MODEL_URL"
    check_gguf "$ASSET.part" || { rm -f "$ASSET.part"; fail "The download is not a GGUF file. Check --model-url."; }
    mv "$ASSET.part" "$ASSET"
    printf '%s' "$MODEL_URL" > "$stamp"
  fi
  BUILD_MODEL_NAME="$MODEL_NAME"
  FLAVOR="$MODEL_NAME"
else
  # A lite APK must not pick up weights left over from an earlier bundled build.
  if [[ -f "$ASSET" ]]; then
    PARKED="$ROOT/.tools/model.gguf.parked"
    mkdir -p "$ROOT/.tools"
    mv "$ASSET" "$PARKED"
    log "Lite build: set aside the bundled model for this build"
  fi
  BUILD_MODEL_NAME="none"
  FLAVOR="lite"
fi

# Runs gradlew with all output also written to build-logs/, and points at the likely cause on failure.
run_gradle() {
  mkdir -p build-logs
  local logf="build-logs/build-$(date +%Y%m%d-%H%M%S).log"
  log "Running ./gradlew $*"
  log "Full log: $ROOT/$logf"
  set +e
  ./gradlew "$@" 2>&1 | tee "$logf"
  local rc=${PIPESTATUS[0]}
  set -e
  if (( rc != 0 )); then
    printf '\n\033[1;31m---- Most likely cause (from the log) ----\033[0m\n' >&2
    grep -E -A2 "What went wrong|error:|^e: |Could not resolve|CMake Error|SDK location not found" "$logf" | grep -v -- "^--$" | head -20 >&2 || true
    fail "The Gradle build failed (exit code $rc). The full log is $ROOT/$logf"
  fi
}

sha_of() { if command -v sha256sum >/dev/null; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi; }

# ---- 6. Build ----------------------------------------------------------------
printf 'sdk.dir=%s\n' "$SDK" > local.properties
chmod +x ./gradlew

VERSION="$(tr -d ' \n' < VERSION)"
tasks=()
(( CLEAN )) && tasks+=(clean)
(( SKIP_TESTS )) || tasks+=(testReleaseUnitTest)
tasks+=(assembleRelease)
run_gradle "${tasks[@]}" --console=plain \
  -PmodelName="$BUILD_MODEL_NAME" -PmodelUrl="$MODEL_URL" \
  -PversionName="$VERSION-local" -PversionCode="$(date +%s | cut -c1-9)"

APK="app/build/outputs/apk/release/app-release.apk"
[[ -f "$APK" ]] || fail "Build finished but $APK was not found."
mkdir -p dist
OUT="dist/CortexBoard-$VERSION-local-$FLAVOR.apk"
cp "$APK" "$OUT"
HASH="$(sha_of "$OUT")"
printf '%s  %s\n' "$HASH" "$(basename "$OUT")" > "$OUT.sha256"
log "APK ready: $ROOT/$OUT ($(du -h "$OUT" | cut -f1))"
log "SHA-256 $HASH"
[[ -z "${CB_KEYSTORE_PATH:-}" ]] && warn "Signed with the local debug key. Set CB_KEYSTORE_* to sign with your release key."

if (( INSTALL )); then
  ADB="$SDK/platform-tools/adb"
  "$ADB" get-state >/dev/null 2>&1 || fail "No device found by adb. Connect a phone with USB debugging on."
  log "Installing on device"
  "$ADB" install -r "$OUT"
fi
