package app.pita.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import app.pita.AppGraph
import app.pita.DesktopPlatform
import app.pita.res.*
import app.pita.ui.*
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.painterResource
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.io.File
import java.io.RandomAccessFile

/** `Pita.exe --play` melanjutkan antrean terakhir; berguna untuk pintasan. Instance kedua meneruskan perintahnya ke yang pertama. */
fun main(args: Array<String>) {
    val playNow = "--play" in args
    val platform = DesktopPlatform()
    // Satu instance saja: dua proses akan memutar dua lagu dan berebut database.
    val lock = RandomAccessFile(File(platform.dataDir, "pita.lock"), "rw").channel.tryLock()
    if (lock == null) { File(platform.dataDir, "show").writeText(if (playNow) "play" else "1"); return }
    val graph by lazy { AppGraph(platform) }

    application {
        val ready by graph.ready.collectAsState()
        val icon: Painter = painterResource(Res.drawable.icon)
        var visible by remember { mutableStateOf(true) }
        val win = rememberWindowState(size = DpSize(1180.dp, 780.dp), position = WindowPosition(Alignment.Center))
        fun show() { visible = true; win.isMinimized = false }
        fun quit() { if (ready) platform.player.shutdown(); exitApplication() }
        LaunchedEffect(Unit) { val f = File(platform.dataDir, "show"); while (true) { kotlinx.coroutines.delay(700); if (f.exists()) { val play = f.readText() == "play"; f.delete(); show(); if (play && ready && !platform.player.state.value.playing) platform.player.toggle() } } }

        val model = remember(ready) { if (ready) PitaModel(graph) else null }
        LaunchedEffect(ready) { if (ready && playNow) { platform.player.state.first { it.track != null }; platform.player.toggle() } }
        val settings by graph.settings.collectAsState()
        val state = model?.player?.state?.collectAsState()?.value

        Tray(icon, tooltip = state?.track?.let { "${it.title} - ${it.artist}" } ?: "Pita", onAction = ::show) {
            Item("Buka Pita", onClick = ::show)
            if (state?.track != null) { Item(if (state.playing) "Jeda" else "Putar") { model.player.toggle() }; Item("Berikutnya", enabled = state.hasNext) { model.player.next() } }
            Separator(); Item("Keluar", onClick = ::quit)
        }

        Window(
            onCloseRequest = { if (settings.keepPlayingOnClose && state?.playing == true) visible = false else quit() },
            state = win, visible = visible, title = state?.track?.takeIf { state.playing }?.let { "${it.title} - Pita" } ?: "Pita", icon = icon,
            onPreviewKeyEvent = { e -> e.type == KeyEventType.KeyDown && model != null && when {
                e.key == Key.Escape -> model.back()
                e.isCtrlPressed && e.key == Key.F -> { model.playerOpen = false; model.place = Place.Search; true }
                e.isCtrlPressed && e.key == Key.DirectionRight -> { model.player.next(); true }
                e.isCtrlPressed && e.key == Key.DirectionLeft -> { model.player.previous(); true }
                e.isCtrlPressed && e.key == Key.P -> { model.player.toggle(); true }
                else -> false
            } },
        ) {
            LaunchedEffect(Unit) { window.minimumSize = Dimension(380, 560) }
            if (model != null) PitaApp(model)
        }

        // Island di atas desktop: hanya ketika jendela utama tidak terlihat, supaya tidak ada dua island.
        val track = state?.track
        if (model != null && track != null && settings.floatingIsland && (win.isMinimized || !visible)) {
            val screen = remember { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }
            val w = 392.dp
            DialogWindow(
                onCloseRequest = {}, undecorated = true, transparent = true, alwaysOnTop = true, focusable = false, resizable = false, title = "Pita",
                state = rememberDialogState(position = WindowPosition((screen.x + (screen.width - w.value.toInt()) / 2).dp, screen.y.dp), size = DpSize(w, 124.dp)),
            ) { PitaSkin(graph) { Box(Modifier.fillMaxSize().padding(top = 8.dp), Alignment.TopCenter) { Island(model, state, floating = true, onOpen = { show(); model.playerOpen = true }) {} } } }
        }
    }
}
