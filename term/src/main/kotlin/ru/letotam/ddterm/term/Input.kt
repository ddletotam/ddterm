package ru.letotam.ddterm.term

/** Специальные клавиши (всё, что не печатный символ). */
enum class Key {
    UP, DOWN, LEFT, RIGHT, HOME, END, PAGE_UP, PAGE_DOWN, INSERT, DELETE,
    ESCAPE, TAB, ENTER, BACKSPACE,
    F1, F2, F3, F4, F5, F6, F7, F8, F9, F10, F11, F12,
}

/** Модификаторы клавиш. */
data class Mods(val shift: Boolean = false, val alt: Boolean = false, val ctrl: Boolean = false) {
    val any get() = shift || alt || ctrl
    /** Параметр модификатора xterm: 1 + shift + 2·alt + 4·ctrl. */
    val xterm get() = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)

    companion object { val NONE = Mods() }
}

/**
 * Кодирование ввода в байты для сервера: клавиши, символы с Ctrl/Alt,
 * вставка, мышь. Учитывает режимы терминала (DECCKM, bracketed paste, …).
 */
object Input {
    private const val ESC = "\u001b"

    fun key(t: Terminal, k: Key, m: Mods = Mods.NONE): ByteArray =
        keyString(k, m, t.appCursorKeys, newlineMode = false).toByteArray(Charsets.UTF_8)

    fun keyString(k: Key, m: Mods, appCursor: Boolean, newlineMode: Boolean): String {
        val mp = m.xterm
        fun csiLetter(c: Char) = when {
            m.any -> "$ESC[1;$mp$c"
            appCursor -> "${ESC}O$c"
            else -> "$ESC[$c"
        }
        fun tilde(n: Int) = if (m.any) "$ESC[$n;$mp~" else "$ESC[$n~"
        fun ss3(c: Char) = if (m.any) "$ESC[1;$mp$c" else "${ESC}O$c"
        val alt = if (m.alt) ESC else ""
        return when (k) {
            Key.UP -> csiLetter('A')
            Key.DOWN -> csiLetter('B')
            Key.RIGHT -> csiLetter('C')
            Key.LEFT -> csiLetter('D')
            Key.HOME -> csiLetter('H')
            Key.END -> csiLetter('F')
            Key.PAGE_UP -> tilde(5)
            Key.PAGE_DOWN -> tilde(6)
            Key.INSERT -> tilde(2)
            Key.DELETE -> tilde(3)
            Key.ESCAPE -> alt + ESC
            Key.TAB -> if (m.shift) "$ESC[Z" else alt + "\t"
            Key.ENTER -> alt + if (newlineMode) "\r\n" else "\r"
            Key.BACKSPACE -> alt + if (m.ctrl) "\u0008" else "\u007f"
            Key.F1 -> ss3('P')
            Key.F2 -> ss3('Q')
            Key.F3 -> ss3('R')
            Key.F4 -> ss3('S')
            Key.F5 -> tilde(15)
            Key.F6 -> tilde(17)
            Key.F7 -> tilde(18)
            Key.F8 -> tilde(19)
            Key.F9 -> tilde(20)
            Key.F10 -> tilde(21)
            Key.F11 -> tilde(23)
            Key.F12 -> tilde(24)
        }
    }

    /** Печатный символ с возможными Ctrl/Alt. */
    fun char(cp: Int, m: Mods = Mods.NONE): ByteArray {
        var s = if (m.ctrl) ctrl(cp)?.let { String(Character.toChars(it)) } else null
        if (s == null) s = String(Character.toChars(cp))
        if (m.alt) s = ESC + s
        return s.toByteArray(Charsets.UTF_8)
    }

    /** Код управляющего символа для Ctrl+cp или null, если сочетания нет. */
    fun ctrl(cp: Int): Int? = when (cp) {
        in 'a'.code..'z'.code -> cp - 'a'.code + 1
        in 'A'.code..'Z'.code -> cp - 'A'.code + 1
        '@'.code, ' '.code, '2'.code -> 0
        '['.code, '3'.code -> 27
        '\\'.code, '4'.code -> 28
        ']'.code, '5'.code -> 29
        '^'.code, '6'.code -> 30
        '_'.code, '-'.code, '7'.code -> 31
        '?'.code, '8'.code -> 127
        // Русская раскладка: Ctrl+буква — как в латинской на той же клавише.
        else -> RU_TO_LAT[cp]?.let { ctrl(it) }
    }

    /** Вставка: переводы строк как Enter, в скобках, если сервер их просил. */
    fun paste(t: Terminal, text: String): ByteArray {
        var s = text.replace("\r\n", "\r").replace('\n', '\r')
        if (t.bracketedPaste) {
            s = s.replace("$ESC[201~", "")
            s = "$ESC[200~$s$ESC[201~"
        }
        return s.toByteArray(Charsets.UTF_8)
    }

    /**
     * Событие мыши, если сервер включил отслеживание, иначе null.
     * button: 0 — левая, 1 — средняя, 2 — правая, 64/65 — колесо вверх/вниз.
     * col/row — с нуля.
     */
    fun mouse(t: Terminal, button: Int, col: Int, row: Int, press: Boolean, motion: Boolean = false): ByteArray? {
        val mode = t.mouseMode
        if (mode == Terminal.MouseMode.NONE) return null
        if (motion && mode == Terminal.MouseMode.CLICK) return null
        val b = button + if (motion) 32 else 0
        val s = if (t.mouseSgr) {
            "$ESC[<$b;${col + 1};${row + 1}${if (press) 'M' else 'm'}"
        } else {
            if (col > 222 || row > 222) return null
            val code = if (press || button >= 64) b else 3
            "$ESC[M" + (32 + code).toChar() + (33 + col).toChar() + (33 + row).toChar()
        }
        return s.toByteArray(Charsets.ISO_8859_1)
    }

    fun focus(t: Terminal, gained: Boolean): ByteArray? =
        if (t.focusEvents) (if (gained) "$ESC[I" else "$ESC[O").toByteArray() else null

    private val RU_TO_LAT: Map<Int, Int> = run {
        val ru = "йцукенгшщзхъфывапролджэячсмитьбю"
        val lat = "qwertyuiop[]asdfghjkl;'zxcvbnm,."
        buildMap {
            for (i in ru.indices) {
                put(ru[i].code, lat[i].code)
                put(ru[i].uppercaseChar().code, lat[i].code)
            }
        }
    }
}
