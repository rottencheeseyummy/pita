package app.pita.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.pita.core.Track

@Composable
internal fun DownloadAction(model: PitaModel, track: Track, compactInk: Color? = null) {
    val downloads = model.graph.downloads
    val songs by downloads.songs.collectAsState()
    val transfers by downloads.active.collectAsState()
    val saved = songs[track.key]
    val active = transfers[track.key]
    if (!track.canDownload && saved == null) return
    val label = when {
        saved != null -> "Tersimpan"
        active != null -> "Batal - ${active.label}"
        else -> "Unduh lagu"
    }
    val icon = when {
        saved != null -> Icons.Check
        active != null -> Icons.Close
        else -> Icons.Save
    }
    val act: () -> Unit = {
        when {
            saved != null -> model.run {
                downloads.refresh()
                if (downloads.uri(track) != null) model.say("Music/Pita/${saved.name}")
                else model.say("Berkas sudah dipindah atau dihapus. Ketuk unduh untuk menyimpan lagi.")
            }
            active != null -> downloads.cancel(track)
            else -> {
                model.say("Mengunduh ${track.title}...")
                downloads.start(track, model::say)
            }
        }
    }
    if (compactInk == null) GhostBtn(label, icon, onClick = act)
    else Box(contentAlignment = Alignment.Center) {
        IconBtn(icon, label, compactInk, onClick = act)
        active?.percent?.let { percent ->
            Box(Modifier.align(Alignment.BottomCenter).width(32.dp).height(3.dp).clip(RoundedCornerShape(3.dp)).background(compactInk.copy(alpha = .2f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(percent / 100f).background(compactInk))
            }
        }
    }
}

internal fun LazyListScope.downloadHeader(model: PitaModel) {
    val downloads = model.graph.downloads
    item {
        LaunchedEffect(downloads) { downloads.refresh() }
        val saved by downloads.songs.collectAsState()
        val active by downloads.active.collectAsState()
        val tracks = saved.values.map { it.track }
        if (tracks.isEmpty() && active.isEmpty()) {
            Notice("Belum ada unduhan", "Ketuk ikon unduh di samping hati atau pilih Unduh lagu di menu detail. Lagu tersimpan di Music/Pita dan bisa diputar tanpa internet.")
        } else {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    T("Music/Pita", LocalType.current.strong)
                    T("${tracks.size} lagu - ${saved.values.sumOf { it.bytes } / 1_048_576} MB", LocalType.current.small, LocalColors.current.soft)
                }
                if (tracks.isNotEmpty()) Btn("Putar semua", Icons.Play) { model.play(tracks) }
            }
        }
    }
}
