#!/usr/bin/env bash
set -euo pipefail
shopt -s nullglob

aapt="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0/aapt"
for flavor in baseline nativeProbe coilProbe; do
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
    printf '%s %s bytes\n' "$filename" "$bytes"
done
