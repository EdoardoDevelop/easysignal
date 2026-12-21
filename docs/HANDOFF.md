# Passaggio di consegne — EasySignal

Aggiornato al **21 dicembre 2026**. Regole di lavoro, comandi e architettura: [CLAUDE.md](../CLAUDE.md).

## Perché esiste

L'utente (tecnico di reti, azienda EasyTech) ha provato WiFiman Floor Plan di UniFi: quando il segnale spariva la scansione
si fermava e, alla ripresa, l'app non sapeva più dov'era e metteva i punti a caso. EasySignal risolve proprio questo:
**la posizione viene da AR + passi + correzioni, mai dal Wi-Fi**, e la pianta non è obbligatoria.

## Decisioni già prese (non rimetterle in discussione senza motivo)

| Tema | Decisione |
|---|---|
| Piattaforma | Android come APK (un PWA non può leggere il Wi-Fi). Windows più avanti, per analisi e report |
| Linguaggi | Nucleo Rust condiviso (`core/`), app Kotlin + Compose, ponte JNI (`ffi-android/`) |
| Nome e logo | EasySignal; logo "A · Percorso" (`docs/brand/logo.svg`), icona Android già generata |
| Telefono di prova | POCO F8 Pro (HyperOS): ARCore e Depth API sì; **niente barometro, niente Wi-Fi RTT** |
| Scala colori | da −90 (rosso) a −30 dBm (azzurro); vuoto = non misurato |
| Mappa di calore | IDW sul nucleo Rust, solo entro 1,5 m da una misura |

## Cosa c'è (stato del codice)

Su `main` (PR #1 unita): prototipo di misura, posizione AR + passi, mappa di calore, icona.

**Non ancora committato** su `main` (tutto compila ed è installato sul telefono):
1. **Anti-salto della posizione**: l'AR si scarta se vede pochi punti (buio, muro vicino) o si muove più di quanto permettano
   i passi (il tratto sbagliato viene tolto); riaggancio dopo 1,2 s di AR buono; salti istantanei assorbiti; riaggancio dopo pause.
   Pillola "punti N" e avviso "AR incerto".
2. **Sensori**: lunghezza del passo adattiva (Weinberg) calibrata dall'AR; barometro per i piani; misure Wi-Fi RTT.
   Sul POCO funziona solo il passo: barometro e RTT si attivano sui telefoni che li hanno.
3. **Dati Wi-Fi più ricchi**: larghezza canale, frequenza centrale, standard (Wi-Fi 4–7), sicurezza, velocità di collegamento.
4. **Archivio "Salvati"**: salvataggio automatico su "Ferma", finestra per il nome, rinomina, eliminazione con conferma.
   Importa i rilievi delle versioni precedenti.
5. **Dettaglio rilievo**:
   - Mappa: calore della rete connessa o di qualunque AP, zoom, barra di qualità.
   - Reti Wi-Fi: "Rete connessa" e "Scansione ambiente", filtri per banda, raggruppamento per rete; RTT se presente.
   - Canali: grafici per banda, AP per canale, canale consigliato (avviso DFS).
6. **Esportazioni**: CSV, JPG (mappa 2160 px), PDF di 3 pagine (riassunto + mappa, canali, tabella AP).
7. **Comandi di debug** via intent per provare l'archivio senza toccare lo schermo (HyperOS blocca `input tap`).

### Aggiunto il 20/12/2026 sera (branch `feat/archivio-rilievo-completo`)
- **Nuovo rilievo**: nome, rete misurata, controlli prima di partire, consiglio sul punto di partenza, latenza on/off,
  impostazioni della prova di download (URL, host del ping). Da lì si può anche riprendere un rilievo.
- **Riprendere un rilievo**: dal dettaglio ("Riprendi") o dal Nuovo rilievo. Misure vecchie conservate, stesso file;
  si chiede di tornare al punto finale o di toccare dove si è. Nessuna linea tra le sessioni (pausa > 10 s).
- **AP sulla mappa**: "📍 AP qui" durante il rilievo, "Segna AP" toccando la mappa dopo; stima automatica
  (media pesata dei 6 punti più forti) per gli AP connessi e per l'AP scelto. In mappa, PDF e JPG.
- **Latenza e velocità**: ping a router e internet ogni 2 s; "⚡ Velocità qui" (download ≤ 5 s, default Cloudflare).
  Mappe di calore con scale proprie (latenza, download, velocità di collegamento) e riepilogo nel PDF.
- **Pianta opzionale**: immagine o PDF, allineata con le dita (sposta, ingrandisci, ruota) e trasparenza;
  salvata come `<id>_pianta.png` + posizione nel `.json`; sotto la mappa in app, PDF e JPG e sulla mappa dal vivo se si riprende.
- **Release**: firma letta da `keystore.properties` fuori dal repository (vedi `android/app/build.gradle.kts`).

### Versione 0.2.7 (21/12, branch `feat/ambienti-nuovo-aspetto`, pre-release su GitHub)
- **Scansione degli ambienti** al posto della bozza dei muri della 0.2.6 (i muri bianchi non vengono visti e i mobili
  sembravano muri): pavimento e ostacoli su celle da 10 cm. Da provare con un giro vero: scansione, archivio, esportazioni.
- **Nuovo aspetto** neumorfico chiaro dal progetto Stitch, con barra di navigazione in basso. Guardate sul telefono: Misura,
  Rilievo, Nuovo rilievo, Salvati, dettaglio (Mappa, Reti, Canali). Da guardare: PDF/JPG esportati, Segna AP, allineamento pianta.
- L'utente non vuole il report scritto con l'IA.

### Correzioni dopo le prove sul campo (20/12 sera, versioni 0.2.1–0.2.5, branch `fix/precisione-ar-torcia`)
- Il controllo anti-salto della 0.2.0 (punti < 25, movimento incoerente con i passi) staccava l'AR di continuo e lo
  riagganciava "da dove siamo": con i passi a 0 ogni distacco perdeva metri. Tornati al comportamento del prototipo
  (coordinate ARCore sempre) più l'assorbimento dei soli scatti con pochi punti.
- Passi dall'accelerometro; torcia automatica con pulsante 🔦 (auto / accesa / spenta).
- Prova finale (0.2.5): andata e ritorno sovrapposti, arrivo a ~1 m dalla partenza su ~25–30 m; l'errore viene
  dal tratto buio (1–3 lux) con la torcia spenta a mano. Da rifare con la torcia su "auto".

## Cosa è verificato e cosa no

Verificato sul telefono (20/12/2026):
- l'archivio importa il rilievo di prova con i valori giusti (32,2 m, 25 misure, 16 AP);
- Mappa, Reti e Canali si aprono e mostrano dati coerenti;
- CSV, JPG e PDF vengono creati e sono corretti (controllati a vista);
- `cargo test -p easysignal-core`: 6 test superati.

Verificato con i comandi di debug (20/12 sera): rilievo con latenza (router 8–26 ms, internet 37–40 ms),
download 39,7 Mbit/s, AP segnato, salvataggio con il nome scelto, ripresa sullo stesso file, pianta di prova
e AP stimato in app e nel PDF.

Prova di carico (20/12): rilievo sintetico da 300 m², 30 min, 18.000 punti, 7.150 scansioni, 25 AP.
Dettaglio ed esportazioni ~2 s; mappa dal vivo dopo la ripresa da 61 ms a 15 ms per fotogramma
(percorso già fatto disegnato in un'immagine, si ridisegna solo la coda; vedi `buildPathCache` in SurveyScreen.kt).

**Release**: v0.2.0 pubblicata su GitHub. Chiave in `%USERPROFILE%\.easysignal\` (jks + keystore.properties),
copia di keystore.properties in `android/` (ignorata da git). Senza quella chiave non si possono pubblicare aggiornamenti.
L'APK di debug e quello di release hanno firme diverse: per passare dall'uno all'altro va disinstallata l'app (si perde l'archivio).

**Da provare sul campo, serve l'utente:**
- anti-salto al buio e davanti a un muro: la soglia di 25 punti va tarata guardando la pillola "punti";
- calibrazione del passo (pillola "passo … ✓");
- ⌖ Correggi, modalità solo passi;
- finestra del nome dopo "Ferma", rinomina, eliminazione, menu di condivisione;
- gesti di allineamento della pianta con una pianta vera, "Segna AP" toccando la mappa, scelta del file pianta.

## Misure reali utili (POCO F8 Pro)

- RSSI dell'AP connesso: letto ogni 250 ms, ma il valore cambia solo ogni ~2,4 s.
- Scansione completa: ~6,3 s anche con la limitazione di Android disattivata. Età dei risultati fino a ~6 s
  (in media ~4,3 s in 2,4 GHz, ~1,3 s in 5 GHz): per questo ogni misura usa l'ora in cui è stata presa.
- Camminata di prova: 32 m in 60 s, 100% AR, andata e ritorno sovrapposti.
- In casa dell'utente il segnale è quasi ovunque ≥ −55 dBm: per questo la scala arriva a −30.

## Prossimi passi (in ordine proposto)

1. **Commit** del lavoro sopra su un branch + PR.
2. **Prova sul campo** delle funzioni non verificate; tarare `MIN_FEATURES` e le altre soglie in `PositionEngine`.
3. **Più piani** (pulsante manuale: il POCO non ha il barometro) e **confronto prima/dopo** tra due rilievi.
4. Pianta "prima" del rilievo (oggi si aggiunge dopo, o la si ritrova riprendendo un rilievo).
5. Prova di upload e prova verso un server locale (iperf) per misurare solo il Wi-Fi.
7. Rifiniture: impostazioni (soglie, passo manuale), bordi della mappa più morbidi (oggi a scalini di 25 cm),
   grafica come nei mockup, messaggi d'errore, test automatici per `PositionEngine` e `SurveyStore`.
8. Pubblicazione: build release firmata (chiave da conservare), informativa privacy (posizione e fotocamera),
   Play Store oppure APK interno.
9. App Windows (Rust) per analisi e report.

## Trappole note

- Gradle fallisce se `JAVA_HOME` punta al Java 8 di sistema: usare il jbr di Android Studio.
- HyperOS: per installare via USB serve "Installa tramite USB" nelle Opzioni sviluppatore; i tocchi via adb sono bloccati.
- I file presi con `adb shell ls` hanno `\r` in fondo al nome su Windows: togli il ritorno a capo prima di usarli nei comandi.
- La richiesta di permesso "dispositivi Wi-Fi vicini" (Android 13+, per RTT) blocca l'app finché l'utente non risponde.
- I rilievi fatti prima del 20/12/2026 sera non hanno standard, sicurezza e larghezza: compaiono come "–" e "20 MHz".
