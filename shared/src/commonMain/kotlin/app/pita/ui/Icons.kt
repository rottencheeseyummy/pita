package app.pita.ui

import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Ikon digambar khusus untuk Pita pada grid 24: goresan 2, ujung bulat, sudut seperti pita terlipat. */
object Icons {
    private fun icon(name: String, stroke: String? = null, fill: String? = null, width: Float = 2f): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            fill?.let { addPath(PathParser().parsePathString(it).toNodes(), fill = SolidColor(Color.Black)) }
            stroke?.let { addPath(PathParser().parsePathString(it).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) }
        }.build()

    val Play = icon("play", fill = "M7 4.6c0-1 1.1-1.6 2-1.1l11 7.2c.8.6.8 1.900 0 2.500l-11 7.300c-.9.5-2-.1-2-1.100z")
    val Pause = icon("pause", fill = "M6.500 4h3a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1h-3a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1zM14.500 4h3a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1h-3a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z")
    val Next = icon("next", stroke = "M19 5v14", fill = "M5 5.500c0-.9 1-1.400 1.700-.9l8.700 6.500c.6.4.6 1.300 0 1.800l-8.700 6.500c-.7.5-1.700 0-1.700-.9z")
    val Prev = icon("prev", stroke = "M5 5v14", fill = "M19 5.500c0-.9-1-1.400-1.700-.9l-8.700 6.500c-.6.4-.6 1.300 0 1.800l8.700 6.500c.7.5 1.700 0 1.700-.9z")
    val Shuffle = icon("shuffle", "M3 7h3.500c5 0 6 10 11 10H21M18 14l3 3-3 3M3 17h3.500c1.800 0 3-1.300 4-3M13.500 10c1-1.700 2.200-3 4-3H21M18 4l3 3-3 3")
    val Repeat = icon("repeat", "M17 2.500l3.500 3.500L17 9.500M20 6H8a4 4 0 0 0-4 4v1M7 21.500L3.500 18 7 14.500M4 18h12a4 4 0 0 0 4-4v-1")
    val RepeatOne = icon("repeat1", "M17 2.500l3.500 3.500L17 9.500M20 6H8a4 4 0 0 0-4 4v1M7 21.500L3.500 18 7 14.500M4 18h12a4 4 0 0 0 4-4v-1M11 10.500l1.500-1v5.500")
    val Heart = icon("heart", "M12 20S3.500 15 3.500 8.900A4.600 4.600 0 0 1 12 6.500a4.600 4.600 0 0 1 8.500 2.400C20.500 15 12 20 12 20z")
    val HeartFull = icon("heartfull", stroke = "M12 20S3.500 15 3.500 8.900A4.600 4.600 0 0 1 12 6.500a4.600 4.600 0 0 1 8.500 2.400C20.500 15 12 20 12 20z", fill = "M12 20S3.500 15 3.500 8.900A4.600 4.600 0 0 1 12 6.500a4.600 4.600 0 0 1 8.500 2.400C20.500 15 12 20 12 20z")
    val Search = icon("search", "M10.500 4a6.500 6.500 0 1 0 0 13 6.500 6.500 0 0 0 0-13zM15.500 15.500L20.500 20.500")
    val Explore = icon("explore", "M4 5h12a4 4 0 0 1 0 7H8a4 4 0 0 0 0 7h12")
    val Library = icon("library", "M5 4v16M10 4v16M15 4.500l4 15")
    val Streak = icon("streak", "M12 3a6 6 0 1 0 0 12 6 6 0 0 0 0-12zM8.500 14L7 21l5-2.500L17 21l-1.500-7")
    val Bundle = icon("bundle", "M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z")
    val Settings = icon("settings", "M4 7h9M17 7h3M4 17h3M11 17h9M15 4.500a2.500 2.500 0 1 0 0 5 2.500 2.500 0 0 0 0-5zM9 14.500a2.500 2.500 0 1 0 0 5 2.500 2.500 0 0 0 0-5z")
    val Close = icon("close", "M6 6l12 12M18 6L6 18")
    val Down = icon("down", "M5 9l7 7 7-7")
    val Back = icon("back", "M15 5l-7 7 7 7")
    val Fwd = icon("fwd", "M9 5l7 7-7 7")
    val Minus = icon("minus", "M5 12h14")
    val Undo = icon("undo", "M8 4L3.500 8.500 8 13M4 8.500h10.500a5.500 5.500 0 0 1 0 11H9")
    val More = icon("more", fill = "M5 10.200a1.800 1.800 0 1 0 0 3.600 1.800 1.800 0 0 0 0-3.600zM12 10.200a1.800 1.800 0 1 0 0 3.600 1.800 1.800 0 0 0 0-3.600zM19 10.200a1.800 1.800 0 1 0 0 3.600 1.800 1.800 0 0 0 0-3.600z")
    val Lyrics = icon("lyrics", "M4 6h16M4 11h10M4 16h13M4 21h6")
    val Queue = icon("queue", "M4 6h12M4 11h12M4 16h7", fill = "M15 14.500c0-.6.700-1 1.200-.7l4.200 2.700c.5.3.5 1 0 1.300l-4.200 2.700c-.5.3-1.200 0-1.200-.7z")
    val Plus = icon("plus", "M12 5v14M5 12h14")
    val PlayNext = icon("playnext", "M4 6h16M4 12h7M4 18h7M15 12v6M12 15h6")
    val Share = icon("share", "M12 15V3.500M7.500 8L12 3.500 16.500 8M5 12v6.500A1.500 1.500 0 0 0 6.500 20h11a1.500 1.500 0 0 0 1.500-1.500V12")
    val Save = icon("save", "M12 4v11.500M7.500 11l4.500 4.500 4.500-4.500M5 20h14")
    val Photo = icon("photo", "M4 5h16v14H4zM4 16l5-5 4 4 2.500-2.500L20 17M15 9h.01")
    val Reset = icon("reset", "M4 5v5h5M4.500 10a8 8 0 1 1-.5 4.500")
    val Trash = icon("trash", "M4 7h16M9 7V4h6v3M6.500 7l1 13h9l1-13")
    val Up = icon("up", "M12 19V5M6 11l6-6 6 6")
    val DownArrow = icon("downarrow", "M12 5v14M6 13l6 6 6-6")
    val Link = icon("link", "M14 4h6v6M20 4l-9 9M18 14v5H5V6h5")
    val Check = icon("check", "M5 12.500l4.500 4.500L19 7.500", width = 2.600f)
    val Edit = icon("edit", "M5 19l1-4L16 5l3 3L9 18zM14 7l3 3")
    val Resize = icon("resize", "M20 12v8h-8M20 20L12 12")
}
