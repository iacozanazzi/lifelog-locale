package it.iaco.lifelog.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// =============================================================== Stati (dati puri)

enum class VoiceModelState { MISSING, DOWNLOADING, READY }

data class PersonRow(val slug: String, val name: String, val line: String, val last: String)

data class UnknownVoiceRow(val id: String, val label: String, val meta: String, val sample: String)

data class PeopleUi(
    val model: VoiceModelState,
    /** Una riga su come vanno le voci ieri, null se non c'è niente da dire. */
    val diag: String? = null,
    /** Iaco ha già indicato quale voce è la sua. */
    val meKnown: Boolean,
    val unknown: List<UnknownVoiceRow>,
    val followed: List<PersonRow>,
    val others: List<PersonRow>,
    val dataConfigured: Boolean,
    /** Voce di Iaco insegnata con i 40 secondi guidati. */
    val meEnrolled: Boolean = false,
)

/** Registrazione guidata della voce di Iaco: null = ferma, altrimenti secondi rimasti. */
data class EnrollUi(val secondsLeft: Int? = null, val message: String? = null, val ok: Boolean = false)

data class PersonUi(
    val slug: String,
    val name: String,
    val who: String,
    val last: String,
    val met: String,
    val voice: String,
    val followed: Boolean,
    val nextMeeting: String? = null,
    val remember: List<String> = emptyList(),
    val iOwe: List<String> = emptyList(),
    val theyOwe: List<String> = emptyList(),
    val topics: List<String> = emptyList(),
    val dates: List<String> = emptyList(),
    val timeline: List<String> = emptyList(),
)

data class VoiceUi(
    val id: String,
    val title: String,
    val meta: String,
    val samples: List<Entry>,
    /** Nomi già nel catalogo, da toccare invece di scrivere. */
    val suggestions: List<String>,
    val meKnown: Boolean,
)

data class PeopleTodayRow(val slug: String, val name: String, val text: String, val detail: List<String> = emptyList())

// =============================================================== Persone (elenco)

/** Voci senza nome mostrate prima di "Altre N voci". */
private const val UNKNOWN_SHOWN = 3

/**
 * Ordine: prima la tua voce (finché non è insegnata, è l'unica cosa da fare), poi le voci a cui dare un nome,
 * poi le persone. Le cose tecniche (come vanno le voci, cancella impronte) stanno in fondo, piccole.
 */
@Composable
fun PeopleScreen(
    s: PeopleUi,
    onBack: () -> Unit,
    onPerson: (String) -> Unit,
    onVoice: (String) -> Unit,
    onDownload: () -> Unit,
    onForgetAll: () -> Unit,
    enroll: EnrollUi = EnrollUi(),
    onEnroll: () -> Unit = {},
) {
    val c = Life.c
    var confirmForget by rememberSaveable { mutableStateOf(false) }
    var allVoices by rememberSaveable { mutableStateOf(false) }
    val showSetup = s.model != VoiceModelState.READY || !s.meEnrolled || enroll.secondsLeft != null || enroll.message != null
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 40.dp)) {
        item {
            TextAction("‹ Indietro", onBack)
            ScreenHeader(null, "Persone")
        }

        if (showSetup) item { VoiceSetup(s, enroll, onDownload, onEnroll) }

        if (s.unknown.isNotEmpty()) {
            item { PeopleSection("Voci senza nome", "Leggi cosa hanno detto e dai un nome una volta sola.") }
            val shown = if (allVoices) s.unknown else s.unknown.take(UNKNOWN_SHOWN)
            items(shown, key = { "u" + it.id }) { u ->
                Column(Modifier.fillMaxWidth().clickable { onVoice(u.id) }.padding(vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(u.label, style = Type.rowTitle, color = c.text, modifier = Modifier.weight(1f))
                        Text("Dai un nome ›", style = Type.meta.copy(fontWeight = FontWeight.Bold), color = c.accent)
                    }
                    if (u.sample.isNotBlank()) Text("\"${u.sample}\"", style = Type.text, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    Text(u.meta, style = Type.meta, color = c.second, modifier = Modifier.padding(top = 2.dp))
                }
                Hairline()
            }
            val hidden = s.unknown.size - shown.size
            if (hidden > 0) item { TextAction(if (hidden == 1) "Un'altra voce" else "Altre $hidden voci", { allVoices = true }, modifier = Modifier.padding(top = 6.dp)) }
        }

        val none = s.followed.isEmpty() && s.others.isEmpty()
        if (none) item {
            PeopleSection("Le tue persone")
            Text(
                if (s.dataConfigured) "Ancora nessuna. Una persona compare qui quando Claude sente il suo nome in due giorni diversi, oppure quando dai un nome a una voce."
                else "Collega i dati per Claude nelle Opzioni: le schede delle persone le scrive Claude di notte.",
                style = Type.text, color = c.second, modifier = Modifier.padding(top = 4.dp)
            )
        }
        if (s.followed.isNotEmpty()) {
            item { PeopleSection("Seguite", "Ti avviso se non le senti da tre settimane.") }
            items(s.followed, key = { "f" + it.slug }) { p -> PersonRowView(p) { onPerson(p.slug) } }
        }
        if (s.others.isNotEmpty()) {
            item { PeopleSection(if (s.followed.isEmpty()) "Le tue persone" else "Tutte le altre") }
            items(s.others, key = { "o" + it.slug }) { p -> PersonRowView(p) { onPerson(p.slug) } }
        }

        // In fondo, piccolo: come va il riconoscimento. Solo quando è attivo e la tua voce è già insegnata.
        if (s.model == VoiceModelState.READY && !showSetup) item {
            Column(Modifier.padding(top = 40.dp)) {
                Text("RICONOSCIMENTO DELLE VOCI", style = Type.time.copy(letterSpacing = 0.6.sp), color = c.second)
                Text(
                    listOfNotNull(
                        "La tua voce è insegnata.",
                        s.diag,
                        if (s.unknown.isEmpty()) "Le voci nuove compaiono qui dopo mezzo minuto di parlato." else null,
                    ).joinToString(" "),
                    style = Type.meta, color = c.second, modifier = Modifier.padding(top = 4.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.padding(top = 4.dp)) {
                    TextAction("Rifai la tua voce", onEnroll, color = c.second)
                    if (!confirmForget) TextAction("Cancella le impronte", { confirmForget = true }, color = c.second)
                }
                if (confirmForget) Column(Modifier.padding(top = 6.dp)) {
                    Text("Le frasi restano, ma tornano tutte senza nome. Non si può annullare.", style = Type.meta, color = c.text)
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        TextAction("Cancella", { confirmForget = false; onForgetAll() })
                        TextAction("Annulla", { confirmForget = false }, color = c.second)
                    }
                }
            }
        }
    }
}

/**
 * Il primo passo, grande e in cima: senza la voce di Iaco tutte le frasi restano "?".
 * Se il modello manca lo scarica prima; mentre registra mostra solo il conto alla rovescia.
 */
@Composable
private fun VoiceSetup(s: PeopleUi, e: EnrollUi, onDownload: () -> Unit, onEnroll: () -> Unit) {
    val c = Life.c
    val big = Type.section.copy(fontSize = 26.sp, lineHeight = 31.sp)
    Column(Modifier.fillMaxWidth().padding(top = 22.dp)) {
        when {
            e.secondsLeft != null -> {
                Text("TI ASCOLTO", style = Type.time.copy(letterSpacing = 0.6.sp), color = c.accent)
                Text("${e.secondsLeft}", style = Type.largeTitle.copy(fontSize = 64.sp, lineHeight = 66.sp), color = c.accent, modifier = Modifier.padding(top = 4.dp))
                Text("Parla normalmente, da solo. Per esempio racconta com'è andata la giornata.", style = Type.text, color = c.second, modifier = Modifier.padding(top = 4.dp))
            }
            e.ok && e.message != null -> {
                Text("FATTO", style = Type.time.copy(letterSpacing = 0.6.sp), color = c.accent)
                Text("La tua voce è insegnata", style = big, color = c.text, modifier = Modifier.padding(top = 4.dp))
                Text(e.message, style = Type.text, color = c.second, modifier = Modifier.padding(top = 6.dp))
            }
            else -> {
                Text(if (s.meEnrolled) "LA TUA VOCE" else "PRIMO PASSO", style = Type.time.copy(letterSpacing = 0.6.sp), color = c.accent)
                Text(if (s.meEnrolled) "Rifai la tua voce" else "Insegna all'app la tua voce", style = big, color = c.text, modifier = Modifier.padding(top = 4.dp))
                Text(
                    when (s.model) {
                        VoiceModelState.MISSING -> "Prima serve il riconoscimento delle voci: 29 MB, una volta sola. Le impronte restano su questo telefono, a Claude arrivano solo i nomi."
                        VoiceModelState.DOWNLOADING -> "Sto scaricando il riconoscimento delle voci. Tra poco puoi registrare."
                        VoiceModelState.READY -> e.message ?: "Parla da solo per 40 secondi, con il telefono dove lo tieni di solito. Da lì le tue frasi avranno il tuo nome."
                    },
                    style = Type.text, color = if (e.message != null) c.text else c.second, modifier = Modifier.padding(top = 6.dp)
                )
                when (s.model) {
                    VoiceModelState.MISSING -> SolidButton("Scarica (29 MB)", onDownload, modifier = Modifier.padding(top = 16.dp))
                    VoiceModelState.DOWNLOADING -> SolidButton("Registra 40 secondi", {}, enabled = false, modifier = Modifier.padding(top = 16.dp))
                    VoiceModelState.READY -> SolidButton(if (e.message != null) "Riprova" else "Registra 40 secondi", onEnroll, modifier = Modifier.padding(top = 16.dp))
                }
            }
        }
        Hairline(Modifier.padding(top = 24.dp))
    }
}

@Composable
private fun PersonRowView(p: PersonRow, onClick: () -> Unit) {
    val c = Life.c
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p.name, style = Type.rowTitle, color = c.text, modifier = Modifier.weight(1f))
            Text(p.last, style = Type.meta, color = c.second)
        }
        if (p.line.isNotBlank()) Text(p.line, style = Type.meta, color = c.second, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Hairline()
}

@Composable
private fun PeopleSection(title: String, note: String? = null) {
    val c = Life.c
    Column(Modifier.padding(top = 30.dp, bottom = 4.dp)) {
        Text(title, style = Type.section, color = c.text)
        if (note != null) Text(note, style = Type.meta, color = c.second, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Life.c.fill).padding(18.dp)) { content() }
}

// =============================================================== Persona (scheda)

@Composable
fun PersonScreen(
    s: PersonUi,
    onBack: () -> Unit,
    onFollow: (Boolean) -> Unit,
    onSearch: () -> Unit,
) {
    val c = Life.c
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 40.dp)) {
        item {
            TextAction("‹ Persone", onBack)
            ScreenHeader(s.who.ifBlank { null }, s.name)
            Text(s.last, style = Type.meta, color = c.second, modifier = Modifier.padding(top = 6.dp))
        }
        s.nextMeeting?.let { m -> item { Card { Text("Prossimo incontro", style = Type.meta.copy(fontWeight = FontWeight.Bold), color = c.text); Text(m, style = Type.section.copy(fontSize = 21.sp, lineHeight = 26.sp), color = c.text, modifier = Modifier.padding(top = 6.dp)) } } }

        list("Da ricordare", s.remember)
        list("Cosa devi tu", s.iOwe)
        list("Cosa ti deve", s.theyOwe)
        list("Temi in corso", s.topics)
        list("Date", s.dates)

        item {
            PeopleSection("Come vi siete conosciuti")
            Text(s.met.ifBlank { "Non ancora scritto. Claude lo aggiunge quando lo sente in una conversazione." }, style = Type.text, color = if (s.met.isBlank()) c.second else c.text, modifier = Modifier.padding(top = 4.dp))
        }
        if (s.timeline.isNotEmpty()) {
            item { PeopleSection("Cronologia") }
            items(s.timeline) { t -> Text(t, style = Type.text, color = c.text, modifier = Modifier.padding(vertical = 7.dp)) }
        }
        item {
            PeopleSection("Voce")
            Text(s.voice, style = Type.text, color = c.text, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(18.dp))
            Hairline()
            SwitchRow("Avvisami se non lo sento da tre settimane", s.followed, onFollow)
            Hairline()
            TextAction("Cerca \"${s.name}\" nelle trascrizioni", onSearch, modifier = Modifier.padding(top = 12.dp))
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.list(title: String, xs: List<String>) {
    if (xs.isEmpty()) return
    item { PeopleSection(title) }
    items(xs) { t -> Text(t, style = Type.text, color = Life.c.text, modifier = Modifier.padding(vertical = 7.dp)) }
}

@Composable
private fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = Life.c
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = Type.text.copy(fontWeight = FontWeight.Medium), color = c.text, modifier = Modifier.weight(1f))
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = c.accent, checkedThumbColor = Color.White,
                uncheckedTrackColor = c.fill, uncheckedBorderColor = c.hair, uncheckedThumbColor = c.faint
            )
        )
    }
}

// =============================================================== Voce (dare un nome)

@Composable
fun VoiceScreen(
    s: VoiceUi,
    onBack: () -> Unit,
    onName: (String) -> Unit,
    onMe: () -> Unit,
    onForget: () -> Unit,
) {
    val c = Life.c
    var name by rememberSaveable { mutableStateOf("") }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 40.dp)) {
        item {
            TextAction("‹ Persone", onBack)
            ScreenHeader(null, s.title)
            Text(s.meta, style = Type.meta, color = c.second, modifier = Modifier.padding(top = 6.dp))
            PeopleSection("Cosa ha detto", "L'audio non si tiene: riconoscila dalle sue parole.")
        }
        items(s.samples) { e -> EntryRow(e, c.text) }
        item {
            PeopleSection("Chi è?")
            Box(Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.fill).padding(horizontal = 14.dp, vertical = 13.dp)) {
                if (name.isEmpty()) Text("Nome", style = Type.text.copy(fontWeight = FontWeight.Medium), color = c.second)
                BasicTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    textStyle = Type.text.copy(color = c.text, fontWeight = FontWeight.Medium),
                    cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth()
                )
            }
            if (s.suggestions.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                FlowChips(s.suggestions, selected = name.takeIf { n -> s.suggestions.any { it == n } }) { name = it }
            }
            SolidButton("Salva", { onName(name.trim()) }, enabled = name.isNotBlank(), modifier = Modifier.padding(top = 18.dp))
            Spacer(Modifier.height(22.dp))
            Hairline()
            if (!s.meKnown) TextAction("Sono io", onMe, modifier = Modifier.padding(top = 10.dp))
            TextAction("Non la conosco o sono più persone: lasciala stare", onForget, color = c.second, modifier = Modifier.padding(top = 6.dp))
            Text(
                "Se dai un nome già usato, le due voci diventano una sola persona.",
                style = Type.meta, color = c.second, modifier = Modifier.padding(top = 12.dp)
            )
        }
    }
}

// =============================================================== Scheda in Oggi

/** Promemoria sulle persone come righe di Oggi: chi vedi, compleanni, chi non senti da tempo. */
@Composable
fun PeopleTodayCard(rows: List<PeopleTodayRow>, onPerson: (String) -> Unit) {
    rows.forEachIndexed { i, r -> WatchRow("Persone", r.text, r.detail.firstOrNull().orEmpty()) { onPerson(r.slug) } }
}
