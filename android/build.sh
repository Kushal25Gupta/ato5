#!/bin/bash
# Standalone SDK build. A disposable local test key is never placed in the project.
set -euo pipefail
cd "$(dirname "$0")"
platform=${ANDROID_JAR:-${ANDROID_HOME:?Set ANDROID_HOME}/platforms/android-35/android.jar}
tools=${BUILD_TOOLS:-${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0}
[[ -r "$platform" && -x "$tools/aapt2" ]] || { echo 'Check SDK paths' >&2; exit 1; }
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes" "$work/gen" build
"$tools/aapt2" compile --dir src/main/res -o "$work/res.zip"
"$tools/aapt2" link -I "$platform" --manifest src/main/AndroidManifest.xml --java "$work/gen" -o "$work/base.apk" "$work/res.zip"
javac --release 8 -Xlint:-options -parameters -encoding UTF-8 -classpath "$platform" -d "$work/classes" -sourcepath "$work/gen" src/main/java/app/fivemore/alarm/*.java
jar cf "$work/program.jar" -C "$work/classes" .
dex=("$tools/d8")
if [[ -n ${D8_JAR:-} ]]; then dex=(java -cp "$D8_JAR" com.android.tools.r8.D8); fi
"${dex[@]}" --min-api 33 --lib "$platform" --output "$work" "$work/program.jar"
zip -qj "$work/base.apk" "$work/classes.dex"
"$tools/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
export ATO5_TEMP_PASS
ATO5_TEMP_PASS=$(openssl rand -hex 24)
keytool -genkeypair -alias local -storetype PKCS12 -keystore "$work/local.p12" -storepass:env ATO5_TEMP_PASS -keyalg RSA -keysize 2048 -validity 365 -dname 'CN=ato5 local test' >/dev/null
signer=(java -jar "$tools/lib/apksigner.jar")
"${signer[@]}" sign --ks "$work/local.p12" --ks-pass env:ATO5_TEMP_PASS --ks-key-alias local --out "$work/ato5-test.apk" "$work/aligned.apk"
"${signer[@]}" verify --verbose "$work/ato5-test.apk"
"$tools/zipalign" -c 4 "$work/ato5-test.apk"
cp "$work/ato5-test.apk" build/ato5-test.apk
sha256sum build/ato5-test.apk
