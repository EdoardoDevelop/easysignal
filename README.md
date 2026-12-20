<p align="center"><img src="docs/brand/logo.svg" width="112" alt="EasySignal"></p>

# EasySignal

Rilievo della copertura Wi-Fi camminando, con mappa di calore. **La pianta è facoltativa.**

> Stato: **prototipo avanzato**. L'app Android misura il Wi-Fi, segue la posizione (ARCore + contapassi,
> correzione a tocco), disegna la mappa di calore calcolata dal nucleo Rust, salva i rilievi in un archivio,
> analizza reti e canali ed esporta in CSV, PDF e JPG. Stato dettagliato e prossimi passi: [docs/HANDOFF.md](docs/HANDOFF.md).

## Compilare l'app Android

Servono Android SDK + NDK 27, Rust con il target `aarch64-linux-android` (`rustup target add aarch64-linux-android`)
e il JDK di Android Studio. Gradle compila da solo il nucleo Rust prima dell'app:

```
cd android
./gradlew assembleDebug
```

## Il principio

**La posizione non dipende mai dal segnale.** La danno i sensori del telefono (AR + contapassi) e le tue correzioni, mai il Wi-Fi.
Se il segnale sparisce, il rilievo continua e quel punto viene registrato come "nessuna copertura", nel posto giusto.
È proprio il caso in cui altre app (per esempio WiFiman Floor Plan) si perdono e posizionano i punti a caso.

## Decisioni prese

| Tema | Decisione |
|---|---|
| Piattaforma principale | **Android** (APK, non PWA: il browser non può leggere il Wi-Fi) |
| Piattaforma secondaria | Windows, per analisi, confronti e report (in seguito) |
| Linguaggi | Nucleo in **Rust** (`core/`), app Android in Kotlin + Jetpack Compose che usa il nucleo via JNI |
| Posizione | Automatica (ARCore + passi), solo passi, oppure **solo stanze** (nessuna mappa) |
| Pianta | Facoltativa: si aggiunge prima, durante o dopo, e si allinea ai punti |
| Mappa di calore | Calcolata solo vicino ai punti misurati; altrove "non misurato" (grigio) |
| Dati | Salvati sempre tutti gli AP visti, con posizione e fonte della posizione |
| Logo | **A · Percorso**: passi tratteggiati verso l'AP, onde nei colori della mappa di calore ([logo.svg](docs/brand/logo.svg)) |

## Vincoli di Android da gestire

- **Limitazione scansioni**: 4 scansioni complete ogni 2 minuti. Si disattiva in Opzioni sviluppatore → "Limitazione scansione Wi-Fi". L'app lo rileva e guida l'utente.
- L'RSSI dell'AP connesso si legge senza limiti, ma sul POCO F8 Pro il valore cambia solo ogni ~2,4 s; una scansione completa dura ~6 s anche senza limitazione (prova del 20/12/2026). Per questo ogni misura viene agganciata al percorso tramite l'ora in cui è stata presa.
- Servono il permesso di posizione e la localizzazione attiva.

## Struttura

```
core/            nucleo Rust condiviso (modello dati, mappa di calore)
ffi-android/     collegamento JNI tra il nucleo Rust e l'app Android
android/         app Android: misura, posizione AR + passi, mappa di calore, archivio, esportazioni
tools/icon/      generatore dell'icona Android dal logo
docs/design/     schermate: apri schermate.html nel browser
docs/brand/      logo e colori: apri logo.html nel browser
```

## Documenti di progetto

- [Passaggio di consegne: stato e prossimi passi](docs/HANDOFF.md)
- [Istruzioni per Claude Code](CLAUDE.md)
- [Schermate Android](docs/design/schermate.html)
- [Logo e colori](docs/brand/logo.html)
