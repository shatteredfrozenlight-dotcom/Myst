#!/bin/sh
# Starts Myst with the bundled Java runtime.
HERE="$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd)"
exec "$HERE/runtime/bin/java" -Xmx256m -Dawt.useSystemAAFontSettings=on -Dswing.aatext=true -jar "$HERE/lib/myst.jar" "$@"
