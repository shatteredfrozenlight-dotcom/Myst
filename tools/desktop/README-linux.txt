Myst for Linux
==============
Run without installing:   ./bin/myst
Install for your user:    ./install.sh      (adds a menu entry and a "myst" command; no root needed)

First start asks for a passphrase. It protects your identity and channel key, which are the only things saved
(~/.local/share/myst/vault.bin). Forget it and nothing can be recovered. Leave it blank to save nothing.

Talking to phones needs ffmpeg installed (sudo apt install ffmpeg / dnf install ffmpeg): the phone app sends AAC
audio, which Java cannot encode or decode itself. Without ffmpeg, voice uses ADPCM and works between computers only.
Chat does not need ffmpeg.

Network: UDP port 47770 on your local network (Wi-Fi/Ethernet). Allow it in your firewall if phones can't see you.
Options: --port N, --no-save, --data-dir DIR.
Notes: Linux has no equivalent of Android's screenshot block, so other programs on your computer can capture the window.
