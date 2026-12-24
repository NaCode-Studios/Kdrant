#!/usr/bin/env bash
# Runs example-android, shrunk by R8, on the connected emulator against a real Qdrant on 127.0.0.1:6333.
#
# R8 removes what it cannot see being used, and what it gets wrong shows up at run time, in a release build,
# on somebody's phone. So the release build is what runs here, and it runs against a second Qdrant as well,
# over TLS with a certificate made for the occasion, because TLS is the part of an engine that leans on the
# platform the most.
#
# Needs a running emulator and the application built:
#   ./gradlew :kdrant-core:publishJvmPublicationToBuildRepository ... (see the android job in ci.yml)
#   ./gradlew -p example-android assembleRelease
# The TLS server comes from QDRANT_BINARY when that names one, and from Docker otherwise.
set -euo pipefail

APK="example-android/build/outputs/apk/release/example-android-release.apk"
[ -f "$APK" ] || { echo "::error::no release build at $APK"; exit 1; }
ADB="${ADB:-${ANDROID_HOME:+$ANDROID_HOME/platform-tools/}adb}"
VERSION="$(sed -n 's/^qdrantVersion=//p' gradle.properties)"
TLS_PORT=6443
WORK="$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/kdrant-android.XXXXXX")"
SERVER=""

cleanup() {
  "$ADB" shell settings put system font_scale 1.0 > /dev/null 2>&1 || true
  if [ "$SERVER" = docker ]; then docker rm -f kdrant-android-tls > /dev/null 2>&1 || true
  elif [ -n "$SERVER" ]; then kill "$SERVER" 2> /dev/null || true; wait "$SERVER" 2> /dev/null || true
  fi
  rm -rf "$WORK"
}
trap cleanup EXIT

echo "== a Qdrant with a certificate no device knows =="
# 10.0.2.2 is this machine as the emulator sees it, and the name the client checks the certificate against.
openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=kdrant-android" \
  -addext "subjectAltName=IP:10.0.2.2,IP:127.0.0.1" -keyout "$WORK/key.pem" -out "$WORK/cert.pem" 2> /dev/null
chmod 644 "$WORK/key.pem"
if [ -n "${QDRANT_BINARY:-}" ]; then
  mkdir "$WORK/data"
  ( cd "$WORK/data"
    QDRANT__SERVICE__ENABLE_TLS=true QDRANT__TLS__CERT="$WORK/cert.pem" QDRANT__TLS__KEY="$WORK/key.pem" \
    QDRANT__SERVICE__HTTP_PORT=$TLS_PORT QDRANT__SERVICE__GRPC_PORT=6444 \
    exec "$QDRANT_BINARY" --disable-telemetry > "$WORK/server.log" 2>&1 ) &
  SERVER=$!
else
  chmod 755 "$WORK"
  SERVER=docker
  docker run -d --name kdrant-android-tls -p "$TLS_PORT:6333" -v "$WORK:/tls:ro" \
    -e QDRANT__SERVICE__ENABLE_TLS=true -e QDRANT__TLS__CERT=/tls/cert.pem -e QDRANT__TLS__KEY=/tls/key.pem \
    "qdrant/qdrant:v$VERSION" > /dev/null
fi
for _ in $(seq 1 60); do
  curl -fsS --cacert "$WORK/cert.pem" "https://127.0.0.1:$TLS_PORT/readyz" > /dev/null 2>&1 && break
  sleep 0.5
done
curl -fsS --cacert "$WORK/cert.pem" "https://127.0.0.1:$TLS_PORT/readyz" > /dev/null \
  || { echo "::error::the TLS Qdrant did not become ready"; exit 1; }

echo "== the release build, on Android $("$ADB" shell getprop ro.build.version.release | tr -d '\r') (API $("$ADB" shell getprop ro.build.version.sdk | tr -d '\r')) =="
CERTIFICATE="$(base64 < "$WORK/cert.pem" | tr -d '\n')"
PIN="$(openssl x509 -in "$WORK/cert.pem" -pubkey -noout | openssl pkey -pubin -outform der | openssl dgst -sha256 -binary | base64)"
"$ADB" install -r "$APK" > /dev/null
"$ADB" logcat -c
"$ADB" shell am start -W -S -n dev.kdrant.example.android/.ProbeActivity \
  --ei tlsPort "$TLS_PORT" --es certificate "$CERTIFICATE" --es pin "$PIN" > /dev/null
# Android rebuilds the screen when the font size changes. The probe has to get to its end all the same.
"$ADB" shell settings put system font_scale 1.15

for _ in $(seq 1 60); do
  RESULT="$("$ADB" logcat -d -s kdrant:V AndroidRuntime:E)"
  case "$RESULT" in *KDRANT_ANDROID=*|*"FATAL EXCEPTION"*) break ;; esac
  sleep 1
done
echo "$RESULT"
case "$RESULT" in
  *"KDRANT_ANDROID=ok tls=true"*) echo "== a shrunk Android application searched, over HTTP and over TLS ==" ;;
  *) echo "::error::the Android probe did not succeed"; exit 1 ;;
esac
echo "the whole application, Kdrant included: $(wc -c < "$APK" | tr -d ' ') bytes"
