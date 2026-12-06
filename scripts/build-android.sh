#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
platform="${ANDROID_PLATFORM_JAR:-$sdk/platforms/android-35/android.jar}"
tools="${ANDROID_BUILD_TOOLS:-$sdk/build-tools/35.0.0}"
build=".build/android"
keystore="${SIGNAL_KEYSTORE:-.build/signal-lab.keystore}"
alias="${SIGNAL_KEY_ALIAS:-signal-lab}"

if [[ ! -f "$platform" || ! -x "$tools/aapt2" ]]; then
    echo "Set ANDROID_HOME to an Android SDK with Platform 35 and Build-Tools 35.0.0." >&2
    exit 1
fi
mkdir -p "$build/classes" "$build/dex" "$build/assets" dist "$(dirname "$keystore")"
rm -f "$build/unsigned.apk" "$build/aligned.apk" dist/SignalLab.apk.idsig
cp -R web "$build/assets/"
cp -R licenses "$build/assets/"
mapfile -t sources < <(find core/src android/src -name '*.java' | sort)

if [[ -n "${ECJ_JAR:-}" ]]; then
    java -jar "$ECJ_JAR" -proc:none -source 8 -target 8 -classpath "$platform" -d "$build/classes" "${sources[@]}"
else
    javac -source 8 -target 8 -classpath "$platform" -d "$build/classes" "${sources[@]}"
fi

"$tools/aapt2" compile --dir android/res -o "$build/resources.zip"
"$tools/aapt2" link -I "$platform" --manifest android/AndroidManifest.xml -A "$build/assets" \
    -o "$build/unsigned.apk" "$build/resources.zip"
mapfile -t classes < <(find "$build/classes" -name '*.class' | sort)
"$tools/d8" --release --min-api 26 --lib "$platform" --output "$build/dex" "${classes[@]}"
(cd "$build/dex" && zip -q ../unsigned.apk classes.dex)
"$tools/zipalign" -f -p 4 "$build/unsigned.apk" "$build/aligned.apk"

if [[ ! -f "$keystore" ]]; then
    if [[ -n "${SIGNAL_KEYSTORE:-}" ]]; then
        echo "The configured signing key does not exist." >&2
        exit 1
    fi
    keytool -genkeypair -storetype PKCS12 -keystore "$keystore" -alias "$alias" \
        -storepass changeit -keypass changeit -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Signal Lab Local Build,O=Signal Lab,C=US"
fi
if [[ -z "${SIGNAL_KEYSTORE:-}" ]]; then
    export SIGNAL_KEY_PASSWORD=changeit
fi
: "${SIGNAL_KEY_PASSWORD:?Set SIGNAL_KEY_PASSWORD for the signing key.}"
"$tools/apksigner" sign --v4-signing-enabled false --ks "$keystore" --ks-key-alias "$alias" \
    --ks-pass env:SIGNAL_KEY_PASSWORD --out "$build/signed.apk" "$build/aligned.apk"
"$tools/apksigner" verify --verbose "$build/signed.apk"

if [[ -n "${SIGNAL_PREVIOUS_APK:-}" ]]; then
    old_certs=$("$tools/apksigner" verify --print-certs "$SIGNAL_PREVIOUS_APK")
    new_certs=$("$tools/apksigner" verify --print-certs "$build/signed.apk")
    if [[ "$old_certs" != "$new_certs" ]]; then
        echo "The APK signing certificate must match the previous APK for an in-place update." >&2
        exit 1
    fi
fi

mv -f "$build/signed.apk" dist/SignalLab.apk
echo "Built dist/SignalLab.apk"
