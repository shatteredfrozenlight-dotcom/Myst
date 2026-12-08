#!/bin/sh
# Installs Myst for the current user only (no root): ~/.local/opt/myst, a "myst" command and a menu entry.
set -e
SRC="$(cd "$(dirname "$0")" && pwd)"
DEST="$HOME/.local/opt/myst"
mkdir -p "$DEST" "$HOME/.local/bin" "$HOME/.local/share/applications" "$HOME/.local/share/icons/hicolor/scalable/apps"
rm -rf "$DEST"; mkdir -p "$DEST"
cp -r "$SRC/bin" "$SRC/lib" "$SRC/runtime" "$DEST/"
ln -sf "$DEST/bin/myst" "$HOME/.local/bin/myst"
cp "$SRC/myst.svg" "$HOME/.local/share/icons/hicolor/scalable/apps/myst.svg"
cat > "$HOME/.local/share/applications/myst.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=Myst
Comment=Private offline chat and push-to-talk
Exec=$DEST/bin/myst
Icon=myst
Terminal=false
Categories=Network;Chat;
EOF
echo "Installed. Start it from your applications menu, or run: myst"
echo "(If 'myst' is not found, add ~/.local/bin to your PATH.)"
