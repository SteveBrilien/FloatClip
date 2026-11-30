#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
out="$root/linux/build"
# build.sh may be invoked directly and again by install-user.sh/task runners.
# Serialize the output tree so jlink never sees another build's runtime directory.
lock=${XDG_RUNTIME_DIR:-/tmp}/floatclip-linux-build.lock
exec 9>"$lock"
flock 9
if [[ -z ${JAVA_HOME:-} && -x "$root/../../.toolchains/jdk17/bin/java" ]]; then JAVA_HOME=$(realpath "$root/../../.toolchains/jdk17"); fi
rm -rf "$out"; mkdir -p "$out/classes" "$out/dist"
javac=${JAVA_HOME:+$JAVA_HOME/bin/}javac
jar=${JAVA_HOME:+$JAVA_HOME/bin/}jar
jlink=${JAVA_HOME:+$JAVA_HOME/bin/}jlink
"$javac" -d "$out/classes" "$root"/share-core/src/main/java/com/floatclip/share/*.java "$root"/linux/src/main/java/com/floatclip/linux/*.java
"$jar" --create --date=2020-01-01T00:00:00Z --file "$out/dist/floatclip-linux.jar" --main-class com.floatclip.linux.Main -C "$out/classes" .
rm -rf "$out/runtime"
"$jlink" --add-modules java.base,java.desktop,jdk.crypto.ec --strip-debug --no-header-files --no-man-pages --compress=2 --output "$out/runtime"
sha256sum "$out/dist/floatclip-linux.jar"
"$out/runtime/bin/java" -version >/dev/null
"$out/runtime/bin/java" -cp "$out/dist/floatclip-linux.jar" com.floatclip.linux.RuntimeCryptoCheck
