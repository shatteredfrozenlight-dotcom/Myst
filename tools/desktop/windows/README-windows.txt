Myst for Windows
================
Unzip the whole folder anywhere (not inside the zip), then double-click Myst.vbs.
If nothing appears, double-click Myst-debug.bat to see the error.

First start asks for a passphrase. It protects your identity and channel key, the only things saved
(%APPDATA%\Myst\vault.bin). Forget it and nothing can be recovered. Leave it blank to save nothing.

Voice with the phone app uses the bundled ffmpeg (ffmpeg\ffmpeg.exe). Chat needs no extra software.

Network: UDP port 47770 on your local network. When Windows Firewall asks, allow Myst on Private networks,
otherwise phones cannot see this computer. Options (use Myst-debug.bat): --port N, --no-save, --data-dir DIR.

Windows may show "Windows protected your PC" because this build is not code-signed: More info > Run anyway.
This build has not yet been tested on a real Windows machine. Please report anything that misbehaves.
Windows has no equivalent of Android's screenshot block, so other programs can capture the window.
