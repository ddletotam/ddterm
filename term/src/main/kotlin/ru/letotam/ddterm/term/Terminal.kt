package ru.letotam.ddterm.term

/**
 * Эмулятор терминала, совместимый с xterm-256color.
 *
 * Поток байтов от сервера подаётся в [feed]; ответы терминала (позиция
 * курсора, атрибуты устройства и т. п.) уходят в [output]. Чтение состояния
 * для отрисовки — под [lock] (обычно `synchronized(terminal.lock)`).
 */
class Terminal(
    cols: Int,
    rows: Int,
    scrollback: Int = 5000,
    private val output: (ByteArray) -> Unit,
) {
    val lock = Any()

    var cols = cols
        private set
    var rows = rows
        private set

    private val mainScreen = Screen(cols, rows, scrollback)
    private val altScreen = Screen(cols, rows, 0)
    var screen = mainScreen
        private set
    val isAltScreen get() = screen === altScreen

    var cursorX = 0
        private set
    var cursorY = 0
        private set
    private var wrapPending = false
    var attr = Attr.DEFAULT
        private set

    private var scrollTop = 0
    private var scrollBottom = rows - 1
    private var tabStops = BooleanArray(cols)

    // Режимы
    var appCursorKeys = false; private set
    var appKeypad = false; private set
    var cursorVisible = true; private set
    var reverseVideo = false; private set
    var bracketedPaste = false; private set
    var focusEvents = false; private set
    var mouseMode = MouseMode.NONE; private set
    var mouseSgr = false; private set
    /** 0/1 — мигающий блок, 2 — блок, 3/4 — подчёркивание, 5/6 — черта. */
    var cursorStyle = 0; private set
    private var originMode = false
    private var autowrap = true
    private var insertMode = false
    private var newlineMode = false

    // Наборы символов: G0/G1 и активный (SO/SI)
    private val charsets = BooleanArray(2) // true — DEC special graphics
    private var activeCharset = 0

    private class Saved(
        val x: Int, val y: Int, val attr: Long, val origin: Boolean,
        val wrap: Boolean, val charsets: BooleanArray, val active: Int,
    )
    private var savedMain: Saved? = null
    private var savedAlt: Saved? = null

    var title = ""
        private set

    /** Изменился заголовок окна (OSC 0/2). */
    var onTitle: ((String) -> Unit)? = null
    /** Звонок (BEL). */
    var onBell: (() -> Unit)? = null
    /** Сервер просит положить текст в буфер обмена (OSC 52). */
    var onClipboard: ((String) -> Unit)? = null

    /** Цвета по умолчанию — для ответа на OSC 10/11 (vim по ним выбирает тему). */
    var defaultForeground = 0xD0D0D0
    var defaultBackground = 0x101010

    private val utf8 = Utf8Decoder()

    init {
        resetTabs()
    }

    // ───────────────────────── Вход ─────────────────────────

    fun feed(b: ByteArray, off: Int = 0, len: Int = b.size) {
        synchronized(lock) {
            utf8.decode(b, off, len) { process(it) }
        }
    }

    fun feed(s: String) = feed(s.toByteArray(Charsets.UTF_8))

    // ─────────────────────── Состояние парсера ───────────────────────

    private enum class State { GROUND, ESC, ESC_INTER, CSI, CSI_IGNORE, OSC, STRING_IGNORE }

    private var state = State.GROUND
    private val params = IntArray(MAX_PARAMS)
    private val subParam = BooleanArray(MAX_PARAMS)
    private var paramCount = 0
    private var paramStarted = false
    private var privateMarker = 0
    private var intermediate = 0
    private val osc = StringBuilder()
    private var stringEsc = false
    private var lastPrinted = 0

    private fun process(c: Int) {
        // Управляющие C0 действуют почти в любом состоянии.
        when (state) {
            State.OSC, State.STRING_IGNORE -> return stringByte(c)
            else -> Unit
        }
        if (c < 0x20 || c == 0x7F) {
            when (c) {
                0x1B -> { startEscape(); return }
                0x18, 0x1A -> { state = State.GROUND; return } // CAN, SUB
                0x7F -> return
            }
            control(c)
            return
        }
        when (state) {
            State.GROUND -> print(c)
            State.ESC -> escape(c)
            State.ESC_INTER -> escInter(c)
            State.CSI -> csiByte(c)
            State.CSI_IGNORE -> if (c in 0x40..0x7E) state = State.GROUND
            else -> Unit
        }
    }

    private fun startEscape() {
        state = State.ESC
        intermediate = 0
    }

    private fun control(c: Int) {
        when (c) {
            0x07 -> onBell?.invoke()
            0x08 -> { if (cursorX > 0) cursorX--; wrapPending = false }
            0x09 -> tab(1)
            0x0A, 0x0B, 0x0C -> { index(); if (newlineMode) cursorX = 0 }
            0x0D -> { cursorX = 0; wrapPending = false }
            0x0E -> activeCharset = 1
            0x0F -> activeCharset = 0
        }
    }

    // ───────────────────────── ESC ─────────────────────────

    private fun escape(c: Int) {
        state = State.GROUND
        when (c.toChar()) {
            '[' -> { resetParams(); state = State.CSI }
            ']' -> { osc.setLength(0); stringEsc = false; state = State.OSC }
            'P', 'X', '^', '_' -> { stringEsc = false; state = State.STRING_IGNORE }
            '7' -> saveCursor()
            '8' -> restoreCursor()
            'D' -> index()
            'E' -> { cursorX = 0; index() }
            'H' -> if (cursorX < cols) tabStops[cursorX] = true
            'M' -> reverseIndex()
            'c' -> fullReset()
            '=' -> appKeypad = true
            '>' -> appKeypad = false
            '\\' -> Unit
            else -> if (c in 0x20..0x2F) { intermediate = c; state = State.ESC_INTER }
        }
    }

    private fun escInter(c: Int) {
        if (c in 0x20..0x2F) { intermediate = c; return }
        state = State.GROUND
        when (intermediate.toChar()) {
            '(' -> charsets[0] = c == '0'.code
            ')' -> charsets[1] = c == '0'.code
            '#' -> if (c == '8'.code) alignmentTest()
        }
    }

    // ───────────────────────── Строки OSC/DCS ─────────────────────────

    private fun stringByte(c: Int) {
        if (stringEsc) {
            stringEsc = false
            if (c == '\\'.code) { finishString(st = true); return }
            // ESC внутри строки, но не ST: строка прервана, начинается новая последовательность.
            finishString(st = true, abort = true)
            startEscape()
            process(c)
            return
        }
        when (c) {
            0x1B -> stringEsc = true
            0x07 -> finishString(st = false)
            0x18, 0x1A -> state = State.GROUND
            else -> if (state == State.OSC && osc.length < MAX_OSC) osc.appendCodePoint(c)
        }
    }

    private fun finishString(st: Boolean, abort: Boolean = false) {
        val wasOsc = state == State.OSC
        state = State.GROUND
        if (wasOsc && !abort) oscCommand(osc.toString(), if (st) "\u001b\\" else "\u0007")
    }

    private fun oscCommand(s: String, end: String) {
        val semi = s.indexOf(';')
        val code = (if (semi < 0) s else s.substring(0, semi)).toIntOrNull() ?: return
        val arg = if (semi < 0) "" else s.substring(semi + 1)
        when (code) {
            0, 2 -> { title = arg; onTitle?.invoke(arg) }
            10 -> if (arg == "?") reply("\u001b]10;${rgbSpec(defaultForeground)}$end")
            11 -> if (arg == "?") reply("\u001b]11;${rgbSpec(defaultBackground)}$end")
            52 -> {
                val data = arg.substringAfter(';', "")
                if (data.isNotEmpty() && data != "?") runCatching {
                    String(java.util.Base64.getDecoder().decode(data), Charsets.UTF_8)
                }.getOrNull()?.let { onClipboard?.invoke(it) }
            }
        }
    }

    private fun rgbSpec(c: Int): String {
        fun h(v: Int) = "%02x%02x".format(v, v)
        return "rgb:${h(c shr 16 and 0xFF)}/${h(c shr 8 and 0xFF)}/${h(c and 0xFF)}"
    }

    // ───────────────────────── CSI ─────────────────────────

    private fun resetParams() {
        paramCount = 0
        paramStarted = false
        privateMarker = 0
        intermediate = 0
        params.fill(-1)
        subParam.fill(false)
    }

    private fun csiByte(c: Int) {
        when (c) {
            in '0'.code..'9'.code -> {
                if (paramCount == 0) paramCount = 1
                val i = paramCount - 1
                val cur = if (params[i] < 0) 0 else params[i]
                params[i] = (cur * 10 + (c - '0'.code)).coerceAtMost(MAX_PARAM_VALUE)
                paramStarted = true
            }
            ';'.code, ':'.code -> {
                if (paramCount == 0) paramCount = 1
                if (paramCount < MAX_PARAMS) {
                    subParam[paramCount] = c == ':'.code
                    paramCount++
                }
            }
            in 0x3C..0x3F -> {
                if (paramCount == 0 && !paramStarted && privateMarker == 0) privateMarker = c
                else state = State.CSI_IGNORE
            }
            in 0x20..0x2F -> intermediate = c
            in 0x40..0x7E -> { state = State.GROUND; csiDispatch(c) }
            else -> state = State.CSI_IGNORE
        }
    }

    private fun p(i: Int, def: Int): Int = if (i < paramCount && params[i] >= 0) params[i] else def
    private fun p1(i: Int) = p(i, 1).coerceAtLeast(1)

    private fun csiDispatch(c: Int) {
        if (privateMarker == '?'.code) return csiPrivate(c)
        if (privateMarker == '>'.code) {
            if (c == 'c'.code) reply("\u001b[>1;10;0c")
            return
        }
        if (privateMarker != 0) return
        if (intermediate != 0) return csiIntermediate(c)
        when (c.toChar()) {
            '@' -> insertChars(p1(0))
            'A' -> moveCursor(cursorX, cursorY - p1(0), clampToRegion = true)
            'B' -> moveCursor(cursorX, cursorY + p1(0), clampToRegion = true)
            'C' -> moveCursor(cursorX + p1(0), cursorY)
            'D' -> moveCursor(cursorX - p1(0), cursorY)
            'E' -> moveCursor(0, cursorY + p1(0), clampToRegion = true)
            'F' -> moveCursor(0, cursorY - p1(0), clampToRegion = true)
            'G', '`' -> moveCursor(p1(0) - 1, cursorY)
            'H', 'f' -> setCursorOrigin(p1(1) - 1, p1(0) - 1)
            'I' -> tab(p1(0))
            'J' -> eraseDisplay(p(0, 0))
            'K' -> eraseLine(p(0, 0))
            'L' -> insertLines(p1(0))
            'M' -> deleteLines(p1(0))
            'P' -> deleteChars(p1(0))
            'S' -> screen.scrollUp(scrollTop, scrollBottom, p1(0), Attr.erase(attr))
            'T' -> screen.scrollDown(scrollTop, scrollBottom, p1(0), Attr.erase(attr))
            'X' -> eraseChars(p1(0))
            'Z' -> backTab(p1(0))
            'a' -> moveCursor(cursorX + p1(0), cursorY)
            'b' -> if (lastPrinted != 0) repeat(p1(0).coerceAtMost(cols * rows)) { print(lastPrinted) }
            'c' -> if (p(0, 0) == 0) reply("\u001b[?62;22c")
            'd' -> setCursorOrigin(cursorX, p1(0) - 1)
            'e' -> moveCursor(cursorX, cursorY + p1(0))
            'g' -> when (p(0, 0)) {
                0 -> if (cursorX < cols) tabStops[cursorX] = false
                3 -> tabStops.fill(false)
            }
            'h' -> setAnsiMode(true)
            'l' -> setAnsiMode(false)
            'm' -> sgr()
            'n' -> when (p(0, 0)) {
                5 -> reply("\u001b[0n")
                6 -> reply("\u001b[${reportRow()};${cursorX.coerceAtMost(cols - 1) + 1}R")
            }
            'r' -> setScrollRegion(p(0, 1) - 1, p(1, rows) - 1)
            's' -> saveCursor()
            't' -> windowOp()
            'u' -> restoreCursor()
        }
    }

    private fun csiIntermediate(c: Int) {
        when {
            intermediate == ' '.code && c == 'q'.code -> cursorStyle = p(0, 0)
            intermediate == '!'.code && c == 'p'.code -> softReset()
        }
    }

    private fun csiPrivate(c: Int) {
        when (c.toChar()) {
            'h', 'l' -> {
                val on = c == 'h'.code
                for (i in 0 until paramCount.coerceAtLeast(1)) setPrivateMode(p(i, 0), on)
            }
            'n' -> if (p(0, 0) == 6) reply("\u001b[?${reportRow()};${cursorX.coerceAtMost(cols - 1) + 1}R")
            'p' -> if (intermediate == '$'.code) {
                val m = p(0, 0)
                val st = privateModeState(m)
                reply("\u001b[?$m;$st\$y")
            }
            'J' -> eraseDisplay(p(0, 0))
            'K' -> eraseLine(p(0, 0))
        }
    }

    private fun reportRow(): Int = (if (originMode) cursorY - scrollTop else cursorY) + 1

    private fun windowOp() {
        when (p(0, 0)) {
            18 -> reply("\u001b[8;$rows;${cols}t")
        }
    }

    private fun setAnsiMode(on: Boolean) {
        for (i in 0 until paramCount.coerceAtLeast(1)) when (p(i, 0)) {
            4 -> insertMode = on
            20 -> newlineMode = on
        }
    }

    private fun setPrivateMode(m: Int, on: Boolean) {
        when (m) {
            1 -> appCursorKeys = on
            5 -> reverseVideo = on
            6 -> { originMode = on; setCursorOrigin(0, 0) }
            7 -> autowrap = on
            25 -> cursorVisible = on
            47, 1047 -> switchScreen(on, clear = m == 1047)
            1048 -> if (on) saveCursor() else restoreCursor()
            1049 -> if (on) {
                saveCursor(); switchScreen(true, clear = true)
            } else {
                switchScreen(false, clear = false); restoreCursor()
            }
            66 -> appKeypad = on
            1000 -> mouseMode = if (on) MouseMode.CLICK else MouseMode.NONE
            1002 -> mouseMode = if (on) MouseMode.DRAG else MouseMode.NONE
            1003 -> mouseMode = if (on) MouseMode.ANY else MouseMode.NONE
            1004 -> focusEvents = on
            1006 -> mouseSgr = on
            2004 -> bracketedPaste = on
        }
    }

    private fun privateModeState(m: Int): Int {
        val v: Boolean = when (m) {
            1 -> appCursorKeys
            5 -> reverseVideo
            6 -> originMode
            7 -> autowrap
            25 -> cursorVisible
            47, 1047, 1049 -> isAltScreen
            66 -> appKeypad
            1000 -> mouseMode == MouseMode.CLICK
            1002 -> mouseMode == MouseMode.DRAG
            1003 -> mouseMode == MouseMode.ANY
            1004 -> focusEvents
            1006 -> mouseSgr
            2004 -> bracketedPaste
            else -> return 0
        }
        return if (v) 1 else 2
    }

    // ───────────────────────── SGR ─────────────────────────

    private fun sgr() {
        if (paramCount == 0) { attr = Attr.DEFAULT; return }
        var i = 0
        while (i < paramCount) {
            val v = p(i, 0)
            when (v) {
                0 -> attr = Attr.DEFAULT
                1 -> attr = attr or Attr.BOLD
                2 -> attr = attr or Attr.DIM
                3 -> attr = attr or Attr.ITALIC
                4 -> attr = if (i + 1 < paramCount && subParam[i + 1]) {
                    // 4:0 — без подчёркивания, 4:n — стиль подчёркивания.
                    val style = p(i + 1, 1); i++
                    if (style == 0) attr and Attr.UNDERLINE.inv() else attr or Attr.UNDERLINE
                } else attr or Attr.UNDERLINE
                5, 6 -> attr = attr or Attr.BLINK
                7 -> attr = attr or Attr.INVERSE
                8 -> attr = attr or Attr.INVISIBLE
                9 -> attr = attr or Attr.STRIKE
                21 -> attr = attr or Attr.UNDERLINE
                22 -> attr = attr and (Attr.BOLD or Attr.DIM).inv()
                23 -> attr = attr and Attr.ITALIC.inv()
                24 -> attr = attr and Attr.UNDERLINE.inv()
                25 -> attr = attr and Attr.BLINK.inv()
                27 -> attr = attr and Attr.INVERSE.inv()
                28 -> attr = attr and Attr.INVISIBLE.inv()
                29 -> attr = attr and Attr.STRIKE.inv()
                in 30..37 -> attr = Attr.withFg(attr, Attr.indexed(v - 30))
                39 -> attr = Attr.withFg(attr, 0)
                in 40..47 -> attr = Attr.withBg(attr, Attr.indexed(v - 40))
                49 -> attr = Attr.withBg(attr, 0)
                in 90..97 -> attr = Attr.withFg(attr, Attr.indexed(v - 90 + 8))
                in 100..107 -> attr = Attr.withBg(attr, Attr.indexed(v - 100 + 8))
                38, 48, 58 -> {
                    val (color, used) = extendedColor(i)
                    if (color >= 0) when (v) {
                        38 -> attr = Attr.withFg(attr, color)
                        48 -> attr = Attr.withBg(attr, color)
                    }
                    i += used
                }
            }
            i++
        }
    }

    /** Цвет 38;5;n / 38;2;r;g;b / 38:2::r:g:b. Возвращает цвет и число съеденных параметров. */
    private fun extendedColor(i: Int): Pair<Int, Int> {
        if (i + 1 >= paramCount) return -1 to 0
        val colon = subParam[i + 1]
        if (colon) {
            var n = 1
            while (i + n < paramCount && subParam[i + n]) n++
            val group = n - 1
            val kind = p(i + 1, 0)
            return when {
                kind == 5 && group >= 2 -> Attr.indexed(p(i + 2, 0).coerceIn(0, 255)) to group
                kind == 2 && group >= 5 -> rgbOf(i + 3) to group
                kind == 2 && group >= 4 -> rgbOf(i + 2) to group
                else -> -1 to group
            }
        }
        return when (p(i + 1, 0)) {
            5 -> if (i + 2 < paramCount) Attr.indexed(p(i + 2, 0).coerceIn(0, 255)) to 2 else -1 to 1
            2 -> if (i + 4 < paramCount) rgbOf(i + 2) to 4 else -1 to (paramCount - i - 1)
            else -> -1 to 1
        }
    }

    private fun rgbOf(j: Int) = Attr.rgb(
        p(j, 0).coerceIn(0, 255), p(j + 1, 0).coerceIn(0, 255), p(j + 2, 0).coerceIn(0, 255),
    )

    // ───────────────────────── Печать ─────────────────────────

    private fun print(cp0: Int) {
        var cp = cp0
        if (charsets[activeCharset] && cp in 0x5F..0x7E) cp = DEC_GRAPHICS[cp - 0x5F].code
        val w = CharWidth.of(cp)
        if (w == 0) { addCombining(cp); return }
        lastPrinted = cp

        if (wrapPending) {
            wrapPending = false
            if (autowrap) {
                screen.row(cursorY).wrapped = true
                cursorX = 0
                index()
            }
        }
        if (w == 2 && cursorX == cols - 1) {
            if (autowrap) {
                screen.row(cursorY).clear(cursorX, cols, Attr.erase(attr))
                screen.row(cursorY).wrapped = true
                cursorX = 0
                index()
            } else return
        }
        if (w == 2 && cols < 2) return
        val line = screen.row(cursorY)
        if (insertMode) line.insertCells(cursorX, w, Attr.erase(attr))
        breakWide(line, cursorX)
        if (w == 2) breakWide(line, cursorX + 1)
        line.set(cursorX, cp, attr)
        if (w == 2) line.set(cursorX + 1, Line.WIDE_TAIL, attr)
        cursorX += w
        if (cursorX >= cols) {
            cursorX = cols - 1
            wrapPending = true
        }
    }

    /** Запись поверх половины широкого символа стирает его вторую половину. */
    private fun breakWide(line: Line, x: Int) {
        if (x >= cols) return
        val c = line.chars[x]
        if (c == Line.WIDE_TAIL && x > 0) line.chars[x - 1] = 0
        if (c != Line.WIDE_TAIL && x + 1 < cols && line.chars[x + 1] == Line.WIDE_TAIL) line.chars[x + 1] = 0
    }

    private fun addCombining(cp: Int) {
        var x = if (wrapPending) cursorX else cursorX - 1
        if (x < 0) return
        val line = screen.row(cursorY)
        if (line.chars[x] == Line.WIDE_TAIL && x > 0) x--
        if (line.chars[x] == 0) return
        line.addCombining(x, cp)
    }

    // ───────────────────────── Курсор и прокрутка ─────────────────────────

    private fun moveCursor(x: Int, y: Int, clampToRegion: Boolean = false) {
        wrapPending = false
        cursorX = x.coerceIn(0, cols - 1)
        cursorY = if (clampToRegion && cursorY in scrollTop..scrollBottom) {
            y.coerceIn(scrollTop, scrollBottom)
        } else y.coerceIn(0, rows - 1)
    }

    /** Позиция с учётом режима начала координат (DECOM). */
    private fun setCursorOrigin(x: Int, y: Int) {
        wrapPending = false
        cursorX = x.coerceIn(0, cols - 1)
        cursorY = if (originMode) (y + scrollTop).coerceIn(scrollTop, scrollBottom)
        else y.coerceIn(0, rows - 1)
    }

    private fun index() {
        wrapPending = false
        if (cursorY == scrollBottom) screen.scrollUp(scrollTop, scrollBottom, 1, Attr.erase(attr))
        else if (cursorY < rows - 1) cursorY++
    }

    private fun reverseIndex() {
        wrapPending = false
        if (cursorY == scrollTop) screen.scrollDown(scrollTop, scrollBottom, 1, Attr.erase(attr))
        else if (cursorY > 0) cursorY--
    }

    private fun setScrollRegion(top: Int, bottom: Int) {
        val t = top.coerceAtLeast(0)
        val b = bottom.coerceAtMost(rows - 1)
        if (t >= b) return
        scrollTop = t
        scrollBottom = b
        setCursorOrigin(0, 0)
    }

    private fun tab(n: Int) {
        wrapPending = false
        repeat(n) {
            var x = cursorX + 1
            while (x < cols - 1 && !tabStops[x]) x++
            cursorX = x.coerceAtMost(cols - 1)
        }
    }

    private fun backTab(n: Int) {
        wrapPending = false
        repeat(n) {
            var x = cursorX - 1
            while (x > 0 && !tabStops[x]) x--
            cursorX = x.coerceAtLeast(0)
        }
    }

    private fun resetTabs() {
        tabStops = BooleanArray(cols) { it > 0 && it % 8 == 0 }
    }

    private fun saveCursor() {
        val s = Saved(cursorX, cursorY, attr, originMode, wrapPending, charsets.copyOf(), activeCharset)
        if (isAltScreen) savedAlt = s else savedMain = s
    }

    private fun restoreCursor() {
        val s = (if (isAltScreen) savedAlt else savedMain)
        if (s == null) { setCursorOrigin(0, 0); return }
        cursorX = s.x.coerceIn(0, cols - 1)
        cursorY = s.y.coerceIn(0, rows - 1)
        attr = s.attr
        originMode = s.origin
        wrapPending = s.wrap
        s.charsets.copyInto(charsets)
        activeCharset = s.active
    }

    private fun switchScreen(alt: Boolean, clear: Boolean) {
        if (alt == isAltScreen) return
        screen = if (alt) altScreen else mainScreen
        if (alt && clear) altScreen.clear(Attr.erase(attr))
        wrapPending = false
    }

    // ───────────────────────── Стирание и правка ─────────────────────────

    private fun eraseDisplay(mode: Int) {
        val e = Attr.erase(attr)
        wrapPending = false
        when (mode) {
            0 -> {
                screen.row(cursorY).clear(cursorX, cols, e)
                for (y in cursorY + 1 until rows) screen.row(y).clearAll(e)
            }
            1 -> {
                for (y in 0 until cursorY) screen.row(y).clearAll(e)
                screen.row(cursorY).clear(0, cursorX + 1, e)
            }
            2 -> screen.clear(e)
            3 -> screen.clearHistory()
        }
    }

    private fun eraseLine(mode: Int) {
        val e = Attr.erase(attr)
        val line = screen.row(cursorY)
        wrapPending = false
        when (mode) {
            0 -> { line.clear(cursorX, cols, e); line.wrapped = false }
            1 -> line.clear(0, cursorX + 1, e)
            2 -> line.clearAll(e)
        }
    }

    private fun eraseChars(n: Int) {
        wrapPending = false
        val line = screen.row(cursorY)
        breakWide(line, cursorX)
        breakWide(line, (cursorX + n - 1).coerceAtMost(cols - 1))
        line.clear(cursorX, cursorX + n, Attr.erase(attr))
    }

    private fun insertChars(n: Int) {
        wrapPending = false
        screen.row(cursorY).insertCells(cursorX, n, Attr.erase(attr))
    }

    private fun deleteChars(n: Int) {
        wrapPending = false
        screen.row(cursorY).deleteCells(cursorX, n, Attr.erase(attr))
    }

    private fun insertLines(n: Int) {
        if (cursorY !in scrollTop..scrollBottom) return
        screen.scrollDown(cursorY, scrollBottom, n, Attr.erase(attr))
        cursorX = 0
        wrapPending = false
    }

    private fun deleteLines(n: Int) {
        if (cursorY !in scrollTop..scrollBottom) return
        // Удаление строк не отправляет их в историю, даже если область — весь экран.
        val e = Attr.erase(attr)
        val k = n.coerceAtMost(scrollBottom - cursorY + 1)
        for (y in cursorY..scrollBottom) {
            val src = y + k
            if (src <= scrollBottom) screen.row(y).copyFrom(screen.row(src))
            else screen.row(y).clearAll(e)
        }
        cursorX = 0
        wrapPending = false
    }

    private fun alignmentTest() {
        for (y in 0 until rows) {
            val l = screen.row(y)
            for (x in 0 until cols) l.set(x, 'E'.code, Attr.DEFAULT)
        }
        scrollTop = 0; scrollBottom = rows - 1
        setCursorOrigin(0, 0)
    }

    // ───────────────────────── Сброс ─────────────────────────

    private fun softReset() {
        cursorVisible = true
        originMode = false
        autowrap = true
        insertMode = false
        appCursorKeys = false
        appKeypad = false
        scrollTop = 0
        scrollBottom = rows - 1
        attr = Attr.DEFAULT
        charsets.fill(false)
        activeCharset = 0
        savedMain = null
        savedAlt = null
        wrapPending = false
    }

    fun fullReset() {
        synchronized(lock) {
            softReset()
            switchScreen(false, clear = false)
            mainScreen.clear(Attr.DEFAULT)
            mainScreen.clearHistory()
            altScreen.clear(Attr.DEFAULT)
            reverseVideo = false
            bracketedPaste = false
            focusEvents = false
            mouseMode = MouseMode.NONE
            mouseSgr = false
            newlineMode = false
            cursorStyle = 0
            resetTabs()
            cursorX = 0; cursorY = 0
            title = ""
            state = State.GROUND
        }
    }

    // ───────────────────────── Размер ─────────────────────────

    fun resize(newCols: Int, newRows: Int) {
        if (newCols < 1 || newRows < 1) return
        synchronized(lock) {
            if (newCols == cols && newRows == rows) return
            val e = Attr.erase(attr)
            val shiftMain = mainScreen.resize(newCols, newRows, if (isAltScreen) (savedMain?.y ?: 0) else cursorY, e)
            altScreen.resize(newCols, newRows, if (isAltScreen) cursorY else 0, e)
            if (!isAltScreen) cursorY += shiftMain
            cols = newCols
            rows = newRows
            cursorX = cursorX.coerceIn(0, cols - 1)
            cursorY = cursorY.coerceIn(0, rows - 1)
            wrapPending = false
            scrollTop = 0
            scrollBottom = rows - 1
            resetTabs()
        }
    }

    // ───────────────────────── Для отрисовки ─────────────────────────

    /** Строк в истории текущего экрана. */
    val historySize: Int get() = screen.history.size

    /**
     * Строка для показа: row — номер видимой строки, scroll — на сколько
     * строк пользователь отмотал историю назад (0 — низ).
     */
    fun visibleLine(row: Int, scroll: Int): Line {
        val h = screen.history
        val idx = h.size - scroll + row
        return if (idx < h.size) h[idx.coerceAtLeast(0)] else screen.row((idx - h.size).coerceIn(0, rows - 1))
    }

    /**
     * Строка по сквозному номеру: 0..historySize-1 — история,
     * дальше — экран. Для выделения текста.
     */
    fun lineAbs(i: Int): Line {
        val h = screen.history
        return if (i < h.size) h[i.coerceAtLeast(0)] else screen.row((i - h.size).coerceIn(0, rows - 1))
    }

    // ───────────────────────── Ответы ─────────────────────────

    private fun reply(s: String) = output(s.toByteArray(Charsets.UTF_8))

    /** Текст видимого экрана — для тестов и отладки. */
    fun screenText(): String = synchronized(lock) {
        (0 until rows).joinToString("\n") { screen.row(it).text() }
    }

    enum class MouseMode { NONE, CLICK, DRAG, ANY }

    companion object {
        private const val MAX_PARAMS = 32
        private const val MAX_PARAM_VALUE = 99999
        private const val MAX_OSC = 8192

        /** DEC Special Graphics для 0x5F..0x7E (псевдографика рамок). */
        private const val DEC_GRAPHICS =
            " ◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"
    }
}
