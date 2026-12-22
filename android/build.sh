#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
export PATH="$JAVA_HOME/bin:$PATH"
tools="$ANDROID_HOME/build-tools/35.0.0"
api="$ANDROID_HOME/platforms/android-35/android.jar"
mkdir -p out
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/classes" "$tmp/dex"
if [[ ! -f out/jsch.jar ]]; then
    curl -fLSs https://repo.maven.apache.org/maven2/com/github/mwiede/jsch/2.28.9/jsch-2.28.9.jar -o "$tmp/jsch.jar"
    cp "$tmp/jsch.jar" out/jsch.jar
fi
echo 'c474d2eaebc8b7d9ff019d9bec37ede5d8d9a102ceae5fcec39b79cee0402c98  out/jsch.jar' | sha256sum -c -
# Android uses the base classes in the multi-release JAR.
python3 - "$tmp/base.jar" <<'PY'
import sys, zipfile
with zipfile.ZipFile("out/jsch.jar") as src, zipfile.ZipFile(sys.argv[1], "w") as dest:
    for name in src.namelist():
        if name.startswith("com/") and name.endswith(".class"):
            dest.writestr(name, src.read(name))
PY
"$tools/aapt2" compile --dir res -o "$tmp/res.zip"
"$tools/aapt2" link -I "$api" --manifest AndroidManifest.xml -o "$tmp/base.apk" "$tmp/res.zip"
javac --release 8 -encoding UTF-8 -classpath "$api:$tmp/base.jar" -d "$tmp/classes" src/dev/plex1/sessions/*.java
jar cf "$tmp/app.jar" -C "$tmp/classes" .
"$tools/d8" --min-api 28 --release --lib "$api" --output "$tmp/dex" "$tmp/base.jar" "$tmp/app.jar"
jar uf "$tmp/base.apk" -C "$tmp/dex" classes.dex -C . NOTICE.txt
"$tools/zipalign" -f 4 "$tmp/base.apk" "$tmp/aligned.apk"
if [[ -z "${SESSIONS_KEYSTORE:-}" ]]; then
    export SESSIONS_KEYSTORE="$PWD/out/local.p12"
    if [[ ! -f "$SESSIONS_KEYSTORE" ]]; then
        umask 077
        python3 -c 'import secrets; print(secrets.token_hex(24))' > out/local.pass
        keytool -genkeypair -keystore "$SESSIONS_KEYSTORE" -storepass:file out/local.pass -alias sessions -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Sessions local build"
    fi
    export SESSIONS_STOREPASS=$(cat out/local.pass)
fi
"$tools/apksigner" sign --ks "$SESSIONS_KEYSTORE" --ks-pass env:SESSIONS_STOREPASS --out out/Sessions.apk "$tmp/aligned.apk"
"$tools/apksigner" verify --verbose out/Sessions.apk
sha256sum out/Sessions.apk
