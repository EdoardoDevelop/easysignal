package app.easysignal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.innerShadow
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Stile "neumorfico liquido" chiaro (progetto Stitch "EasySignal AR Wi-Fi Tool"): superfici dello stesso colore
 * dello sfondo che sporgono o rientrano con una doppia ombra, controlli attivi celesti e lucidi.
 * Tutti i colori dell'interfaccia stanno qui; quelli di mappa e PDF in [ReportRenderer].
 */
object Neu {
    val Surface = Color(0xFFE8EEF2)
    val Recessed = Color(0xFFDCE4EA)
    val ShadowDark = Color(0xFFC3CCD4)
    val Outline = Color(0xFFC3CCD4)
    val Ink = Color(0xFF3F4E59)
    val Muted = Color(0xFF576773)
    val Primary = Color(0xFF4DB8E8)
    val OnPrimary = Color(0xFF072838)
    val OnPill = Color(0xFF0A3C52)
    /** Celeste scuro: per testi e icone (il celeste pieno non si legge sul chiaro). */
    val Accent = Color(0xFF0369A1)
    val Ok = Color(0xFF047857)
    val Warn = Color(0xFF92400E)
    val Bad = Color(0xFFB91C1C)
    /** Tratti fatti con i soli passi: viola, perché non è un colore della scala del segnale. */
    val Steps = Color(0xFF7C3AED)

    val Card = RoundedCornerShape(16.dp)
    val Btn = RoundedCornerShape(20.dp)

    val Scheme = lightColorScheme(
        primary = Accent, onPrimary = Color.White, primaryContainer = Color(0xFFD3EFFB), onPrimaryContainer = OnPill,
        background = Surface, onBackground = Ink, surface = Surface, onSurface = Ink, onSurfaceVariant = Muted,
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFEDF2F5), surfaceContainer = Color(0xFFEDF2F5),
        surfaceContainerHigh = Color(0xFFEDF2F5), surfaceContainerHighest = Recessed, surfaceVariant = Recessed,
        outline = Color(0xFF8796A2), outlineVariant = Color(0xFFD4DCE3), error = Bad,
    )
}

/** Superficie che sporge. */
fun Modifier.neuRaised(shape: Shape = Neu.Card, d: Dp = 6.dp): Modifier = this
    .dropShadow(shape, Shadow(radius = d * 2, color = Neu.ShadowDark, offset = DpOffset(d, d)))
    .dropShadow(shape, Shadow(radius = d * 2, color = Color.White, offset = DpOffset(-d, -d)))
    .background(Neu.Surface, shape)

/** Superficie che rientra (campi, binari dei selettori, mappa, stato premuto). */
fun Modifier.neuInset(shape: Shape = Neu.Card, d: Dp = 3.dp, color: Color = Neu.Recessed): Modifier = this
    .background(color, shape)
    .innerShadow(shape, Shadow(radius = d * 2.5f, color = Neu.ShadowDark, offset = DpOffset(d, d)))
    .innerShadow(shape, Shadow(radius = d * 2.5f, color = Color.White, offset = DpOffset(-d, -d)))

/** Pillola attiva: celeste chiaro con riflesso in alto. */
private fun Modifier.liquidPill(shape: Shape): Modifier = this
    .dropShadow(shape, Shadow(radius = 8.dp, color = Neu.ShadowDark, offset = DpOffset(3.dp, 3.dp)))
    .background(Brush.verticalGradient(listOf(Color(0xFFD3EFFB), Color(0xFFB8E4F7))), shape)
    .innerShadow(shape, Shadow(radius = 1.dp, color = Color.White.copy(alpha = .8f), offset = DpOffset(0.dp, 1.dp)))

@Composable
private fun PressBox(
    onClick: () -> Unit, modifier: Modifier, enabled: Boolean, shape: Shape, padding: PaddingValues, color: Color,
    look: (Boolean) -> Modifier, content: @Composable RowScope.() -> Unit,
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    Row(
        modifier.heightIn(min = 48.dp).scale(if (pressed) .98f else 1f)
            // disattivato: piatto, senza ombre
            .then(if (enabled) look(pressed) else Modifier.background(Neu.Recessed.copy(alpha = .6f), shape)).clip(shape)
            .clickable(src, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(padding),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) color else Neu.Muted.copy(alpha = .6f)) {
            ProvideTextStyle(TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)) { content() }
        }
    }
}

private val BtnPad = PaddingValues(horizontal = 14.dp)

/** Pulsante principale, celeste e lucido. */
@Composable
fun LiquidButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, contentPadding: PaddingValues = BtnPad, content: @Composable RowScope.() -> Unit) =
    PressBox(onClick, modifier, enabled, Neu.Btn, contentPadding, Neu.OnPrimary, { pressed ->
        val fill = Brush.verticalGradient(listOf(Color(0xFF74CDF3), Neu.Primary))
        if (pressed) Modifier.background(fill, Neu.Btn)
            .innerShadow(Neu.Btn, Shadow(radius = 8.dp, color = Neu.OnPrimary.copy(alpha = .35f), offset = DpOffset(3.dp, 3.dp)))
        else Modifier.neuRaised(Neu.Btn, 5.dp).background(fill, Neu.Btn)
            .innerShadow(Neu.Btn, Shadow(radius = 2.dp, color = Color.White.copy(alpha = .7f), offset = DpOffset(0.dp, 1.5.dp)))
    }, content)

/** Pulsante secondario, in rilievo. */
@Composable
fun NeuButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, contentPadding: PaddingValues = BtnPad, content: @Composable RowScope.() -> Unit) =
    PressBox(onClick, modifier, enabled, Neu.Btn, contentPadding, Neu.Ink, { p -> if (p) Modifier.neuInset(Neu.Btn) else Modifier.neuRaised(Neu.Btn, 4.dp) }, content)

/** Pulsante tondo con icona. */
@Composable
fun NeuIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Neu.Ink) =
    PressBox(onClick, modifier.size(48.dp).semantics { contentDescription = description }, true, CircleShape, PaddingValues(0.dp), tint,
        { p -> if (p) Modifier.neuInset(CircleShape) else Modifier.neuRaised(CircleShape, 4.dp) }) { Icon(icon, null, Modifier.size(22.dp)) }

/** Filtro acceso/spento. */
@Composable
fun NeuChip(selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, label: @Composable () -> Unit) {
    val shape = CircleShape
    Box(
        modifier.height(44.dp).then(if (selected) Modifier.liquidPill(shape) else Modifier.neuRaised(shape, 3.dp)).clip(shape)
            .toggleable(selected, role = Role.Checkbox, onValueChange = { onClick() }).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (selected) Neu.OnPill else Neu.Muted) {
            ProvideTextStyle(TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium)) { label() }
        }
    }
}

@Composable
fun NeuSwitch(checked: Boolean, onChange: (Boolean) -> Unit, description: String) {
    val track = if (checked) Modifier.background(Brush.horizontalGradient(listOf(Color(0xFFB8E4F7), Neu.Primary)), CircleShape) else Modifier.neuInset(CircleShape, 2.dp)
    Box(
        Modifier.size(56.dp, 48.dp).semantics { contentDescription = description }.toggleable(checked, role = Role.Switch, onValueChange = onChange),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(56.dp, 32.dp).then(track).padding(4.dp), contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart) {
            Box(Modifier.size(24.dp).dropShadow(CircleShape, Shadow(radius = 4.dp, color = Color(0x55334450), offset = DpOffset(1.dp, 2.dp)))
                .background(if (checked) Color.White else Color(0xFF8796A2), CircleShape))
        }
    }
}

/** Selettore a pillola: [raised] = barra di navigazione in rilievo, altrimenti binario incassato. */
@Composable
fun NeuTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, icons: List<ImageVector>? = null, raised: Boolean = false) {
    Row(
        modifier.fillMaxWidth().then(if (raised) Modifier.neuRaised(CircleShape) else Modifier.neuInset(CircleShape)).padding(4.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.forEachIndexed { i, t ->
            val on = i == selected
            Row(
                Modifier.weight(1f).height(if (raised) 48.dp else 40.dp).then(if (on) Modifier.liquidPill(CircleShape) else Modifier).clip(CircleShape)
                    .selectable(on, role = Role.Tab, onClick = { onSelect(i) }),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
            ) {
                val col = if (on) Neu.OnPill else Neu.Muted
                icons?.let { Icon(it[i], null, Modifier.size(19.dp), tint = col) }
                Text(t, color = col, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
fun NeuCard(modifier: Modifier = Modifier, gap: Dp = 6.dp, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().neuRaised().padding(16.dp), verticalArrangement = Arrangement.spacedBy(gap), content = content)

/** Campo di testo incassato. */
@Composable
fun NeuField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionLabel(label)
        androidx.compose.foundation.text.BasicTextField(
            value, onChange, singleLine = true, textStyle = TextStyle(color = Neu.Ink, fontSize = 16.sp), cursorBrush = SolidColor(Neu.Accent),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            decorationBox = { inner -> Box(Modifier.fillMaxWidth().height(52.dp).neuInset().padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) { inner() } },
        )
    }
}

@Composable
fun SectionLabel(t: String) = Text(t, color = Neu.Muted, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)

/** Valori tecnici: cifre a larghezza fissa, così non "ballano" quando cambiano. */
@Composable
fun MonoText(t: String, color: Color = Neu.Muted, size: Int = 12, modifier: Modifier = Modifier) =
    Text(t, color = color, fontSize = size.sp, fontFamily = FontFamily.Monospace, letterSpacing = 0.sp, lineHeight = (size + 5).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)

/** Icone a tratto, 24×24. */
object Ico {
    private const val DOT = "v0.01"
    private fun of(name: String, d: String, w: Float = 1.9f): ImageVector = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(PathParser().parsePathString(d).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = w,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()

    val Gauge = of("misura", "M5 18 A9 9 0 1 1 19 18 M12 13.5 L16 9")
    val Route = of("rilievo", "M5 16.5 V12 H12 V6 H16.5 M5 16.5 a2 2 0 1 0 0.01 0 M18.5 4 a2 2 0 1 0 0.01 0")
    val Folder = of("salvati", "M3 7 a2 2 0 0 1 2 -2 h4 l2 2 h8 a2 2 0 0 1 2 2 v8 a2 2 0 0 1 -2 2 h-14 a2 2 0 0 1 -2 -2 z")
    val Pin = of("ap", "M12 21 C8 16.5 6 13 6 10 a6 6 0 1 1 12 0 C18 13 16 16.5 12 21 Z M12 8 a2 2 0 1 0 0.01 0")
    val Bolt = of("velocita", "M13 3 L5 14 H11 L10 21 L19 10 H13 Z")
    val Torch = of("torcia", "M8 3 H16 V7 L14 10 V21 H10 V10 L8 7 Z M12 13 V15")
    val Back = of("indietro", "M19 12 H5 M11 6 L5 12 L11 18")
    val More = of("altro", "M12 5 $DOT M12 12 $DOT M12 19 $DOT", 3.2f)
    val Download = of("scarica", "M12 4 V15 M7 10.5 L12 15.5 L17 10.5 M5 20 H19")
    val Doc = of("documento", "M6 3 H14 L19 8 V21 H6 Z M14 3 V8 H19 M9 13 H15 M9 17 H15")
    val Picture = of("immagine", "M4 5 H20 V19 H4 Z M4 16 L9 11 L13 15 L16 12 L20 16 M15.5 8.5 $DOT")
    val Close = of("chiudi", "M6 6 L18 18 M18 6 L6 18")
    val Plus = of("nuovo", "M12 5 V19 M5 12 H19")
    val Play = of("avvia", "M8 5 L19 12 L8 19 Z")
    val Wifi = of("wifi", "M3 9.5 A13 13 0 0 1 21 9.5 M6.2 13 A8.5 8.5 0 0 1 17.8 13 M9.3 16.3 A4 4 0 0 1 14.7 16.3 M12 19.5 $DOT")
    val Check = of("ok", "M8 12.2 L11 15.2 L16.5 9.2 M12 3 a9 9 0 1 0 0.01 0")
    val Alert = of("attenzione", "M12 4 L21 19.5 H3 Z M12 10 V14 M12 16.8 $DOT")
    val Compass = of("partenza", "M12 3 a9 9 0 1 0 0.01 0 M15.5 8.5 L13.5 13.5 L8.5 15.5 L10.5 10.5 Z")
    val Down = of("apri", "M7 10 L12 15 L17 10")
    val Layers = of("pianta", "M12 4 L21 9 L12 14 L3 9 Z M3 14 L12 19 L21 14")
}
