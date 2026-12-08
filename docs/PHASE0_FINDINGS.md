# Phase 0 findings: audit of bitchat-android

Audited: permissionlesstech/bitchat-android, commit 01294db3f097922f4ba148c1a7186d6776391bbd (2026-10-25). License: GPLv3 (LICENSE.md).
Method: static grep and file reads only. Nothing was built or run on a device. Treat every item as "needs verification".

## Correction to earlier advice
Bitchat already ships live push-to-talk (`features/voice/`: LiveVoiceCapture, LiveVoiceManager, PttAudioPlayer, VoiceBurstPacket). I earlier said it did not. Voice is therefore adapt-and-strip work, not build-from-scratch.

## What exists
- Live PTT: AudioRecord + MediaCodec AAC-LC, 16 kHz mono, packets `[burstID 8][seq u16][flags][payload]`, jitter-buffered playback (PttAudioPlayer), inbound cap ~6 KB/s, 8 concurrent bursts max.
- Transports: BluetoothMeshService, WifiAwareMeshService, UnifiedMeshService, behind a `MeshTransport` interface (broadcastPacket, sendPacketToPeer, sendPacketToLink). Voice code appears transport-agnostic; no explicit Wi-Fi-first policy found.
- Hotspot module (Wi-Fi Direct group, QR credentials, APK web server) "based on Briar's implementation". Candidate starting point for the shared-LAN / Wi-Fi Direct path. Briar is GPL, so provenance matters.
- Noise XX session management, Keystore-backed conversation cipher, triple-tap wipe, `allowBackup=false`.

## Conflicts with your spec (must change)
1. Live voice is written to disk. Capture creates `voice_<id>.m4a`; the receiver assembles bursts into files under `cacheDir/files/incoming`, keeps finished bursts for 10 minutes (FINISHED_TTL_MS) and can "absorb" them into saved voice notes. Needs to become memory-only playback with nothing saved.
2. Messages persist. ConversationRepository is a SQLite database (encrypted payloads, retention limits, media paths, WAL). Contradicts "memory only, 15 min max, delete on read". The simplest route is to remove the persistence layer rather than patch it. MessageRetentionService is already commented out.
3. Internet stack: Nostr (about 30 files), Tor/Arti, geohash channels, OkHttp, GitHub release client and APK download, INTERNET permission. All to be removed.
4. Permissions beyond spec: background location, camera, media read (images/video/audio), RECEIVE_BOOT_COMPLETED, battery-optimization exemption, FOREGROUND_SERVICE_LOCATION. Trim to what the radios need.
5. Attachments/media: image, file, voice-note sharing present (FileSharingManager, ImageUtils, media UI). Remove.
6. FLAG_SECURE: no matches in app/src/main. Not implemented.
7. Logging: about 1,209 Log/println calls; 121 appear to log message content, nicknames, fingerprints or peer IDs. Needs a build-time strip (R8 assume-no-side-effects) plus review.
8. Internal data stores to review: favorites persistence, geohash bookmarks, conversation list prefs, DataManager, notification text. The `FavoritesPersistenceService` conflicts with "no trace".
9. Protocol: AAC codec id and iOS-compatible wire format. Dropping iOS compatibility lets you use Opus and your own framing.

## Open questions (not answered by static review)
- Does voice work over Wi-Fi Aware, or only BLE, in practice? (no code path restriction found, untested)
- How much of `core/`, `sync/` and `service/` is needed? Not inspected.
- Noise implementation: bundled `noise/southernstorm` (Rhys Weatherley's Noise-Java, MIT, modified) plus BouncyCastle. Not audited.
- Tests: none found under app/src/test at the paths checked; confirm.

## Proposed task list (Phase 0 / early Phase 1)
A. You: build the unmodified app on 2-3 phones, test chat + PTT over BLE and over Wi-Fi Aware, note which phones support Aware.
B. Strip: remove nostr/, geohash/, net/ (Tor, OkHttp), util/ GitHub and APK code, media/file features, INTERNET and location-background permissions. Get it compiling.
C. Remove persistence: replace ConversationRepository with an in-memory store with a 15-minute sweep and delete-on-read; remove favorites/bookmarks persistence.
D. Voice: make receive-side memory-only (PCM/AAC frames to AudioTrack, no files), delete capture-side file output, drop "absorb".
E. FLAG_SECURE on all windows; blank recents; notification redaction.
F. Logging: strip content logs, add R8 rule and a CI grep gate.
G. Split Chat and Voice screens; transport policy (voice Wi-Fi first, chat BLE first).
H. Latency/loss measurements: Opus vs existing AAC, per transport, 2-5 phones.
I. Keep PROVENANCE.md current for every borrowed chunk.
