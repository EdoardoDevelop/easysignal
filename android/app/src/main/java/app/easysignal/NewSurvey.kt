package app.easysignal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val NInk = Color(0xFFE8EEF5)
private val NMuted = Color(0xFF8FA3B8)
private val NOk = Color(0xFF34D399)
private val NWarn = Color(0xFFFACC15)
private val NBad = Color(0xFFEF4444)

/**
 * "Nuovo rilievo": nome, rete che verrà misurata, controlli prima di partire, consiglio sul punto
 * di partenza, prove di latenza/velocità. Da qui si può anche riprendere un rilievo salvato.
 */
@Composable
fun NewSurveyDialog(vm: MeasureViewModel, arSupported: Boolean, camOk: Boolean, stepsOk: Boolean, onDismiss: () -> Unit) {
    val wifi by vm.monitor.state.collectAsStateWithLifecycle()
    val saved by vm.saved.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf(vm.store.defaultName(System.currentTimeMillis())) }
    var latency by remember { mutableStateOf(true) }
    var walls by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf(vm.speedTester.downloadUrl) }
    var host by remember { mutableStateOf(vm.speedTester.internetHost) }
    var resumeMenu by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.monitor.refreshEnvironment() }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.92f), shape = RoundedCornerShape(20.dp), color = Color(0xFF12233A)) {
            Column(Modifier.padding(18.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Nuovo rilievo", color = NInk, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(name, { name = it }, label = { Text("Nome (es. Casa · piano terra)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                Section("Rete che verrà misurata")
                val l = wifi.link
                if (l != null) {
                    Text("${l.ssid} · ${bandOf(l.frequencyMhz)} canale ${channelOf(l.frequencyMhz)} · ${l.rssi} dBm", color = rssiColor(l.rssi), fontSize = 14.sp)
                    Text("La mappa di calore usa la rete a cui è connesso il telefono. Le altre reti vengono comunque registrate dalle scansioni.",
                        color = NMuted, fontSize = 12.sp)
                } else {
                    Text("Il telefono non è connesso a nessuna rete Wi-Fi: verranno registrate solo le scansioni dei dintorni.", color = NWarn, fontSize = 13.sp)
                }

                Section("Prima di partire")
                CheckRow(wifi.locationEnabled, "Localizzazione attiva", "Android la richiede per leggere il Wi-Fi.")
                CheckRow(wifi.throttleEnabled != true, "Limitazione scansioni disattivata",
                    if (wifi.throttleEnabled == true) "Opzioni sviluppatore → \"Limitazione scansione Wi-Fi\": spegnila, altrimenti 4 scansioni ogni 2 minuti." else "Scansione completa ogni ~6 s.", warn = true)
                CheckRow(arSupported && camOk, "Tracciamento AR",
                    when { !arSupported -> "Non supportato: si useranno solo i passi."; !camOk -> "Serve il permesso fotocamera."; else -> "Tieni la fotocamera libera e l'ambiente illuminato." }, warn = true)
                CheckRow(stepsOk, "Contapassi", if (stepsOk) "Usato quando l'AR non è affidabile." else "Serve il permesso \"Attività fisica\".", warn = true)

                Section("Punto di partenza")
                Box(Modifier.fillMaxWidth().background(Color(0xFF0F1E33), RoundedCornerShape(12.dp)).padding(12.dp)) {
                    Text("Mettiti in un punto facile da ritrovare (la porta d'ingresso, un angolo, accanto al router). " +
                        "Lì comincia la mappa: se poi riprendi il rilievo o correggi la posizione, saprai dove sei. " +
                        "Tieni il telefono davanti a te, verticale, e cammina a passo lento.", color = NInk, fontSize = 13.sp)
                }

                Section("Prove aggiuntive")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Latenza continua", color = NInk, fontSize = 14.sp)
                        Text("Ping al router e a internet ogni 2 s, in ogni punto.", color = NMuted, fontSize = 12.sp)
                    }
                    Switch(latency, { latency = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Bozza della pianta (muri)", color = NInk, fontSize = 14.sp)
                        Text("L'AR riconosce i muri che inquadri e li disegna sulla mappa. Funziona meglio su muri con quadri, mobili o texture; quelli bianchi e lisci spesso non li vede. Non cambia la posizione.",
                            color = NMuted, fontSize = 12.sp)
                    }
                    Switch(walls, { walls = it })
                }
                Text("La velocità di download si misura a richiesta, con il pulsante \"⚡ Velocità qui\" durante il rilievo.", color = NMuted, fontSize = 12.sp)
                TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Nascondi impostazioni" else "Impostazioni prove") }
                if (advanced) {
                    OutlinedTextField(url, { url = it }, label = { Text("File per la prova di download") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("Predefinito: server Cloudflare (misura Wi-Fi + linea internet). Per misurare solo il Wi-Fi usa un file grande su un PC o NAS della rete, es. http://192.168.1.10/test.bin",
                        color = NMuted, fontSize = 11.5.sp)
                    OutlinedTextField(host, { host = it }, label = { Text("Indirizzo per il ping internet") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }

                Spacer(Modifier.height(4.dp))
                Button(onClick = {
                    vm.speedTester.downloadUrl = url; vm.speedTester.internetHost = host
                    vm.startSurvey(name, latency, walls); onDismiss()
                }, modifier = Modifier.fillMaxWidth()) { Text("Avvia rilievo") }

                if (saved.isNotEmpty()) Box {
                    OutlinedButton(onClick = { resumeMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("Oppure riprendi un rilievo salvato…") }
                    DropdownMenu(expanded = resumeMenu, onDismissRequest = { resumeMenu = false }) {
                        for (m in saved.take(15)) DropdownMenuItem(
                            text = { Text(m.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            onClick = {
                                resumeMenu = false
                                vm.speedTester.downloadUrl = url; vm.speedTester.internetHost = host
                                vm.resumeSurvey(m.id, latency); onDismiss()
                            },
                        )
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Annulla") }
            }
        }
    }
}

@Composable private fun Section(t: String) = Text(t, color = NOk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun CheckRow(ok: Boolean, title: String, sub: String, warn: Boolean = false) {
    Row(verticalAlignment = Alignment.Top) {
        Text(if (ok) "✔" else if (warn) "▲" else "✕", color = if (ok) NOk else if (warn) NWarn else NBad, modifier = Modifier.width(24.dp))
        Column {
            Text(title, color = NInk, fontSize = 14.sp)
            Text(sub, color = NMuted, fontSize = 12.sp)
        }
    }
}
