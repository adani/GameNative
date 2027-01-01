#!/usr/bin/env bash
# Bounded Gradle stages for the legacy flavor so cold cloud VMs stay well under
# 10-minute command timeouts and never need manual init scripts for Maven mirrors.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
APK_PATH="$REPO_ROOT/app/build/outputs/apk/legacy/debug/app-legacy-debug.apk"

usage() {
    cat <<'EOF'
Usage: tools/gradle-legacy.sh <stage> [gradle-args...]

Run stages as separate commands on a cold VM so each stays under 10 minutes:
  prepare  Init submodules, ensure local.properties, download deps, run KSP
  compile  Compile legacy debug app and unit test Kotlin/Java classes
  test     Run :app:testLegacyDebugUnitTest (forwards extra args like --tests)
  native   Build CMake/NDK native libraries (:app:externalNativeBuildLegacyDebug)
  apk      Assemble :app:assembleLegacyDebug and print aapt2 badging
EOF
}

ensure_prereqs() {
    local missing_sub=0
    for sub in iq80-leveldb/upstream snappy-java/upstream; do
        if [ ! -e "$REPO_ROOT/$sub/.git" ]; then
            missing_sub=1
        fi
    done
    if [ "$missing_sub" -eq 1 ]; then
        echo "Initializing iq80-leveldb and snappy-java submodules..."
        git -C "$REPO_ROOT" submodule update --init --recursive iq80-leveldb/upstream snappy-java/upstream
    fi

    if [ ! -f "$REPO_ROOT/local.properties" ]; then
        local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
        if [ -n "$sdk" ]; then
            printf 'sdk.dir=%s\n' "$sdk" >"$REPO_ROOT/local.properties"
        else
            : >"$REPO_ROOT/local.properties"
        fi
        echo "Created gitignored $REPO_ROOT/local.properties"
    fi
}

kotlin_daemon_args() {
    local has_override=0
    for arg in "$@"; do
        case "$arg" in
            *kotlin.daemon.jvmargs*) has_override=1 ;;
        esac
    done
    [ "$has_override" -eq 0 ] || return 0

    local java_ver mem_kb
    java_ver="$(java -version 2>&1 | sed -n 's/.*version "\([0-9][0-9]*\).*/\1/p' | head -n 1 || true)"
    mem_kb="$(awk '/MemTotal:/ {print $2}' /proc/meminfo 2>/dev/null || echo 0)"
    if [ -n "$java_ver" ] && [ "$java_ver" -ge 21 ] 2>/dev/null && [ "$mem_kb" -ge 12000000 ] 2>/dev/null; then
        printf '%s\n' "-Dkotlin.daemon.jvmargs=-Xmx6g" "-Pkotlin.daemon.jvmargs=-Xmx6g"
    fi
}

run_gradle() {
    ensure_prereqs
    local extra=()
    while IFS= read -r line; do
        [ -n "$line" ] && extra+=("$line")
    done < <(kotlin_daemon_args "$@")
    (cd "$REPO_ROOT" && ./gradlew "${extra[@]}" "$@")
}

find_aapt2() {
    if command -v aapt2 >/dev/null 2>&1; then
        command -v aapt2
        return 0
    fi
    local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    if [ -n "$sdk" ] && [ -d "$sdk/build-tools" ]; then
        find "$sdk/build-tools" -maxdepth 2 -name aapt2 -type f 2>/dev/null | sort -V | tail -n 1
        return 0
    fi
    return 1
}

stage="${1:-help}"
if [ $# -gt 0 ]; then
    shift
fi

case "$stage" in
    prepare)
        run_gradle :app:kspLegacyDebugKotlin "$@"
        ;;
    compile)
        run_gradle :app:compileLegacyDebugKotlin :app:compileLegacyDebugJavaWithJavac :app:compileLegacyDebugUnitTestKotlin :app:compileLegacyDebugUnitTestJavaWithJavac "$@"
        ;;
    test)
        run_gradle :app:testLegacyDebugUnitTest "$@"
        ;;
    native)
        run_gradle :app:externalNativeBuildLegacyDebug "$@"
        ;;
    apk)
        run_gradle :app:assembleLegacyDebug "$@"
        if [ -f "$APK_PATH" ]; then
            aapt2_bin="$(find_aapt2 || true)"
            if [ -n "$aapt2_bin" ]; then
                "$aapt2_bin" dump badging "$APK_PATH" | grep -E '^(package:|minSdkVersion:|targetSdkVersion:|native-code:)' || true
            fi
        fi
        ;;
    help|-h|--help)
        usage
        ;;
    *)
        echo "error: unknown stage '$stage'" >&2
        usage >&2
        exit 2
        ;;
esac
