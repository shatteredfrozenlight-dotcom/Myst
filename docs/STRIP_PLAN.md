# Strip plan: bitchat-android -> offline ephemeral radio

Run this on a machine with Android Studio + SDK. Work on branch `myst`, base commit 01294db3f097922f4ba148c1a7186d6776391bbd.
Rule for every step: `./gradlew assembleDebug test` must pass before you commit. One step = one commit. Never delete tests to make a step pass; remove tests only for code you removed.

Decisions already made: offline only (no Tor, no Nostr, no INTERNET permission); drop iOS compatibility; keep Noise XX end-to-end encryption; GPLv3; voice lives in the same app.

## Steps (in order)
1. Baseline: build unmodified, run unit tests, install on 2 phones, record results.
2. Remove internet stack: packages `nostr/`, `geohash/`, `net/`, `info/guardianproject/arti`; `util/` GitHub + APK download classes; location notes, globe UI, geohash UI; Tor/arti gradle deps, OkHttp, tor flavor; INTERNET permission. Fix every compile error by removing the dependent feature, not by stubbing in network calls.
3. Remove attachments: images, files, voice notes (VoiceRecorder, AudioMessageItem, waveform UI), FileSharingManager, media pickers, camera and READ_MEDIA_* permissions.
4. Remove persistence: ConversationRepository (SQLite), ConversationStorageCipher, favorites persistence, conversation-list prefs, bookmarks, MessageRetentionService. Replace with an in-memory store: 15-minute hard TTL sweep, delete on read, cleared on panic wipe. Keep only the identity key store.
5. Voice receive path: memory only. No files in cacheDir; frames go straight to the decoder and AudioTrack; remove "absorb into voice note", FINISHED_TTL file retention, and capture-side file output.
6. Permissions: drop background location, FOREGROUND_SERVICE_LOCATION, boot receiver, camera, media. Keep Bluetooth, nearby Wi-Fi, mic, notifications, foreground service.
7. FLAG_SECURE on every activity window, blank recents thumbnail, notification text redaction (no content in notifications).
8. Logging: remove content/identity logs (about 121 sites), add R8 rule stripping Log.d/v/i in release, add a CI grep gate for `Log.` and `println` with message/peer/nickname data.
9. UI: two modes, Chat (ephemeral text) and Radio (hold-to-talk, "someone is speaking"). Remove IRC commands, channels, favorites, link previews, Cashu.
10. Transport policy: voice prefers Wi-Fi Aware / shared LAN, falls back to BLE with a "degraded link" indicator; chat prefers BLE.
11. Tests and CI: Noise known-answer test vectors, TTL sweep test, a no-disk-write test (StrictMode or file-listing assertion after a send/receive), grep gates.
12. Update PROVENANCE.md; add README threat model: best-effort ephemerality, unaudited until independently reviewed.

## Guardrails for the AI agent
- Do not modify anything under `noise/` or `crypto/` except deleting unused code paths; ask before touching key handling.
- Do not add dependencies without listing license + version in PROVENANCE.md.
- Do not add any network code, analytics or crash reporters.
- After each step, report: files removed, behavior removed, tests run.
