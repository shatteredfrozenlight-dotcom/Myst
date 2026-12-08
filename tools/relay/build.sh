#!/usr/bin/env bash
# Builds myst-relay.jar with only the JDK (11+). Output: tools/relay/myst-relay.jar
set -e
cd "$(dirname "$0")/../.."
OUT=$(mktemp -d)
javac --release 11 -nowarn -d "$OUT" $(find core/src/main/java relay/src/main/java -name '*.java')
printf 'Main-Class: myst.relay.RelayMain\n' > "$OUT/manifest.txt"
jar cfm tools/relay/myst-relay.jar "$OUT/manifest.txt" -C "$OUT" .
rm -rf "$OUT"
echo "built tools/relay/myst-relay.jar"
