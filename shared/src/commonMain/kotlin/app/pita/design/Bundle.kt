package app.pita.design

import app.pita.core.Track
import kotlinx.serialization.Serializable

/** Bentuk card lagu di dalam Ikat. */
@Serializable enum class CardStyle(val label: String) { Label("Label"), Poster("Poster"), Disc("Piringan"), Strip("Pita") }
@Serializable enum class BundleRatio(val label: String, val w: Int, val h: Int) {
    Portrait("4:5", 1080, 1350), Story("9:16", 1080, 1920), Square("1:1", 1080, 1080), Wide("16:9", 1920, 1080);
    val aspect get() = w.toFloat() / h
}

/** Posisi dan ukuran dalam pecahan kanvas (0..1), jadi desain sama di layar mana pun dan saat diekspor. */
@Serializable
data class Slot(val x: Float, val y: Float, val w: Float, val h: Float, val track: Track? = null, val style: CardStyle = CardStyle.Label, val spool: Int = 0) {
    fun clamp(): Slot {
        val ww = w.coerceIn(MIN, 1f); val hh = h.coerceIn(MIN_H, 1f)
        return copy(w = ww, h = hh, x = x.coerceIn(0f, 1f - ww), y = y.coerceIn(0f, 1f - hh))
    }
    companion object { const val MIN = 0.18f; const val MIN_H = 0.12f }
}

@Serializable
data class BundleDesign(
    val id: String, val name: String = "Empat lagu", val ratio: BundleRatio = BundleRatio.Portrait, val slots: List<Slot>,
    val photo: String? = null, val photoZoom: Float = 1f, val photoX: Float = 0f, val photoY: Float = 0f,
    /** 0 = foto apa adanya, 1 = tertutup penuh warna dasar. */
    val veil: Float = 0.25f, val blur: Float = 0f, val ground: Int = 5, val showTitle: Boolean = true, val ribbon: Boolean = true,
) {
    val tracks get() = slots.mapNotNull { it.track }
    fun withSlot(i: Int, f: (Slot) -> Slot) = copy(slots = slots.mapIndexed { j, s -> if (j == i) f(s).clamp() else s })

    companion object {
        /** Susunan awal: berundak mengikuti lipatan pita, bukan grid 2x2. */
        fun stagger(ratio: BundleRatio) = if (ratio == BundleRatio.Wide) listOf(
            Slot(.05f, .30f, .21f, .46f, spool = 0), Slot(.28f, .16f, .21f, .46f, style = CardStyle.Poster, spool = 1),
            Slot(.51f, .34f, .21f, .46f, style = CardStyle.Disc, spool = 2), Slot(.74f, .20f, .21f, .46f, spool = 3),
        ) else listOf(
            Slot(.06f, .17f, .50f, .24f, spool = 0), Slot(.46f, .37f, .48f, .24f, style = CardStyle.Poster, spool = 1),
            Slot(.06f, .57f, .42f, .20f, style = CardStyle.Disc, spool = 2), Slot(.42f, .76f, .52f, .18f, style = CardStyle.Strip, spool = 3),
        )
        val arrangements: List<Pair<String, List<Slot>>> = listOf(
            "Berundak" to stagger(BundleRatio.Portrait),
            "Tumpuk" to List(4) { Slot(.07f, .17f + it * .2f, .86f, .18f, style = CardStyle.Strip, spool = it) },
            "Kisi" to List(4) { Slot(if (it % 2 == 0) .06f else .52f, if (it < 2) .17f else .57f, .42f, .37f, style = CardStyle.Label, spool = it) },
            "Utama" to listOf(Slot(.06f, .17f, .88f, .48f, style = CardStyle.Poster)) + List(3) { Slot(.06f + it * .30f, .68f, .28f, .26f, style = CardStyle.Label, spool = it + 1) },
        )
        fun fresh(id: String) = BundleDesign(id, slots = stagger(BundleRatio.Portrait))
    }

    /** Mengganti susunan tanpa mengubah lagu, gaya, dan warna yang sudah dipilih pengguna di tiap slot. */
    fun arranged(layout: List<Slot>) = copy(slots = layout.mapIndexed { i, s -> s.copy(track = slots.getOrNull(i)?.track, spool = slots.getOrNull(i)?.spool ?: s.spool) })
}

/** Menempelkan posisi/ukuran ke tepi kanvas, garis tengah, dan tepi card lain bila cukup dekat. */
object Snap {
    data class Result(val value: Float, val guide: Float?)
    fun edge(start: Float, size: Float, others: List<Float>, threshold: Float = 0.014f): Result {
        val targets = others + listOf(0.06f, 0.5f, 0.94f)
        var best: Result? = null; var bestD = threshold
        for (t in targets) for (anchor in floatArrayOf(0f, size / 2, size)) {
            val d = kotlin.math.abs(start + anchor - t)
            if (d < bestD) { bestD = d; best = Result(t - anchor, t) }
        }
        return best ?: Result(start, null)
    }
}
