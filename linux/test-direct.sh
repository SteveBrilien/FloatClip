#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -z ${JAVA_HOME:-} && -x ../../.toolchains/jdk17/bin/java ]]; then JAVA_HOME=$(realpath ../../.toolchains/jdk17); fi
java=${JAVA_HOME:+$JAVA_HOME/bin/}java
javac=${JAVA_HOME:+$JAVA_HOME/bin/}javac
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
"$javac" -d "$work" share-core/src/main/java/com/floatclip/share/*.java linux/src/main/java/com/floatclip/linux/*.java linux/src/test/java/com/floatclip/linux/*.java
"$java" -cp "$work" com.floatclip.linux.DirectTcpChecks
"$java" -cp "$work" com.floatclip.linux.DirectPairingChecks
"$java" -cp "$work" com.floatclip.linux.EndpointProviderChecks
"$java" -cp "$work" com.floatclip.linux.PeerRegistryChecks
"$java" -cp "$work" com.floatclip.linux.LinuxHubChecks
"$java" -cp "$work" com.floatclip.linux.LinuxPeerChecks
"$java" -cp "$work" com.floatclip.linux.MultiPeerChecks
"$(dirname "$0")/test-service-config.sh"
