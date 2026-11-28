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

/** Copia della schermata Persone della v80, solo per le anteprime prima/dopo. */


@Composable
fun PeopleScreenPrima(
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
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 40.dp)) {
        item {
            TextAction("‹ Indietro", onBack)
            ScreenHeader(null, "Persone")
        }

        when (s.model) {
            VoiceModelState.MISSING -> item {
                CardPrima {
                    Text("Riconoscere le voci", style = Type.meta.copy(fontWeight = FontWeight.Bold), color = c.text)
                    Text(
                        "Lifelog può capire chi sta parlando e scrivere il nome davanti a ogni frase.",
                        style = Type.section.copy(fontSize = 21.sp, lineHeight = 26.sp), color = c.text, modifier = Modifier.padding(top = 6.dp)
                    )
                    Text(
                        "Scarica un modello da 29 MB. Le impronte delle voci restano solo su questo telefono: a Claude arrivano i nomi, mai le voci.",
                        style = Type.text, color = c.second, modifier = Modifier.padding(top = 8.dp)
                    )
                    SolidButton("Scarica e attiva", onDownload, modifier = Modifier.padding(top = 14.dp))
                }
            }
            VoiceModelState.DOWNLOADING -> item {
                Text("Scarico il riconoscimento delle voci…", style = Type.meta, color = c.accent, modifier = Modifier.padding(top = 14.dp))
            }
            VoiceModelState.READY -> {
                if (s.diag != null) item {
                    Text(s.diag, style = Type.meta, color = c.second, modifier = Modifier.padding(top = 14.dp))
                }
                item { EnrollBlockPrima(s.meEnrolled, enroll, onEnroll) }
            }
        }

        if (s.unknown.isNotEmpty()) {
            item { SectionTitlePrima("Voci da riconoscere", "Tocca una voce, leggi cosa ha detto e dalle un nome una volta sola.") }
            items(s.unknown, key = { "u" + it.id }) { u ->
                Column(Modifier.fillMaxWidth().clickable { onVoice(u.id) }.padding(vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(u.label, style = Type.rowTitle, color = c.text, modifier = Modifier.weight(1f))
                        Text("Dai un nome", style = Type.meta.copy(fontWeight = FontWeight.Bold), color = c.accent)
                    }
                    Text(u.meta, style = Type.meta, color = c.second)
                    if (u.sample.isNotBlank()) Text("\"${u.sample}\"", style = Type.text, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                }
                Hairline()
            }
        } else if (s.model == VoiceModelState.READY) item {
            Text(
                "Nessuna voce nuova da riconoscere. Le voci compaiono qui dopo almeno mezzo minuto di parlato.",
                style = Type.meta, color = c.second, modifier = Modifier.padding(top = 14.dp)
            )
        }

        if (s.followed.isNotEmpty()) {
            item { SectionTitlePrima("Seguite", "Ti avviso se non le senti da tre settimane.") }
            items(s.followed, key = { "f" + it.slug }) { p -> PersonRowViewPrima(p) { onPerson(p.slug) } }
        }
        item {
            SectionTitlePrima(
                "Tutte",
                if (s.others.isEmpty() && s.followed.isEmpty())
                    (if (s.dataConfigured) "Le schede nascono di notte, quando Claude sente un nome in almeno due giorni o quando dai un nome a una voce."
                    else "Collega i dati per Claude nelle Opzioni: le schede delle persone le scrive Claude di notte.")
                else null
            )
        }
        items(s.others, key = { "o" + it.slug }) { p -> PersonRowViewPrima(p) { onPerson(p.slug) } }

        if (s.model == VoiceModelState.READY) item {
            Spacer(Modifier.height(30.dp))
            Hairline()
            if (!confirmForget) TextAction("Cancella tutte le impronte delle voci", { confirmForget = true }, color = c.second, modifier = Modifier.padding(top = 10.dp))
            else Column(Modifier.padding(top = 10.dp)) {
                Text("Le frasi restano, ma tornano tutte senza nome. Non si può annullare.", style = Type.meta, color = c.text)
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    TextAction("Cancella", { confirmForget = false; onForgetAll() })
                    TextAction("Annulla", { confirmForget = false }, color = c.second)
                }
            }
        }
    }
}

@Composable
private fun PersonRowViewPrima(p: PersonRow, onClick: () -> Unit) {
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
private fun SectionTitlePrima(title: String, note: String? = null) {
    val c = Life.c
    Column(Modifier.padding(top = 30.dp, bottom = 4.dp)) {
        Text(title, style = Type.section, color = c.text)
        if (note != null) Text(note, style = Type.meta, color = c.second, modifier = Modifier.padding(top = 2.dp))
    }
}
@Composable
private fun CardPrima(content: @Composable () -> Unit) {
    Column(Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Life.c.fill).padding(18.dp)) { content() }
}
@Composable
private fun EnrollBlockPrima(enrolled: Boolean, e: EnrollUi, onEnroll: () -> Unit) {
    val c = Life.c
    Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
        Text("La tua voce", style = Type.meta.copy(fontWeight = FontWeight.Bold), color = c.text)
        when {
            e.secondsLeft != null -> {
                Text("Ti ascolto… ${e.secondsLeft} s", style = Type.section.copy(fontSize = 21.sp, lineHeight = 26.sp), color = c.accent, modifier = Modifier.padding(top = 6.dp))
                Text("Parla normalmente, per esempio racconta com'è andata la giornata.", style = Type.text, color = c.second, modifier = Modifier.padding(top = 6.dp))
            }
            else -> {
                Text(
                    e.message ?: if (enrolled) "Insegnata: le frasi con la tua voce hanno il tuo nome." else
                        "Parla da solo per 40 secondi, con il telefono dove lo tieni di solito. Da quel momento le tue frasi avranno il tuo nome.",
                    style = Type.text, color = c.second, modifier = Modifier.padding(top = 6.dp)
                )
                TextAction(if (enrolled) "Rifai" else "Inizia (40 secondi)", onEnroll, modifier = Modifier.padding(top = 6.dp))
            }
        }
        Hairline(Modifier.padding(top = 14.dp))
    }
}
