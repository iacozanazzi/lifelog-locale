#!/usr/bin/env python3
"""
Trascrizione per l'app Lifelog sul Mac di Iaco (solo rete locale, niente cloud).

- Avvia whisper-server (whisper.cpp con Metal) solo su 127.0.0.1, con il modello large-v3-turbo in italiano.
- Espone sulla rete di casa un piccolo server HTTPS (porta 8765) con certificato proprio:
  il telefono accetta solo questo certificato (impronta in lifelog-dati/mac.json).
    GET  /stato      -> {"ok": true}
    POST /trascrivi  -> corpo: PCM 16 bit little-endian, 16 kHz, mono; risposta {"testo": "..."}
- Si annuncia con Bonjour come servizio "_lifelog._tcp" (dns-sd, già presente su macOS).
Lo avvia launchd all'accesso (vedi installa.sh). Nessun audio viene salvato su disco.
"""
import io, json, os, ssl, subprocess, sys, threading, time, urllib.request, uuid, wave
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

CASA = os.path.expanduser("~/Library/Application Support/Lifelog")
MODELLO = os.path.join(CASA, "ggml-large-v3-turbo-q5_0.bin")
CERT, CHIAVE = os.path.join(CASA, "cert.pem"), os.path.join(CASA, "chiave.pem")
VOCABOLARIO = os.path.join(CASA, "vocabolario.txt")  # facoltativo: nomi propri per aiutare Whisper
PORTA, PORTA_WHISPER = 8765, 8178
MAX_BYTES = 16000 * 2 * 120  # al massimo 2 minuti per richiesta
lock = threading.Lock()  # un blocco alla volta: Whisper usa già tutta la GPU


def whisper_bin():
    for p in ("/opt/homebrew/bin/whisper-server", os.path.expanduser("~/.homebrew/bin/whisper-server"), "/usr/local/bin/whisper-server"):
        if os.path.exists(p):
            return p
    sys.exit("whisper-server non trovato: esegui installa.sh")


def avvia_whisper():
    cmd = [whisper_bin(), "-m", MODELLO, "--host", "127.0.0.1", "--port", str(PORTA_WHISPER),
           "-l", "it", "-t", "4", "--suppress-nst"]
    return subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def wav(pcm: bytes) -> bytes:
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000); w.writeframes(pcm)
    return buf.getvalue()


def prompt():
    try:
        with open(VOCABOLARIO, encoding="utf-8") as f:
            return f.read().strip()[:800]
    except OSError:
        return ""


def trascrivi(pcm: bytes) -> str:
    confine = uuid.uuid4().hex
    campi = {"response_format": "json", "temperature": "0", "language": "it"}
    p = prompt()
    if p:
        campi["prompt"] = p
    corpo = io.BytesIO()
    for k, v in campi.items():
        corpo.write(f'--{confine}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode())
    corpo.write(f'--{confine}\r\nContent-Disposition: form-data; name="file"; filename="a.wav"\r\n'
                f'Content-Type: audio/wav\r\n\r\n'.encode())
    corpo.write(wav(pcm)); corpo.write(f"\r\n--{confine}--\r\n".encode())
    req = urllib.request.Request(f"http://127.0.0.1:{PORTA_WHISPER}/inference", data=corpo.getvalue(),
                                 headers={"Content-Type": f"multipart/form-data; boundary={confine}"})
    with lock, urllib.request.urlopen(req, timeout=300) as r:
        return json.loads(r.read().decode("utf-8")).get("text", "").strip()


class Gestore(BaseHTTPRequestHandler):
    def _json(self, code, obj):
        b = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)

    def do_GET(self):
        if self.path == "/stato":
            self._json(200, {"ok": True, "modello": os.path.basename(MODELLO)})
        else:
            self._json(404, {"errore": "?"})

    def do_POST(self):
        if self.path != "/trascrivi":
            return self._json(404, {"errore": "?"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > MAX_BYTES:
            return self._json(413, {"errore": "blocco troppo grande"})
        pcm = self.rfile.read(n)
        try:
            self._json(200, {"testo": trascrivi(pcm)})
        except Exception as e:
            self._json(503, {"errore": str(e)})

    def log_message(self, *a):  # niente log: il testo non deve finire su disco
        pass


def main():
    w = avvia_whisper()
    for _ in range(120):  # il modello si carica in qualche secondo
        try:
            urllib.request.urlopen(f"http://127.0.0.1:{PORTA_WHISPER}/", timeout=1); break
        except Exception:
            if w.poll() is not None:
                sys.exit("whisper-server si è fermato")
            time.sleep(1)
    # Con il Mac attaccato alla corrente niente stop automatico, così il telefono lo trova (-s vale solo in carica;
    # a batteria il Mac va in stop come sempre). Finisce da solo quando si ferma questo programma.
    sveglio = subprocess.Popen(["/usr/bin/caffeinate", "-s", "-w", str(os.getpid())],
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    bonjour = subprocess.Popen(["/usr/bin/dns-sd", "-R", "Lifelog", "_lifelog._tcp", "local", str(PORTA)],
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(CERT, CHIAVE)
    srv = ThreadingHTTPServer(("0.0.0.0", PORTA), Gestore)
    srv.socket = ctx.wrap_socket(srv.socket, server_side=True)
    try:
        srv.serve_forever()
    finally:
        bonjour.terminate(); w.terminate(); sveglio.terminate()


if __name__ == "__main__":
    main()
