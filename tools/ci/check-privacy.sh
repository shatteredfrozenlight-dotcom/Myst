#!/usr/bin/env bash
# Fails the build if the code or manifest breaks the "no trace" rules. Runs without Android tooling.
set -u
cd "$(dirname "$0")/../.."
fail=0
bad() { echo "FAIL: $1"; fail=1; }

SRC=$(find app/src core/src relay/src desktop/src -name '*.kt' -o -name '*.java' 2>/dev/null | grep -v '/test/')
MANIFEST=app/src/main/AndroidManifest.xml

# Android needs INTERNET for ANY socket, even LAN-only UDP. So the permission is allowed, but the code must enforce LAN-only.
grep -q 'isLocalNetwork' core/src/main/java/myst/net/UdpTransport.java || bad "UdpTransport lost its LAN-only guard"
for p in CAMERA ACCESS_BACKGROUND_LOCATION READ_MEDIA READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE RECEIVE_BOOT_COMPLETED; do
  grep -q "android.permission.$p" "$MANIFEST" && bad "forbidden permission $p"
done
# The internet bridge must never reach the phone app or the shared core.
grep -rlE 'myst\.relay|BridgeTransport' app/src core/src 2>/dev/null | grep -v '/test/' | grep . && bad "internet bridge code referenced from app/core"
grep -q 'allowBackup="false"' "$MANIFEST" || bad "allowBackup must be false"
grep -rq 'FLAG_SECURE' app/src/main/kotlin || bad "FLAG_SECURE not set"

# Vault.java (desktop) is the one place that writes the passphrase-encrypted identity/channel file.
# desktop Main.java prints only usage and command-line option errors.
# RelayMain prints only counts (peer/packet totals) to stdout, so it is exempt from the println rule.
# Anything that persists data or logs. Allowlist entries go in tools/ci/privacy-allowlist.txt (file:line pattern) with a reason.
PATTERN='SharedPreferences|DataStore|RoomDatabase|SQLite|openFileOutput|FileOutputStream|FileWriter|\bFile\(|filesDir|cacheDir|externalCacheDir|MediaRecorder\(|android\.util\.Log|Log\.[dviwe]\(|println\(|printStackTrace|HttpURLConnection|HttpsURLConnection|okhttp|java\.net\.URL\b|URLConnection|WebView|Retrofit|firebase|crashlytics|analytics|java\.net\.Socket\b|ServerSocket|SocketChannel'
if [ -n "$SRC" ]; then
  # KeystoreFile is the one place allowed to touch files + Keystore (identity key and saved channel, both encrypted).
  hits=$(echo "$SRC" | grep -v 'KeystoreFile.kt' | grep -v 'RelayMain.java' | grep -v 'desktop/src/main/java/myst/desktop/Vault.java' | grep -v 'desktop/src/main/java/myst/desktop/Main.java' | xargs grep -nE "$PATTERN" 2>/dev/null)
  if [ -f tools/ci/privacy-allowlist.txt ] && [ -n "$hits" ]; then
    hits=$(echo "$hits" | grep -vFf tools/ci/privacy-allowlist.txt)
  fi
  [ -n "$hits" ] && { echo "$hits"; bad "persistence/logging/network API used (see above)"; }
fi

[ $fail -eq 0 ] && echo "privacy check passed"
exit $fail
