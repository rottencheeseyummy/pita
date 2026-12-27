package app.pita.android

import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import app.pita.PitaAndroid
import app.pita.ui.*

class PitaApplication : Application() {
    override fun onCreate() { super.onCreate(); PitaAndroid.install(this, listOf(R.raw.isrg_root_x1, R.raw.isrg_root_x2), R.drawable.ic_note) }
}

class MainActivity : ComponentActivity() {
    companion object { private var model: PitaModel? = null }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        enableEdgeToEdge()
        PitaAndroid.platform.bridge.attach(this)
        val g = PitaAndroid.graph
        val back = object : OnBackPressedCallback(false) { override fun handleOnBackPressed() { model?.back() } }
        onBackPressedDispatcher.addCallback(this, back)
        setContent {
            val ready by g.ready.collectAsState()
            if (!ready) { PitaSkin(g) { Box(Modifier.fillMaxSize().background(LocalColors.current.ground)) }; return@setContent }
            // Model hidup selama proses, jadi rotasi layar tidak menghilangkan posisi pengguna.
            val m = remember { model ?: PitaModel(g).also { model = it } }
            LaunchedEffect(m.canGoBack) { back.isEnabled = m.canGoBack }
            val state by m.player.state.collectAsState()
            PitaApp(m)
            PitaSkin(g) {
                // Warna ikon status bar mengikuti apa yang ada di belakangnya: pemutar berwarna penuh atau tema biasa.
                val spool = spoolOf(state.track); val dark = LocalColors.current.dark; val open = m.playerOpen && state.track != null
                SideEffect { WindowCompat.getInsetsController(window, window.decorView).apply { val light = if (open) spool.ink != androidx.compose.ui.graphics.Color.White else !dark; isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light } }
            }
        }
        handle(intent)
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handle(intent) }
    private fun handle(i: Intent?) { if (i?.getBooleanExtra("player", false) == true) model?.playerOpen = true }
    override fun onDestroy() { PitaAndroid.platform.bridge.detach(this); super.onDestroy() }
}
