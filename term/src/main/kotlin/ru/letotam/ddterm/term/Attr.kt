package ru.letotam.ddterm.term

/**
 * Атрибуты ячейки, упакованные в Long.
 *
 * Биты 0..24 — цвет текста, 25..49 — цвет фона, 50 и выше — флаги.
 * Цвет: 0 — по умолчанию; 1..256 — индекс палитры + 1;
 * [RGB] | 0xRRGGBB — truecolor.
 */
object Attr {
    const val RGB = 1 shl 24
    private const val COLOR_MASK = (1L shl 25) - 1
    private const val BG_SHIFT = 25

    const val BOLD = 1L shl 50
    const val DIM = 1L shl 51
    const val ITALIC = 1L shl 52
    const val UNDERLINE = 1L shl 53
    const val BLINK = 1L shl 54
    const val INVERSE = 1L shl 55
    const val INVISIBLE = 1L shl 56
    const val STRIKE = 1L shl 57

    const val DEFAULT = 0L

    fun fg(a: Long): Int = (a and COLOR_MASK).toInt()
    fun bg(a: Long): Int = ((a ushr BG_SHIFT) and COLOR_MASK).toInt()

    fun withFg(a: Long, c: Int): Long = (a and COLOR_MASK.inv()) or c.toLong()
    fun withBg(a: Long, c: Int): Long =
        (a and (COLOR_MASK shl BG_SHIFT).inv()) or (c.toLong() shl BG_SHIFT)

    /** Цвет палитры 0..255 в упакованном виде. */
    fun indexed(i: Int): Int = i + 1
    fun rgb(r: Int, g: Int, b: Int): Int = RGB or (r shl 16) or (g shl 8) or b

    fun isRgb(c: Int) = c and RGB != 0
    /** Индекс палитры 0..255 или -1, если цвет по умолчанию или truecolor. */
    fun paletteIndex(c: Int): Int = if (c in 1..256) c - 1 else -1

    /** Атрибут для стирания: только фон текущего (BCE, как в xterm). */
    fun erase(a: Long): Long = withBg(DEFAULT, bg(a))
}
