#!/usr/bin/env bash
# Install Furigana Subtitle Converter for the current user on Linux (made for Arch Linux;
# other distributions work too, you just install the system packages yourself).
#
#   ./install.sh               install or update
#   ./install.sh --yes         don't ask before installing system packages with pacman
#   ./install.sh --uninstall   remove everything this script created
#
# What it does:
#   1. checks for Python 3, Tk (for the window) and a Japanese font; on Arch offers to install
#      the missing ones with pacman (python, tk, noto-fonts-cjk)
#   2. creates a private Python environment in ./.venv (Arch's system Python is externally
#      managed, so nothing is installed into it) and installs the Python dependencies there
#   3. adds the commands furigana-ass / furigana-ass-gui to ~/.local/bin and an application
#      menu entry, so .srt files can also be opened with it from the file manager
set -euo pipefail

APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VENV="$APP_DIR/.venv"
BIN_DIR="${XDG_BIN_HOME:-$HOME/.local/bin}"
DATA_DIR="${XDG_DATA_HOME:-$HOME/.local/share}"
DESKTOP_FILE="$DATA_DIR/applications/furigana-converter.desktop"
ICON_FILE="$DATA_DIR/icons/hicolor/256x256/apps/furigana-converter.png"
ASSUME_YES=0

for arg in "$@"; do
    case "$arg" in
        -y|--yes) ASSUME_YES=1 ;;
        --uninstall)
            rm -f "$BIN_DIR/furigana-ass" "$BIN_DIR/furigana-ass-gui" "$DESKTOP_FILE" "$ICON_FILE"
            rm -rf "$VENV" "${XDG_CACHE_HOME:-$HOME/.cache}/furigana-ass" "${XDG_CONFIG_HOME:-$HOME/.config}/furigana-ass"
            command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "$DATA_DIR/applications" || true
            echo "Uninstalled. System packages installed with pacman (python, tk, fonts) were left in place."
            exit 0 ;;
        -h|--help) sed -n '2,16p' "$0"; exit 0 ;;
        *) echo "Unknown option: $arg" >&2; exit 2 ;;
    esac
done

say() { printf '\033[1m==> %s\033[0m\n' "$*"; }

# --- 1. system packages -------------------------------------------------------------
missing=()
if ! command -v python3 >/dev/null 2>&1; then
    missing+=(python tk)  # Arch's python needs the separate tk package for tkinter
elif ! python3 -c 'import tkinter' >/dev/null 2>&1; then
    missing+=(tk)
fi
if ! (command -v fc-list >/dev/null 2>&1 && fc-list :lang=ja family 2>/dev/null | grep -q .); then
    missing+=(noto-fonts-cjk)
fi

if ((${#missing[@]})); then
    if command -v pacman >/dev/null 2>&1; then
        say "Missing system packages: ${missing[*]}"
        answer=y
        if ((!ASSUME_YES)) && [[ -t 0 ]]; then
            read -rp "Install them with 'sudo pacman -S --needed ${missing[*]}'? [Y/n] " answer
        fi
        if [[ ! "$answer" =~ ^[Nn] ]]; then
            sudo pacman -S --needed --noconfirm "${missing[@]}"
        fi
    else
        say "Please install with your package manager: ${missing[*]}"
        echo "    (Python 3 with venv, Tk for the window, and a Japanese font such as Noto Sans CJK JP)"
    fi
fi

command -v python3 >/dev/null 2>&1 || { echo "Python 3 is required." >&2; exit 1; }
python3 -c 'import sys; sys.exit(sys.version_info < (3, 10))' || { echo "Python 3.10 or newer is required." >&2; exit 1; }
python3 -c 'import tkinter' >/dev/null 2>&1 || echo "Note: Tk is not installed, so only the command line will work (sudo pacman -S tk)."

# --- 2. Python environment ----------------------------------------------------------
if [[ ! -x "$VENV/bin/python" ]]; then
    say "Creating Python environment in $VENV"
    python3 -m venv "$VENV"
fi
say "Installing Python dependencies (SudachiPy + dictionary, fontTools, Pillow)"
"$VENV/bin/python" -m pip install --disable-pip-version-check --quiet --upgrade -r "$APP_DIR/requirements.txt"

# --- 3. commands and menu entry ---------------------------------------------------------
mkdir -p "$BIN_DIR" "$(dirname "$DESKTOP_FILE")" "$(dirname "$ICON_FILE")"
q_app=$(printf '%q' "$APP_DIR")
q_py=$(printf '%q' "$VENV/bin/python")

cat > "$BIN_DIR/furigana-ass" <<EOF
#!/bin/sh
# Furigana Subtitle Converter (command line). Installed by $APP_DIR/install.sh
export PYTHONPATH=$q_app\${PYTHONPATH:+:\$PYTHONPATH}
exec $q_py -m furigana_ass "\$@"
EOF

cat > "$BIN_DIR/furigana-ass-gui" <<EOF
#!/bin/sh
# Furigana Subtitle Converter (window). Installed by $APP_DIR/install.sh
export PYTHONPATH=$q_app\${PYTHONPATH:+:\$PYTHONPATH}
exec $q_py -c 'from furigana_ass.gui import main; main()' "\$@"
EOF
chmod +x "$BIN_DIR/furigana-ass" "$BIN_DIR/furigana-ass-gui"

cp "$APP_DIR/furigana_ass/icon.png" "$ICON_FILE"
cat > "$DESKTOP_FILE" <<EOF
[Desktop Entry]
Type=Application
Name=Furigana Subtitle Converter
GenericName=Subtitle converter
Comment=Add furigana to Japanese .srt subtitles and export .ass
Exec="$BIN_DIR/furigana-ass-gui" %F
Icon=furigana-converter
Terminal=false
Categories=AudioVideo;Video;Utility;
MimeType=application/x-subrip;
Keywords=subtitle;srt;ass;japanese;furigana;kanji;
StartupWMClass=furigana-converter
EOF
command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "$DATA_DIR/applications" || true

say "Done"
echo "  Window:        furigana-ass-gui   (also in your application menu as 'Furigana Subtitle Converter')"
echo "  Command line:  furigana-ass episode01.srt"
case ":$PATH:" in
    *":$BIN_DIR:"*) ;;
    *) echo "  Note: $BIN_DIR is not on your PATH. Add this line to ~/.bashrc (or your shell's config):"
       echo "        export PATH=\"$BIN_DIR:\$PATH\"" ;;
esac
