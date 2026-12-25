#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="${JAVA_HOME:?Set JAVA_HOME to JDK 17}/bin:$PATH"
api="${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}/platforms/android-35/android.jar"
[[ -f out/jsch.jar ]] || { echo 'Run android/build.sh first.' >&2; exit 1; }
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mvn -q -f test/pom.xml org.apache.maven.plugins:maven-dependency-plugin:3.7.1:copy-dependencies -DoutputDirectory="$tmp"
for archive in "$tmp"/*.aar; do
    unzip -p "$archive" classes.jar > "${archive%.aar}.jar"
done
mkdir "$tmp/classes"
javac --release 8 -encoding UTF-8 -cp "$api:out/jsch.jar:$tmp/*" -d "$tmp/classes" src/dev/plex1/sessions/*.java test/*.java
java -Drobolectric.usePreinstrumentedJars=false -Drobolectric.dependency.repo.url=https://repo.maven.apache.org/maven2 \
    -cp "$tmp/classes:out/jsch.jar:$tmp/*" org.junit.runner.JUnitCore dev.plex1.sessions.SessionUiTest
