# CLAUDE.md — EasySignal

App per il rilievo della copertura Wi-Fi camminando, con mappa di calore. Nucleo in Rust, app Android in Kotlin + Jetpack Compose.
Stato attuale e prossimi passi: [docs/HANDOFF.md](docs/HANDOFF.md). Leggilo all'inizio di ogni sessione.

## Regole di lavoro

- **Lingua**: rispondi in italiano. Commenti nel codice, testi dell'interfaccia, messaggi di commit e PR in italiano.
- **Progettare prima di costruire**: se la richiesta è un'idea o una nuova funzione grande, proponi e discuti prima di scrivere codice, salvo che l'utente chieda esplicitamente di farla.
- **Principio non negoziabile**: la posizione non dipende mai dal segnale Wi-Fi. La danno AR, passi e correzioni manuali. Un segnale assente è un dato ("nessuna copertura"), non un errore.
- **La pianta è facoltativa**: nessuna funzione deve richiederla.
- Spiega i risultati in modo semplice: l'utente è un tecnico di reti, non uno sviluppatore Android.
- Non mettere nei file SSID, BSSID, indirizzi o nomi delle reti dei clienti o dei vicini (anche dai CSV di prova).

## Comandi

Ambiente: Windows 11. Il JDK di sistema è Java 8, quindi per Gradle serve il JDK di Android Studio:

```bash
export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"     # Git Bash
cd android && ./gradlew assembleDebug --console=plain -q             # compila anche il nucleo Rust
```

```bash
cargo test -p easysignal-core         # test del nucleo (mappa di calore)
cargo check -p easysignal-ffi         # controllo del ponte JNI
cargo run -p easysignal-core --example heatmap_csv -- rilievo.csv griglia.txt   # mappa di calore da CSV, offline
```

Telefono di prova collegato via USB (adb in `%LOCALAPPDATA%/Android/Sdk/platform-tools/adb.exe`):

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb logcat -s EasySignal:* AndroidRuntime:E
adb shell run-as app.easysignal ls files/rilievi            # archivio dei rilievi
```

**HyperOS blocca i tocchi simulati** (`adb shell input tap` → SecurityException). Per provare le schermate dell'archivio
senza toccare il telefono, la versione di debug accetta comandi via intent (vedi `MainActivity.debugIntent`):

```bash
adb shell am start -S -n app.easysignal/.MainActivity --es apri <id>|ultimo --ei sezione 0|1|2 --es esporta csv|pdf|jpg
adb shell am start -f 0x20000000 -n app.easysignal/.MainActivity --es rilievo avvia|ap|velocita|ferma
adb shell am start -f 0x20000000 -n app.easysignal/.MainActivity --es rilievo riprendi --es id <id>
adb shell am start -f 0x20000000 -n app.easysignal/.MainActivity --ei scheda 0|1|2|3   # 3 = finestra Nuovo rilievo
adb shell am start -S -n app.easysignal/.MainActivity --es pianta_prova <id>     # pianta disegnata di prova
adb exec-out screencap -p > schermo.png
```

Con `-S` l'app riparte (l'intent arriva a onCreate); con `-f 0x20000000` (single top) arriva all'app già aperta senza
interrompere un rilievo. I file esportati finiscono in `cache/export`. Dopo le prove cancella i rilievi e le piante di prova.

Se Gradle resta fermo per minuti senza output: `./gradlew --stop` e ricompila.

## Architettura

```
core/          Rust: modello dati, heatmap.rs (IDW su celle da 0,25 m, NaN = non misurato) + 6 test
ffi-android/   cdylib JNI: Java_app_easysignal_NativeCore_heatmap → [x0, y0, cella, colonne, righe, valori…]
android/app/src/main/java/app/easysignal/
  Neu.kt               tema, componenti e icone dell'interfaccia
  RoomScan.kt          scansione degli ambienti (pavimento e ostacoli)
  MainActivity.kt      schede Misura / Rilievo / Salvati, permessi, comandi di debug
  MeasureViewModel.kt  stato condiviso: monitor Wi-Fi, motore di posizione, rilievo, archivio
  WifiMonitor.kt       RSSI dell'AP connesso ogni 250 ms + scansioni complete + Wi-Fi RTT
  SurveySession.kt     misure del rilievo agganciate al percorso PER ORA; writeCsv
  SurveyStore.kt       archivio files/rilievi/<id>.csv + <id>.json (nome, riassunto); lettura CSV per nome di colonna
  WifiAnalysis.kt      riassunti per AP, qualità, roaming, consigli sui canali
  ReportRenderer.kt    mappa e grafici canali su Bitmap (android.graphics): stessa immagine per app, JPG e PDF
  Exporter.kt          CSV / JPG / PDF (PdfDocument) + condivisione via FileProvider
  SurveyScreen.kt      rilievo dal vivo; NewSurvey.kt flusso "Nuovo rilievo"
  SavedScreen.kt       archivio e dettaglio (Mappa con Segna AP e allineamento pianta / Reti / Canali)
  SpeedTester.kt       latenza (ping router e internet) e prova di download, via rete Wi-Fi
  PlanImport.kt        pianta da immagine o PDF
  NativeCore.kt        caricamento libreria Rust
  position/            PositionEngine (AR + passi + correzione), ArTracker (ARCore), StepTracker, Barometer
```

Punti da conoscere prima di toccare il codice:
- **Tempo delle misure**: ogni misura ha l'istante in cui è stata presa (per le scansioni: arrivo − età del risultato). La posizione si calcola dal percorso con `PositionEngine.positionAt(t)`, così una correzione sposta anche le misure già fatte.
- **AR**: finché ARCore è in tracciamento si usano le sue coordinate, anche con pochi punti visibili (scartarlo
  per un calo momentaneo e riagganciarlo "da dove siamo" rovinava la precisione: provato sul campo il 20/12).
  Uno scatto tra due fotogrammi (> 0,35 m a > 2,5 m/s) si assorbe solo se i punti sono < 30 (buio, muro): con
  buona visibilità è ARCore che corregge la deriva e va accettato. Dopo una perdita si torna al riferimento AR se
  la nuova posizione è credibile. Soglie in `PositionEngine.companion`; il registro (`EasySignal`) scrive ogni evento.
- **Passo**: rilevato dall'accelerometro (picco e discesa, `StepTracker`): il sensore passi di HyperOS arriva in
  ritardo e a gruppi. Lunghezza con Weinberg (`stepK · escursione^¼`), calibrata dall'AR.
- **Scansione degli ambienti** (facoltativa, scelta nel Nuovo rilievo; sostituisce la vecchia bozza dei muri, inefficace sui muri
  bianchi): `ArTracker.RoomSampler` raccoglie i punti AR sul pavimento e gli ostacoli, `RoomScan.kt` li tiene su celle da 10 cm
  agganciate al percorso per ora (una correzione sposta anche loro). Salvata in `<id>_ambienti.txt`. Non tocca la posizione.
- **Punti AR** disegnati sull'anteprima da `PointRenderer` (stessa nuvola usata per contarli).
- **Torcia** (`ArTracker.updateTorch`): in automatico si accende quando ARCore segnala poca luce per 1 s, si spegne
  quando il sensore di luce frontale supera il doppio del valore all'accensione (minimo 15 lux) per 3 s.
- **Formato CSV**: colonne in `SurveySession.CSV_HEADER`. Se aggiungi colonne mettile in fondo: il lettore usa i nomi, quindi i file vecchi restano leggibili.
- **Stile** (`Neu.kt`, progetto Stitch "EasySignal AR Wi-Fi Tool"): tema chiaro neumorfico. Colori, ombre, pulsanti, selettori e icone
  stanno lì: non usare i componenti Material grezzi. Le liste mettono i margini in `contentPadding`, altrimenti le ombre si tagliano.
  I colori di mappe, JPG e PDF sono in `ReportRenderer`. Percorso: ardesia con AR, viola con i soli passi.
- **Scala colori**: `HEAT_STOPS` / `HEAT_COLORS` in SurveyScreen.kt, da −90 a −30 dBm. Le altre grandezze (latenza, velocità)
  passano da `HeatScale.toPseudo` in ReportRenderer.kt e usano la stessa tavolozza.
- **Riprese**: due punti del percorso a più di `SurveyStore.GAP_MS` (10 s) non vengono uniti da una linea.
- **Release**: `./gradlew assembleRelease` firma solo se esiste `keystore.properties` (fuori da git) o `EASYSIGNAL_KEYSTORE_PROPS`.
- Il thread principale possiede `PositionEngine`: i callback di sensori e AR passano da `viewModelScope.launch(Dispatchers.Main)`.

## Build e versioni

AGP 8.13.2, Gradle 8.14.3, Kotlin 2.2.10, Compose BOM 2025.08.00, compileSdk/targetSdk 36, minSdk 26, ARCore 1.50.0, NDK 27.0.12077973.
Solo `arm64-v8a`. Il task Gradle `buildRust` chiama `cargo build --target aarch64-linux-android --release` con il linker dell'NDK
e copia la `.so` in `build/rustJniLibs`. `android/local.properties` (percorso SDK) non va committato.

## Git

- Lavora su un branch per ogni funzione e apri una PR verso `main` (repo privato su GitHub).
- Commit e push solo quando l'utente lo chiede.
