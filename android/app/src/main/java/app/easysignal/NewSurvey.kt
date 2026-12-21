package app.easysignal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle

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
    var rooms by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf(vm.speedTester.downloadUrl) }
    var host by remember { mutableStateOf(vm.speedTester.internetHost) }
    var resumeMenu by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.monitor.refreshEnvironment() }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.95f).fillMaxHeight(0.93f), shape = RoundedCornerShape(24.dp), color = Neu.Surface) {
            Column {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Nuovo rilievo", color = Neu.Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    NeuIconButton(Ico.Close, "Chiudi", onDismiss)
                }
                // margini dopo lo scorrimento: così le ombre delle schede non vengono tagliate
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                NeuField(name, { name = it }, "Nome del rilievo")

                val l = wifi.link
                NeuCard {
                    Text("Rete che verrà misurata", color = Neu.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    if (l != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.size(44.dp).neuInset(RoundedCornerShape(12.dp), 2.dp), contentAlignment = Alignment.Center) { Icon(Ico.Wifi, null, Modifier.size(24.dp), tint = Neu.Accent) }
                            Column(Modifier.weight(1f)) {
                                Text(l.ssid, color = Neu.Ink, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                MonoText("${bandOf(l.frequencyMhz)} · canale ${channelOf(l.frequencyMhz)}")
                            }
                            MonoText("${l.rssi} dBm", rssiColor(l.rssi), 15)
                        }
                        Text("La mappa di calore usa questa rete. Le altre vengono comunque registrate dalle scansioni.", color = Neu.Muted, fontSize = 12.sp, lineHeight = 16.sp)
                    } else {
                        Text("Il telefono non è connesso a nessuna rete Wi-Fi: verranno registrate solo le scansioni dei dintorni.", color = Neu.Warn, fontSize = 13.sp)
                    }
                }

                NeuCard(gap = 10.dp) {
                    Text("Prima di partire", color = Neu.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    CheckRow(wifi.locationEnabled, "Localizzazione attiva", "Android la richiede per leggere il Wi-Fi.")
                    CheckRow(wifi.throttleEnabled != true, "Limitazione scansioni disattivata",
                        if (wifi.throttleEnabled == true) "Opzioni sviluppatore → \"Limitazione scansione Wi-Fi\": spegnila, altrimenti 4 scansioni ogni 2 minuti." else "Scansione completa ogni ~6 s.", warn = true)
                    CheckRow(arSupported && camOk, "Tracciamento AR",
                        when { !arSupported -> "Non supportato: si useranno solo i passi."; !camOk -> "Serve il permesso fotocamera."; else -> "Tieni la fotocamera libera e l'ambiente illuminato." }, warn = true)
                    CheckRow(stepsOk, "Contapassi", if (stepsOk) "Usato quando l'AR non è affidabile." else "Serve il permesso \"Attività fisica\".", warn = true)
                }

                NeuCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Ico.Compass, null, Modifier.size(22.dp), tint = Neu.Accent)
                        Text("Punto di partenza", color = Neu.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Text("Mettiti in un punto facile da ritrovare (la porta d'ingresso, un angolo, accanto al router). " +
                        "Lì comincia la mappa: se poi riprendi il rilievo o correggi la posizione, saprai dove sei. " +
                        "Tieni il telefono davanti a te, verticale, e cammina a passo lento.", color = Neu.Muted, fontSize = 13.sp, lineHeight = 18.sp)
                }

                NeuCard(gap = 10.dp) {
                    Text("Prove aggiuntive", color = Neu.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    OptionRow("Latenza continua", "Ping al router e a internet ogni 2 s, in ogni punto.", latency) { latency = it }
                    OptionRow("Scansione degli ambienti", "L'AR registra il pavimento e gli ostacoli che inquadri: sulla mappa compare la forma degli ambienti. " +
                        "Tieni il telefono un po' inclinato verso il basso. Non cambia la posizione.", rooms) { rooms = it }
                    Text("La velocità di download si misura a richiesta, con il pulsante \"Velocità qui\" durante il rilievo.", color = Neu.Muted, fontSize = 12.sp, lineHeight = 16.sp)
                    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Nascondi impostazioni" else "Impostazioni prove") }
                    if (advanced) {
                        NeuField(url, { url = it }, "File per la prova di download")
                        Text("Predefinito: server Cloudflare (misura Wi-Fi + linea internet). Per misurare solo il Wi-Fi usa un file grande su un PC o NAS della rete, es. http://192.168.1.10/test.bin",
                            color = Neu.Muted, fontSize = 12.sp, lineHeight = 16.sp)
                        NeuField(host, { host = it }, "Indirizzo per il ping internet")
                    }
                }

                if (saved.isNotEmpty()) Box {
                    NeuButton(onClick = { resumeMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("Riprendi un rilievo salvato") }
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
                }
                // sempre visibile, senza dover scorrere fino in fondo
                LiquidButton(onClick = {
                    vm.speedTester.downloadUrl = url; vm.speedTester.internetHost = host
                    vm.startSurvey(name, latency, rooms); onDismiss()
                }, modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 20.dp)) {
                    Icon(Ico.Play, null, Modifier.size(20.dp)); Text("Avvia rilievo", fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun OptionRow(title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Neu.Ink, fontSize = 14.5.sp)
            Text(sub, color = Neu.Muted, fontSize = 12.sp, lineHeight = 16.sp)
        }
        NeuSwitch(on, onChange, title)
    }
}

@Composable
private fun CheckRow(ok: Boolean, title: String, sub: String, warn: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(if (ok) Ico.Check else Ico.Alert, if (ok) "A posto" else "Da controllare", Modifier.size(22.dp), tint = if (ok) Neu.Ok else if (warn) Neu.Warn else Neu.Bad)
        Column {
            Text(title, color = Neu.Ink, fontSize = 14.5.sp)
            Text(sub, color = Neu.Muted, fontSize = 12.sp, lineHeight = 16.sp)
        }
    }
}
