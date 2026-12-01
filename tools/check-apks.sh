#!/usr/bin/env bash
set -euo pipefail
shopt -s nullglob

build_tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0"
aapt="$build_tools/aapt"
fixture_manifest=""
for flavor in baseline nativeProbe coilProbe aiRuntime aiOcr aiDetection aiEmbedding aiLabels aiCombined; do
    apks=(app/build/outputs/apk/"$flavor"/release/*.apk)
    if (( ${#apks[@]} != 1 )); then
        echo "Expected one release APK for $flavor" >&2
        exit 1
    fi
    apk=${apks[0]}
    bytes=$(wc -c < "$apk")
    filename=${apk##*/}
    [[ "$filename" == *-arm64-v8a-* && "$bytes" -lt 25000000 ]]
    permissions=$("$aapt" dump permissions "$apk")
    if grep -Fq 'android.permission.INTERNET' <<< "$permissions"; then
        echo "INTERNET permission in $filename" >&2
        exit 1
    fi
    badging=$("$aapt" dump badging "$apk")
    native=$(grep '^native-code:' <<< "$badging" || true)
    [[ -z "$native" || "$native" == "native-code: 'arm64-v8a'" || "$native" == "native-code: 'arm64-v8a' " ]]
    python3 tools/p0_apk_security.py "$aapt" "$apk"
    "$build_tools/zipalign" -c -P 16 4 "$apk"
    if [[ "$flavor" == baseline ]]; then
        python3 tools/p0_fixture_integrity.py "$apk" --baseline
        for expected in READ_EXTERNAL_STORAGE READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_VISUAL_USER_SELECTED; do
            grep -Fq "uses-permission: name='android.permission.$expected'" <<< "$permissions"
        done
        if grep -Eq 'android.permission.(MANAGE_EXTERNAL_STORAGE|ACCESS_MEDIA_LOCATION|WRITE_EXTERNAL_STORAGE)' <<< "$permissions"; then
            echo "Unexpected broad media permission in $filename" >&2
            exit 1
        fi
    elif [[ "$flavor" == nativeProbe || "$flavor" == coilProbe ]]; then
        manifest=$(python3 tools/p0_fixture_integrity.py "$apk")
        [[ -z "$fixture_manifest" || "$manifest" == "$fixture_manifest" ]]
        fixture_manifest=$manifest
        printf '%s fixture manifest SHA-256 %s\n' "$flavor" "$manifest"
    fi
    if [[ "$flavor" == ai* ]] && grep -Fq 'android.permission.READ_' <<< "$permissions"; then
        echo "Unexpected read permission in $filename" >&2
        exit 1
    fi
    python3 tools/p0_ai_packaging.py "$flavor" "$apk"
    printf '%s %s bytes SHA-256 %s\n' "$filename" "$bytes" "$(sha256sum "$apk" | cut -d ' ' -f 1)"
done
