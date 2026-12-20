# Passaggio di consegne — EasySignal

Aggiornato al **20 dicembre 2026**. Regole di lavoro, comandi e architettura: [CLAUDE.md](../CLAUDE.md).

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

## Cosa è verificato e cosa no

Verificato sul telefono (20/12/2026):
- l'archivio importa il rilievo di prova con i valori giusti (32,2 m, 25 misure, 16 AP);
- Mappa, Reti e Canali si aprono e mostrano dati coerenti;
- CSV, JPG e PDF vengono creati e sono corretti (controllati a vista);
- `cargo test -p easysignal-core`: 6 test superati.

**Da provare sul campo, serve l'utente:**
- anti-salto al buio e davanti a un muro: la soglia di 25 punti va tarata guardando la pillola "punti";
- calibrazione del passo (pillola "passo … ✓");
- ⌖ Correggi, modalità solo passi;
- finestra del nome dopo "Ferma", rinomina, eliminazione, menu di condivisione.

## Misure reali utili (POCO F8 Pro)

- RSSI dell'AP connesso: letto ogni 250 ms, ma il valore cambia solo ogni ~2,4 s.
- Scansione completa: ~6,3 s anche con la limitazione di Android disattivata. Età dei risultati fino a ~6 s
  (in media ~4,3 s in 2,4 GHz, ~1,3 s in 5 GHz): per questo ogni misura usa l'ora in cui è stata presa.
- Camminata di prova: 32 m in 60 s, 100% AR, andata e ritorno sovrapposti.
- In casa dell'utente il segnale è quasi ovunque ≥ −55 dBm: per questo la scala arriva a −30.

## Prossimi passi (in ordine proposto)

1. **Commit** del lavoro sopra su un branch + PR.
2. **Prova sul campo** delle funzioni non verificate; tarare `MIN_FEATURES` e le altre soglie in `PositionEngine`.
3. **Pianta opzionale**: importare foto o PDF, allinearla al percorso (trascina, ingrandisci, ruota), calore sopra la pianta.
   Schermata già disegnata in `docs/design/schermate.html` ("Allinea la pianta").
4. **Flusso "Nuovo rilievo"**: nome, rete da misurare, consiglio sul punto di partenza.
5. **Più piani** (pulsante manuale: il POCO non ha il barometro), **confronto prima/dopo** tra due rilievi,
   **posizione degli AP** sulla mappa, **riprendere un rilievo**.
6. **Test di velocità e latenza** punto per punto.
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
