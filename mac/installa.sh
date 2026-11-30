#!/bin/bash
# Installa la trascrizione Lifelog sul Mac: whisper.cpp (Metal), modello, certificato, avvio automatico all'accesso.
# Si può rilanciare: rifà solo quello che manca.
set -euo pipefail
QUI="$(cd "$(dirname "$0")" && pwd)"
CASA="$HOME/Library/Application Support/Lifelog"
mkdir -p "$CASA"

BREW="$(command -v brew || true)"
[ -z "$BREW" ] && for b in /opt/homebrew/bin/brew "$HOME/.homebrew/bin/brew" /usr/local/bin/brew; do [ -x "$b" ] && BREW="$b" && break; done
[ -z "$BREW" ] && { echo "Serve Homebrew (https://brew.sh)"; exit 1; }
"$BREW" list whisper-cpp >/dev/null 2>&1 || "$BREW" install whisper-cpp

MOD="$CASA/ggml-large-v3-turbo-q5_0.bin"
if [ ! -s "$MOD" ]; then
  curl -L --fail -o "$MOD.part" https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q5_0.bin
  mv "$MOD.part" "$MOD"
fi

if [ ! -s "$CASA/cert.pem" ]; then
  /usr/bin/openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -subj "/CN=lifelog-mac" \
    -keyout "$CASA/chiave.pem" -out "$CASA/cert.pem" 2>/dev/null
  chmod 600 "$CASA/chiave.pem"
fi
cp "$QUI/lifelog-mac.py" "$CASA/lifelog-mac.py"

PY="$(command -v python3)"
PLIST="$HOME/Library/LaunchAgents/it.iaco.lifelog.mac.plist"
mkdir -p "$HOME/Library/LaunchAgents"
cat > "$PLIST" <<PL
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>it.iaco.lifelog.mac</string>
  <key>ProgramArguments</key><array><string>$PY</string><string>$CASA/lifelog-mac.py</string></array>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>ProcessType</key><string>Background</string>
  <key>LowPriorityIO</key><true/>
  <key>Nice</key><integer>10</integer>
</dict></plist>
PL
launchctl bootout "gui/$(id -u)/it.iaco.lifelog.mac" 2>/dev/null || true
launchctl bootstrap "gui/$(id -u)" "$PLIST"

echo -n "IMPRONTA="
/usr/bin/openssl x509 -in "$CASA/cert.pem" -outform der | shasum -a 256 | cut -d' ' -f1
