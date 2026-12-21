package ru.letotam.ddterm.ui

import ru.letotam.ddterm.term.Attr

/** Цвета терминала: 16 основных, куб 6×6×6 и 24 оттенка серого, как в xterm. */
object Palette {
    const val FOREGROUND = 0xFFD0D0D0.toInt()
    const val BACKGROUND = 0xFF101010.toInt()
    const val CURSOR = 0xFF5FD75F.toInt()
    const val SELECTION = 0x665F87D7

    private val BASE = intArrayOf(
        0x1C1C1C, 0xD75F5F, 0x87AF5F, 0xD7AF5F, 0x5F87D7, 0xAF87D7, 0x5FAFAF, 0xC6C6C6,
        0x6C6C6C, 0xFF8787, 0xAFD787, 0xFFD787, 0x87AFFF, 0xD7AFFF, 0x87D7D7, 0xF0F0F0,
    )

    val colors = IntArray(256) { i ->
        val rgb = when {
            i < 16 -> BASE[i]
            i < 232 -> {
                val n = i - 16
                fun c(v: Int) = if (v == 0) 0 else 55 + v * 40
                (c(n / 36) shl 16) or (c(n / 6 % 6) shl 8) or c(n % 6)
            }
            else -> {
                val g = 8 + (i - 232) * 10
                (g shl 16) or (g shl 8) or g
            }
        }
        0xFF000000.toInt() or rgb
    }

    /** ARGB цвета из упакованного значения [Attr]; def — цвет по умолчанию. */
    fun resolve(c: Int, def: Int, bold: Boolean = false): Int {
        if (c == 0) return def
        if (Attr.isRgb(c)) return 0xFF000000.toInt() or (c and 0xFFFFFF)
        var i = Attr.paletteIndex(c)
        if (bold && i < 8) i += 8
        return colors[i]
    }
}
