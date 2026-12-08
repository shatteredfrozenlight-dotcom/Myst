# Provenance

| Component | Source | Commit / version | License | What changed |
|---|---|---|---|---|
| `core/src/main/java/myst/noise/southernstorm/**` | Noise-Java by Rhys Weatherley (Southern Storm Software), as bundled in permissionlesstech/bitchat-android `app/src/main/java/com/bitchat/android/noise/southernstorm` | bitchat-android 01294db3f097922f4ba148c1a7186d6776391bbd | MIT (headers retained in each file) | Package renamed to `myst.noise.southernstorm` only. Not otherwise modified. NewHope / Curve448 / AES-GCM code left in place for a minimal diff; remove later to shrink audit surface. |
| `core/src/test/resources/noise-xx-vector.txt` | noise-c `tests/vector/noise-c-basic.txt`, entry `Noise_XX_25519_ChaChaPoly_SHA256` | master, fetched 2026-10-25 | MIT (noise-c) | Reformatted to key=value lines |
| LICENSE.md | bitchat-android | 01294db | GPL-3.0 | none |
| Project license | Myst is GPL-3.0 (planned derivation from bitchat-android: BLE / Wi-Fi Aware transports will be ported next) | | | |
| `myst.crypto.*` (Hkdf, Aead, MystIdentity, NoiseHandshake, NoiseTransport, ChannelCrypto, ChannelInvite, VoiceWire, SecureText) | Written for Myst | | GPL-3.0 | Thin protocol layer on top of Noise-Java. HKDF per RFC 5869 using the platform HMAC. No new cryptographic primitives. |

Rule: every file copied or adapted from elsewhere gets a row here (source, commit, license, what changed).
| Android UI/state glue | written for Myst | n/a | GPL-3.0 | zxing core 3.5.3 (Apache-2.0) added for QR display |
