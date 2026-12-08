# Myst

Offline, account-free Android app. The home screen is **push-to-talk**; **chat** opens from a button (bottom sheet).

- **Radio (home):** hold to talk, one speaker at a time, audio heard once and never stored.
- **Chat:** ephemeral text. Deleted shortly after it is shown and at most 15 minutes after sending, not configurable. Memory only.
- Identity is a cryptographic key (no phone number, email or account). No servers, no telemetry. The manifest declares INTERNET only because Android requires it for any socket, even LAN-only UDP; `UdpTransport.isLocalNetwork` refuses every non-local address and CI checks the guard exists. Screenshots blocked (`FLAG_SECURE`, also on the chat sheet and dialogs).
- License: GPL-3.0. See PROVENANCE.md.

## Encryption (implemented and tested)
| Use | Construction |
|---|---|
| 1:1 sessions, key handover | `Noise_XX_25519_ChaChaPoly_SHA256`: mutual authentication, hidden static keys, forward secrecy. Per-message explicit nonce + 64-packet replay window (tolerates mesh reordering). |
| Channel chat | ChaCha20-Poly1305, fresh subkey per message: HKDF-SHA256(channelKey, random 16-byte salt). Payload carries id + timestamp; stale (>15 min), future, duplicate and forged messages are rejected. |
| Channel voice | ChaCha20-Poly1305, subkey per burst: HKDF-SHA256(channelKey, burstId); nonce = sequence number (0..65535, never wraps); header (burst id, seq, flags) authenticated; +16 bytes per packet. |
| Joining a channel | `myst://join/<key>?n=<name>` link (QR to be added); treat as a secret. |
| Primitives | Bundled Noise-Java (pure Java, runs on every Android version) and the platform HMAC. No custom primitives. |

**Verified:** 35 crypto tests pass on a JVM, including the official noise-c test vector for this exact protocol (byte-exact handshake, hash and transport messages), RFC 5869 HKDF vector, tamper-at-every-byte tests, replay and reorder tests, and a mutation check showing the tests fail when replay protection or nonce handling is broken.
**Not verified:** nothing has been compiled for Android, the Kotlin code (UI, floor control, stores) has not been compiled or run, no radios exist yet, and nothing has had an independent security review.

Known limits: channel traffic has no forward secrecy (a leaked channel key exposes captured past traffic; rotate by issuing a new invite); anyone holding the channel key can forge channel messages; voice packet headers (burst id, sequence, type, timing) are visible to listeners; the identity key is not yet persisted (a new fingerprint each launch) and must be stored wrapped by the Android Keystore; sender/recipient authentication inside a channel is by shared key, not per-person signatures.

## Layout
- `core/src/main/java/myst/crypto` crypto layer (Java). `myst/noise` vendored Noise-Java.
- `core/src/main/kotlin/myst/core` ephemeral store, transport interface/policy, voice packet format, floor control.
- `app/` Compose UI: PTT home screen, chat sheet, invite/join dialogs, hold-to-wipe. Transports and audio are TODO stubs.
- `tools/ci/check-privacy.sh` forbids INTERNET and other permissions, logging, file/prefs/db/network APIs.
- `docs/` audit of bitchat-android and the porting plan.

## Next steps
1. Open in Android Studio, fix plugin versions, run `./gradlew :core:test :app:assembleDebug`.
2. Persist the identity key (Keystore-wrapped); add QR show/scan for invites and fingerprints.
3. Port BLE / Wi-Fi Aware transports from bitchat-android (see docs/STRIP_PLAN.md), then Opus capture/playback in memory.
4. Phone spike for voice latency/loss per transport; independent security review before any real use.

## Threat model (honest version)
Defends against: passive eavesdroppers, malicious relays (end-to-end encrypted), casual inspection after use (nothing on disk, no screenshots).
Does NOT defend against: someone photographing the screen, a modified client, a compromised phone, observation of who is nearby (radio presence), someone who obtains the channel key, or device seizure while the app is running.
Unaudited. Do not rely on it for safety until independently reviewed.

## Status and known limits (honest list)
- Verified: 162 Java tests (core, relay, desktop) (Noise XX official vector, HKDF vector, tamper/replay/reorder, mesh simulator, real loopback UDP) plus 22 app-state integration tests (Kotlin, against Android stubs). Not verified: the Android layer on a real SDK or device; Gradle plugin versions are unchecked guesses.
- Measured on the simulator, 6x6 mesh flooding reach within 7 hops: 100% at 0% loss, 99% at 5%, 97% at 10%, 84% at 20%. Voice audio surviving 1/2/3 hops at 10% loss: 89/79/70%.
- Not built yet: BLE and Wi-Fi Aware/Direct transports (only same-LAN UDP works), QR scanning (QR display works), Opus, Noise 1:1 in the UI.
- Channel traffic has no forward secrecy, and anyone holding the key can forge messages.
- Ephemerality is best effort. Unaudited: get independent review before relying on it.

## Channels, keys and receipts
- **Saved channel.** After you join (or create) a channel, its key, owner and member list are saved, encrypted by a non-exportable Android Keystore key. Nothing reconnects by itself; messages are never saved. Panic wipe deletes the Keystore key and both files.
- **Owner model.** The channel creator's public key is in the invite. Joiners send the owner a sealed join request; the owner approves it (check the ID in person). Only the owner can remove people.
- **Removing someone.** The owner makes a new key, destroys the old one, and sends the new key to each remaining member in a one-shot Noise_X message (only that member can open it). Members accept it only from the owner and only with a higher epoch. Unacknowledged drops are re-sent every 10 s and survive restarts. The removed identity is banned from re-requesting. They keep whatever they already received; there is no forward secrecy.
- **Read = gone in 30 s.** A message is deleted 30 seconds after it is first shown (15 minutes at the latest, unread or not). Memory only.
- **Receipts.** Encrypted with the channel key: received (always), read and heard (can be switched off). Counts only; receipts do not say who. A key holder can forge receipts, like chat.
- Limits: if the owner is offline, nobody can be removed or admitted; join requests are retried for 10 minutes after joining; the read/heard switch is not saved across restarts; one channel at a time.

## Transport fallback (policy built, radios not yet)
`TransportSupervisor` keeps LAN on, switches on Wi-Fi Aware/Direct after ~5 s with nobody found, then Bluetooth after another ~5 s, and switches fallback radios off again once LAN has been stable for a minute and they are idle. Phones bridge between radios. `MeshRouter` keeps voice off slow links (Bluetooth) while a fast link has neighbours, and sends chat, receipts and key drops over every link. Tested with simulated radios only. The Bluetooth and Wi-Fi drivers themselves are not written yet.

## Relay-only mode
Switch on "Relay only" in PEOPLE: the phone forwards other people's encrypted packets to extend range and nothing else. The router never decrypts, so a relay needs no channel key; the app opens nothing, stores nothing, sends no receipts and cannot chat or talk until you stop relaying. Shows only "N nearby, N passed on". Tested at app level; the forwarding itself is covered by the mesh tests.

## Relay box and optional internet bridge
`relay/` is a headless relay for an always-on machine (see docs/RELAY.md). Offline by default; an opt-in, keyed bridge can link two sites over the internet. It never decrypts, and the bridge code is kept out of the phone app by a CI check.

## Linux desktop app
`desktop/` is a Swing app for Linux built on the same Java core as the relay (crypto, channels, receipts, key rotation, relay-only mode), via `myst.session.MystSession`. Same screen idea as the phone: hold-to-talk first, chat drawer, PEOPLE/INVITE/JOIN, panic wipe.
- Build: `tools/desktop/build.sh --bundle` gives `myst-linux-<arch>.tar.gz` with its own Java runtime; `./install.sh` inside installs for the current user (menu entry + `myst` command).
- Saved data: one file, `~/.local/share/myst/vault.bin`, encrypted with a key from your passphrase (PBKDF2-SHA256 600k rounds, AES-256-GCM). A blank passphrase saves nothing.
- Voice: AAC via the system `ffmpeg` (talks with the phone app); without ffmpeg it uses ADPCM (desktops only). Chat needs no ffmpeg.
- Network: same-LAN UDP only (same as the phone app today). No Bluetooth/Wi-Fi Direct on desktop yet. Invites are pasted as text (no QR on desktop).
- Linux has no screenshot-block equivalent; the window can be captured by other programs.
- Tested: 162 core/relay/desktop tests, real ffmpeg round-trips, two real app processes finding each other over UDP, screenshots under Xvfb. Not tested: real microphone/speakers, a real Wi-Fi network, other distributions.
- `MystState.kt` (Android) and `MystSession.java` (desktop) implement the same behaviour twice; both are covered by the same tests, ported. Merge them when the Android build is verified on a device.

## Linux ↔ Android

Both apps speak the same protocol over the same LAN transport, so a Linux desktop and a phone on the **same Wi-Fi network** can talk (chat, push-to-talk, receipts, join approval, key rotation). Verified in simulation by `InteropTest` (Kotlin phone state vs Java desktop session over real UDP). Not yet verified on real hardware.

- Desktop → phone: the desktop invite dialog shows a QR code. Scan it with the phone's camera app; it opens Myst (`myst://join/...`) and asks you to confirm before joining.
- The phone app holds a Wi-Fi multicast lock and Wi-Fi lock while running; without it Android drops the broadcast beacons used for discovery.
- For voice to reach a phone the desktop needs `ffmpeg` installed (AAC). Without it, the desktop falls back to ADPCM, which only desktops can play.
- If "0 nearby": the router may have client/AP isolation on (common on guest Wi-Fi), or a desktop firewall blocks UDP 47770.
