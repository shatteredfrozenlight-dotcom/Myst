#!/usr/bin/env bash
# Builds the Linux desktop app. Needs a JDK 17+ (javac, jar, jlink).
#   tools/desktop/build.sh            -> tools/desktop/dist/myst.jar  (run with: java -jar myst.jar)
#   tools/desktop/build.sh --bundle   -> tools/desktop/dist/myst-linux-<arch>.tar.gz  (includes its own Java runtime)
set -euo pipefail
cd "$(dirname "$0")/../.."
DIST=tools/desktop/dist
rm -rf "$DIST"; mkdir -p "$DIST"
OUT=$(mktemp -d)
javac --release 17 -nowarn -encoding UTF-8 -d "$OUT" $(find core/src/main/java desktop/src/main/java -name '*.java') 2>&1 | grep -v "^Note:" || true
cp core/src/main/resources/* "$OUT"/ 2>/dev/null || true
printf 'Main-Class: myst.desktop.Main\n' > "$OUT/manifest.txt"
jar cfm "$DIST/myst.jar" "$OUT/manifest.txt" -C "$OUT" .
echo "built $DIST/myst.jar"
if [ "${1:-}" = "--bundle" ]; then
  ARCH=$(uname -m)
  PKG="$DIST/myst"
  mkdir -p "$PKG/lib"
  jlink --add-modules java.base,java.desktop,java.logging --strip-debug --no-header-files --no-man-pages --compress=2 --output "$PKG/runtime"
  cp "$DIST/myst.jar" "$PKG/lib/myst.jar"
  mkdir -p "$PKG/bin"
  cp tools/desktop/myst-launcher.sh "$PKG/bin/myst"; chmod +x "$PKG/bin/myst"
  cp tools/desktop/install.sh tools/desktop/myst.svg tools/desktop/README-linux.txt "$PKG/"; chmod +x "$PKG/install.sh"
  chmod -R u+rwX,go+rX,go-w "$PKG"; tar -C "$DIST" -h --hard-dereference --owner=0 --group=0 --numeric-owner -czf "$DIST/myst-linux-$ARCH.tar.gz" myst
  rm -rf "$PKG"
  echo "built $DIST/myst-linux-$ARCH.tar.gz ($(du -h "$DIST/myst-linux-$ARCH.tar.gz" | cut -f1))"
fi
rm -rf "$OUT"
