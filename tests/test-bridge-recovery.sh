#!/usr/bin/env bash
# Pure JVM transport test. Uses the stock ApiClient + Models and Android API shims.
# Pass the local source directory containing org/json/*.java (JSON-java).
set -euo pipefail
json=${1:?Provide the local JSON-java src/main/java directory}
cd "$(dirname "$0")/.."
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
android=src/com/cybrdelic/antigravity
java com.sun.tools.javac.Main -d "$out" "$android"/{BridgeEndpointPolicy,ApiClient,Models,ProviderLimits}.java \
  "$json"/org/json/*.java $(find tests/android-stubs -name '*.java') tests/Bridge*Test.java
java -cp "$out" com.cybrdelic.antigravity.BridgeEndpointPolicyTest
java -cp "$out" com.cybrdelic.antigravity.BridgeRecoveryLoopbackTest
