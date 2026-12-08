# Myst for Linux

Private, offline push-to-talk and chat for your desktop. No accounts, no servers, no telemetry. Your identity is a cryptographic key that lives only on your computer. It uses the same protocol as Myst for Android, so the two can share a channel on the same network.

> **Status: early.** The Linux app builds, runs and is tested (167 automated tests across the shared core, relay and desktop code), and its protocol is tested against the Android app's logic over real UDP sockets in simulation. It has not been tried against a real phone on a real network, and nothing has been independently security-audited. Treat it as a working prototype.

## What it does

- **Push-to-talk is the main screen.** Hold the round button, or hold the Space bar, to talk. Voice is heard once and never stored.
- **Chat** opens from the bottom bar. It lives in memory only. A message is deleted 30 seconds after it is read, and at 15 minutes at the latest.
- **Delivery confirmations:** sent, received, and read (chat) or heard (voice). Sending read receipts can be turned off in PEOPLE.
- **Channels** are shared by invite. **PEOPLE > CREATE NEW CHANNEL** starts a new named channel that you own, with a fresh key (it leaves the current one and clears its messages). The channel key is saved after you join, but nothing connects automatically.
- **Removing someone** changes the channel key and sends the new one only to the people who remain.
- **Relay-only mode** turns the computer into a forwarder for other people's encrypted traffic (it cannot read it). Chat is hidden and cleared while relaying.
- **Wipe** erases your identity, channel key and messages from the computer.
- Works with Myst for Android on the same network.

## Install

You need a 64-bit Linux desktop. The download includes its own Java runtime, so you don't need Java.

```
tar -xzf myst-linux-x86_64.tar.gz
cd myst
./install.sh          # for your user only, no root: adds a menu entry and a "myst" command
myst
```

Or run without installing: `./bin/myst` from the extracted folder. If `myst` isn't found after installing, add `~/.local/bin` to your PATH. To update, extract the newer download and run `./install.sh` again; your saved identity and channel are kept.

The title bar shows the version ("Myst 0.4").

**Voice to and from phones needs `ffmpeg`:** `sudo apt install ffmpeg` (Debian, Ubuntu, Mint) or `sudo dnf install ffmpeg`. Without it the app falls back to a built-in codec that only other Myst desktops can play. Chat and receipts never need ffmpeg. The bottom of the window shows which voice mode you are in.

## First start

The first start asks for a **passphrase**. It protects your identity and channel key, the only two things saved to disk. If you forget it, they cannot be recovered. Leave it blank to save nothing (you start fresh every time).

## How people connect

1. The channel owner clicks **INVITE**. It shows a QR code and a `myst://join/...` link, with a **Copy** button.
2. The other person scans the QR with their phone's camera, or pastes the link into **JOIN**.
3. The owner opens **PEOPLE**, sees the request under "Wants to join", checks that the ID matches what the person shows, and clicks **ALLOW**.

Treat the invite as a password: it contains the channel key. Share it in person or over a channel you trust.

Today it works over **the same network** (Wi-Fi or Ethernet, UDP port 47770, local addresses only). If the phone doesn't show up under "nearby", open **PEOPLE**, type the phone's Wi-Fi IP address and press **CONNECT**. That sends discovery straight to it; it is kept in memory only. Bluetooth and Wi-Fi Aware/Direct are not built.

## Controls

| Control | What it does |
|---|---|
| Hold the big button / hold Space | Talk |
| CHAT | Open or close the chat drawer |
| PEOPLE | Approve or decline join requests, remove members, create a new channel, read-receipt and relay settings, connect by IP |
| INVITE / JOIN | Show your invite (with QR) / join with someone else's |
| QUIT or Ctrl+Q | Close Myst |
| WIPE | Erase identity, channel key and messages |
| Esc | Close any dialog |

## Security summary

| Area | What it does |
|---|---|
| Identity | X25519 key pair created on first start |
| Saved data | `~/.local/share/myst/vault.bin` (permissions 0600), encrypted with AES-256-GCM using a key derived from your passphrase (PBKDF2-SHA256, 600,000 rounds) |
| Channel key | Stored in the same vault file |
| Messages and voice | ChaCha20-Poly1305 with per-message subkeys derived from the channel key (HKDF) |
| Peer links | Noise_XX |
| Key changes | Sent to each remaining member sealed with Noise_X; only the owner can issue them; removed identities are banned |
| Chat | Memory only; deleted 30 seconds after reading and at 15 minutes at the latest |
| Network | The code refuses any non-local address; no analytics, crash reporting or logging |

**Not protected:** Linux has no equivalent of Android's screenshot block, so other programs on your computer can capture the window and read the screen. Local-network observers can see that Myst is in use, packet sizes, timing and which devices talk (not the content). Anyone with the invite link can read the channel. A compromised computer can read memory. A stolen channel key decrypts traffic recorded under it. The code has not been independently audited.

## Compatibility with Myst for Android

| | Linux (this app) | Android |
|---|---|---|
| Chat, receipts, join approval, key changes | Same protocol | Same protocol |
| Voice | AAC through ffmpeg, or built-in ADPCM (desktops only) | The newest build plays AAC only; it also contains an Opus encoder path that I could not confirm is used |
| Invite | QR code and link | QR code and link; scanning needs the phone's camera app |

**Known limit:** the Linux app plays AAC and ADPCM voice only. If a phone build ever sends Opus, the Linux app would skip it silently. The newest Android build can only play AAC itself, so Opus on the wire is unlikely, but I could not fully confirm what it sends. Opus on Linux is not built.

**Android features with no Linux equivalent yet:** voice-activated transmit (VOX), mapping a hardware button to push-to-talk, and the Wi-Fi Direct / Bluetooth transport toggles.

## Troubleshooting

- **"0 nearby":** both devices must be on the same network. A VPN can send discovery packets out the wrong interface, so turn it off. Guest networks and routers with "client isolation" block devices from seeing each other. Allow UDP 47770 in your firewall (`sudo ufw allow 47770/udp`). Then try **PEOPLE > CONNECT** with the phone's IP.
- **No voice from or to a phone:** install `ffmpeg` (see above).
- **No QR in INVITE:** you are running an old build; check the title bar for "Myst 0.4" or newer.
- **Port already in use:** another copy of Myst is running.
- **Can't close the window:** use QUIT or Ctrl+Q, or `pkill -f myst`.

## Command line

```
myst [--port N] [--no-save] [--data-dir DIR]
```

`--no-save` keeps nothing on disk. `--port` changes the network port (all devices on the channel must use the same one). `--data-dir` moves the vault.

## Building from source

Needs JDK 17 or newer (`javac`, `jar`, `jlink`).

```
tools/desktop/build.sh             # tools/desktop/dist/myst.jar, run with: java -jar myst.jar
tools/desktop/build.sh --bundle    # tools/desktop/dist/myst-linux-<arch>.tar.gz with its own Java runtime
```

Modules: `core` (pure Java: crypto, mesh routing, transports, session logic), `desktop` (this app, Swing), `relay` (headless relay), `app` (Android).

## Tests

The shared core, relay and desktop code have 167 automated tests (`tools/ci` has the privacy and QR checks). The Linux QR codes are verified with an independent decoder. The desktop window is checked with screenshots under a virtual display.

## Not done yet

- Opus voice, VOX and hardware-button push-to-talk on Linux
- Bluetooth and Wi-Fi Aware/Direct transports
- Testing on a real phone and a real network
- Independent security review

See `PROVENANCE.md` for where the code and libraries come from and `LICENSE.md` for the license.
