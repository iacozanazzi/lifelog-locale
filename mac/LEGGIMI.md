# Trascrizione sul Mac

Quando il Mac è acceso e sulla stessa Wi-Fi del telefono, l'app manda i pezzi da trascrivere al Mac
invece di aspettare la carica. Il Mac usa Whisper large-v3-turbo con la GPU (Metal).

- L'audio va solo al Mac, cifrato (HTTPS). Il telefono accetta solo il certificato di questo Mac:
  la sua impronta sta in `lifelog-dati/mac.json`. Niente cloud, nessun audio salvato sul Mac.
- Con il Mac attaccato alla corrente non va in stop da solo (caffeinate -s); a batteria sì, e il coperchio chiuso lo addormenta sempre.
- Si avvia da solo all'accesso (launchd, `~/Library/LaunchAgents/it.iaco.lifelog.mac.plist`).
- Installare o aggiornare: `./installa.sh` (stampa l'impronta da mettere in `mac.json`).
- Togliere: `launchctl bootout gui/$(id -u)/it.iaco.lifelog.mac` e cancellare il plist e
  `~/Library/Application Support/Lifelog`.
- Facoltativo: `~/Library/Application Support/Lifelog/vocabolario.txt` con nomi propri (Seral, Rosa…)
  aiuta Whisper a scriverli giusti.
