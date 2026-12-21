package ru.letotam.ddterm.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.ActionMode
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import ru.letotam.ddterm.ssh.SshSession
import ru.letotam.ddterm.term.Attr
import ru.letotam.ddterm.term.Input
import ru.letotam.ddterm.term.Key
import ru.letotam.ddterm.term.Line
import ru.letotam.ddterm.term.Mods
import ru.letotam.ddterm.term.Terminal
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Экран терминала: рисует сетку символов, принимает ввод с экранной и
 * аппаратной клавиатуры, прокручивает историю, выделяет и копирует текст.
 */
class TerminalView(context: Context) : View(context) {

    var session: SshSession? = null
        set(value) {
            if (field === value) return
            field?.onUpdate = null
            field = value
            scroll = 0
            selection = null
            value?.onUpdate = { postInvalidateOnAnimation() }
            resizeSession()
            invalidate()
        }

    /** Залипающие Ctrl/Alt с панели клавиш: отдаёт и сбрасывает. */
    var stickyMods: () -> Mods = { Mods.NONE }
    /** Размер шрифта изменён щипком (для сохранения). */
    var onFontSizeChanged: ((Float) -> Unit)? = null

    private val term: Terminal? get() = session?.terminal

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val bgPaint = Paint()
    private var fontSp = 13f
    private var cellW = 1f
    private var cellH = 1
    private var ascent = 0f

    /** Сколько строк истории отмотано назад (0 — низ). */
    private var scroll = 0
    private var scrollAccum = 0f

    /** Выделение: сквозные номера строк и колонки. */
    private class Sel(var r1: Int, var c1: Int, var r2: Int, var c2: Int)
    private var selection: Sel? = null
    private var selecting = false
    private var actionMode: ActionMode? = null

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setFont(fontSp)
    }

    fun setFont(sp: Float) {
        fontSp = sp.coerceIn(6f, 40f)
        paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSp, resources.displayMetrics)
        cellW = paint.measureText("M")
        val fm = paint.fontMetrics
        cellH = kotlin.math.ceil(fm.descent - fm.ascent).toInt()
        ascent = -fm.ascent
        resizeSession()
        invalidate()
    }

    val fontSize get() = fontSp

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        resizeSession()
    }

    private fun resizeSession() {
        val s = session ?: return
        if (width == 0 || height == 0) return
        val cols = max(1, (width / cellW).toInt())
        val rows = max(1, height / cellH)
        if (cols != s.terminal.cols || rows != s.terminal.rows) s.resize(cols, rows)
    }

    // ───────────────────────── Отрисовка ─────────────────────────

    override fun onDraw(canvas: Canvas) {
        val t = term
        // Только свои границы: drawColor внутри AndroidView закрашивал и
        // соседние элементы Compose (вкладки сессий).
        bgPaint.color = Palette.BACKGROUND
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        if (t == null) return
        synchronized(t.lock) {
            val rev = t.reverseVideo
            val defFg = if (rev) Palette.BACKGROUND else Palette.FOREGROUND
            val defBg = if (rev) Palette.FOREGROUND else Palette.BACKGROUND
            if (rev) { bgPaint.color = defBg; canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint) }
            scroll = scroll.coerceIn(0, t.historySize)
            val top = t.historySize - scroll
            for (r in 0 until t.rows) {
                drawLine(canvas, t.visibleLine(r, scroll), r, top + r, t.cols, defFg, defBg)
            }
            if (t.cursorVisible && scroll == 0) drawCursor(canvas, t, defFg, defBg)
        }
    }

    private fun fgOf(a: Long, defFg: Int, defBg: Int): Int {
        if (a == 0L) return defFg
        val inv = a and Attr.INVERSE != 0L
        var fg = if (inv) Palette.resolve(Attr.bg(a), defBg) else Palette.resolve(Attr.fg(a), defFg, a and Attr.BOLD != 0L)
        if (a and Attr.INVISIBLE != 0L) return bgOf(a, defFg, defBg)
        if (a and Attr.DIM != 0L) fg = (fg and 0x00FFFFFF) or (0x99 shl 24)
        return fg
    }

    private fun bgOf(a: Long, defFg: Int, defBg: Int): Int {
        if (a == 0L) return defBg
        return if (a and Attr.INVERSE != 0L) Palette.resolve(Attr.fg(a), defFg, a and Attr.BOLD != 0L)
        else Palette.resolve(Attr.bg(a), defBg)
    }

    private fun selected(abs: Int, col: Int): Boolean {
        val s = selection ?: return false
        val (a, b) = ordered(s)
        if (abs < a.first || abs > b.first) return false
        if (abs == a.first && col < a.second) return false
        if (abs == b.first && col > b.second) return false
        return true
    }

    private fun ordered(s: Sel): Pair<Pair<Int, Int>, Pair<Int, Int>> {
        val p1 = s.r1 to s.c1
        val p2 = s.r2 to s.c2
        return if (p1.first < p2.first || (p1.first == p2.first && p1.second <= p2.second)) p1 to p2 else p2 to p1
    }

    private fun drawLine(canvas: Canvas, line: Line, row: Int, abs: Int, cols: Int, defFg: Int, defBg: Int) {
        val y = (row * cellH).toFloat()
        val n = min(cols, line.cols)
        // Фон: подряд идущие ячейки одного цвета — одним прямоугольником.
        var x = 0
        while (x < n) {
            val bg = bgOf(line.attrs[x], defFg, defBg)
            var e = x + 1
            while (e < n && bgOf(line.attrs[e], defFg, defBg) == bg) e++
            if (bg != defBg) {
                bgPaint.color = bg
                canvas.drawRect(x * cellW, y, e * cellW, y + cellH, bgPaint)
            }
            x = e
        }
        if (selection != null) {
            bgPaint.color = Palette.SELECTION
            for (c in 0 until n) if (selected(abs, c)) canvas.drawRect(c * cellW, y, (c + 1) * cellW, y + cellH, bgPaint)
        }
        // Текст: простые символы одного стиля — одной строкой, остальные по ячейке.
        val run = StringBuilder()
        var runStart = -1
        var runAttr = 0L
        fun flush() {
            if (run.isEmpty()) return
            drawText(canvas, run.toString(), runStart, y, runAttr, defFg, defBg)
            run.setLength(0)
            runStart = -1
        }
        for (c in 0 until n) {
            val cp = line.chars[c]
            if (cp == Line.WIDE_TAIL) continue
            val a = line.attrs[c]
            val comb = line.combiningAt(c)
            if (cp == 0 || cp == ' '.code) {
                flush()
                if (a and (Attr.UNDERLINE or Attr.STRIKE) != 0L) drawText(canvas, " ", c, y, a, defFg, defBg)
                continue
            }
            val simple = cp < 0x2500 && comb == null
            if (simple) {
                if (runStart >= 0 && a != runAttr) flush()
                if (runStart < 0) { runStart = c; runAttr = a }
                run.appendCodePoint(cp)
            } else {
                flush()
                val s = String(Character.toChars(cp)) + (comb ?: "")
                drawText(canvas, s, c, y, a, defFg, defBg)
            }
        }
        flush()
    }

    private fun drawText(canvas: Canvas, s: String, col: Int, y: Float, a: Long, defFg: Int, defBg: Int) {
        val fg = fgOf(a, defFg, defBg)
        paint.color = fg
        paint.isFakeBoldText = a and Attr.BOLD != 0L
        paint.textSkewX = if (a and Attr.ITALIC != 0L) -0.2f else 0f
        val x = col * cellW
        if (s.isNotBlank()) canvas.drawText(s, x, y + ascent, paint)
        val w = s.codePointCount(0, s.length) * cellW
        if (a and Attr.UNDERLINE != 0L) {
            val uy = y + cellH - max(1f, cellH / 14f)
            canvas.drawRect(x, uy, x + w, uy + max(1f, cellH / 16f), paint)
        }
        if (a and Attr.STRIKE != 0L) {
            val sy = y + cellH / 2f
            canvas.drawRect(x, sy, x + w, sy + max(1f, cellH / 16f), paint)
        }
        paint.isFakeBoldText = false
        paint.textSkewX = 0f
    }

    private fun drawCursor(canvas: Canvas, t: Terminal, defFg: Int, defBg: Int) {
        val cx = t.cursorX
        val cy = t.cursorY
        val x = cx * cellW
        val y = (cy * cellH).toFloat()
        val line = t.screen.row(cy)
        val wide = cx + 1 < line.cols && line.chars[cx + 1] == Line.WIDE_TAIL
        val w = if (wide) cellW * 2 else cellW
        bgPaint.color = Palette.CURSOR
        when (t.cursorStyle) {
            3, 4 -> canvas.drawRect(x, y + cellH - max(2f, cellH / 8f), x + w, y + cellH.toFloat(), bgPaint)
            5, 6 -> canvas.drawRect(x, y, x + max(2f, cellW / 6f), y + cellH.toFloat(), bgPaint)
            else -> if (hasFocus()) {
                canvas.drawRect(x, y, x + w, y + cellH, bgPaint)
                val cp = line.chars[cx]
                if (cp > 0) {
                    val s = String(Character.toChars(cp)) + (line.combiningAt(cx) ?: "")
                    drawText(canvas, s, cx, y, Attr.withFg(line.attrs[cx] and Attr.INVERSE.inv(), Attr.rgb(16, 16, 16)), defFg, defBg)
                }
            } else {
                bgPaint.style = Paint.Style.STROKE
                bgPaint.strokeWidth = 2f
                canvas.drawRect(x + 1, y + 1, x + w - 1, y + cellH - 1, bgPaint)
                bgPaint.style = Paint.Style.FILL
            }
        }
    }

    // ───────────────────────── Ввод ─────────────────────────

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE
        return TermInputConnection()
    }

    private inner class TermInputConnection : BaseInputConnection(this, true) {
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            super.commitText(text, newCursorPosition)
            flushEditable()
            return true
        }

        override fun finishComposingText(): Boolean {
            super.finishComposingText()
            flushEditable()
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            val e = editable
            if (e != null && e.isNotEmpty()) return super.deleteSurroundingText(beforeLength, afterLength)
            repeat(max(1, beforeLength)) { sendKey(Key.BACKSPACE, Mods.NONE) }
            return true
        }

        private fun flushEditable() {
            val e = editable ?: return
            val s = e.toString()
            if (s.isEmpty()) return
            sendText(s)
            e.clear()
        }
    }

    fun sendText(s: String) {
        val sess = session ?: return
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            if (cp == '\n'.code) { sendKey(Key.ENTER, Mods.NONE); continue }
            sess.send(Input.char(cp, stickyMods()))
        }
        toBottom()
    }

    fun sendKey(k: Key, m: Mods) {
        val sess = session ?: return
        val sticky = stickyMods()
        val all = Mods(m.shift || sticky.shift, m.alt || sticky.alt, m.ctrl || sticky.ctrl)
        sess.send(Input.key(sess.terminal, k, all))
        toBottom()
    }

    fun paste() {
        val cm = context.getSystemService(ClipboardManager::class.java)
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        if (text.isNullOrEmpty()) return
        val sess = session ?: return
        sess.send(Input.paste(sess.terminal, text))
        toBottom()
    }

    /**
     * Сниппет: вставка как из буфера (многострочный не выполнится по
     * строкам), с [run] — затем Enter.
     */
    fun sendSnippet(text: String, run: Boolean) {
        val sess = session ?: return
        val t = text.replace("\r\n", "\n").trimEnd('\n')
        if (t.isNotEmpty()) sess.send(Input.paste(sess.terminal, t))
        if (run) sess.send(Input.key(sess.terminal, Key.ENTER, Mods.NONE))
        toBottom()
    }

    private fun toBottom() {
        if (scroll != 0) { scroll = 0; invalidate() }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val m = Mods(event.isShiftPressed, event.isAltPressed, event.isCtrlPressed)
        val key = when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Key.ENTER
            KeyEvent.KEYCODE_DEL -> Key.BACKSPACE
            KeyEvent.KEYCODE_FORWARD_DEL -> Key.DELETE
            KeyEvent.KEYCODE_TAB -> Key.TAB
            KeyEvent.KEYCODE_ESCAPE -> Key.ESCAPE
            KeyEvent.KEYCODE_DPAD_UP -> Key.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> Key.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> Key.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> Key.RIGHT
            KeyEvent.KEYCODE_MOVE_HOME -> Key.HOME
            KeyEvent.KEYCODE_MOVE_END -> Key.END
            KeyEvent.KEYCODE_PAGE_UP -> Key.PAGE_UP
            KeyEvent.KEYCODE_PAGE_DOWN -> Key.PAGE_DOWN
            KeyEvent.KEYCODE_INSERT -> Key.INSERT
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> Key.entries[Key.F1.ordinal + keyCode - KeyEvent.KEYCODE_F1]
            else -> null
        }
        if (key != null) { sendKey(key, m); return true }
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) return super.onKeyDown(keyCode, event)
        val meta = event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv()
        val cp = event.getUnicodeChar(meta)
        if (cp > 0) {
            val sess = session ?: return true
            val sticky = stickyMods()
            sess.send(Input.char(cp, Mods(false, m.alt || sticky.alt, m.ctrl || sticky.ctrl)))
            toBottom()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    fun showKeyboard() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java).showSoftInput(this, 0)
    }

    // ───────────────────────── Касания ─────────────────────────

    private fun cellAt(ev: MotionEvent): Pair<Int, Int> {
        val t = term
        val col = (ev.x / cellW).toInt().coerceIn(0, (t?.cols ?: 1) - 1)
        val row = (ev.y / cellH).toInt().coerceIn(0, (t?.rows ?: 1) - 1)
        return col to row
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (selection != null) { clearSelection(); return true }
            val t = term
            if (t != null && t.mouseMode != Terminal.MouseMode.NONE) {
                val (c, r) = cellAt(e)
                Input.mouse(t, 0, c, r, true)?.let { session?.send(it) }
                Input.mouse(t, 0, c, r, false)?.let { session?.send(it) }
            }
            showKeyboard()
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (selecting) return false
            val t = term ?: return false
            scrollAccum += dy
            val lines = (scrollAccum / cellH).toInt()
            if (lines == 0) return true
            scrollAccum -= lines * cellH
            if (t.isAltScreen) {
                val (c, r) = cellAt(e2)
                repeat(abs(lines)) {
                    val wheel = Input.mouse(t, if (lines < 0) 64 else 65, c, r, true)
                    session?.send(wheel ?: Input.key(t, if (lines < 0) Key.UP else Key.DOWN))
                }
            } else {
                scroll = (scroll - lines).coerceIn(0, t.historySize)
                invalidate()
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            val t = term ?: return
            val (c, r) = cellAt(e)
            val abs = synchronized(t.lock) { t.historySize - scroll + r }
            val (a, b) = wordBounds(t, abs, c)
            selection = Sel(abs, a, abs, b)
            selecting = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            invalidate()
        }
    })

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            setFont(fontSp * d.scaleFactor)
            return true
        }

        override fun onScaleEnd(d: ScaleGestureDetector) {
            onFontSizeChanged?.invoke(fontSp)
        }
    })

    private fun wordBounds(t: Terminal, abs: Int, col: Int): Pair<Int, Int> = synchronized(t.lock) {
        val l = t.lineAbs(abs)
        fun word(x: Int): Boolean {
            val c = l.chars.getOrElse(x) { 0 }
            return c != 0 && c != ' '.code && (Character.isLetterOrDigit(c) || c == Line.WIDE_TAIL || "-_./~:@".indexOf(c.toChar()) >= 0)
        }
        if (!word(col)) return col to col
        var a = col
        var b = col
        while (a > 0 && word(a - 1)) a--
        while (b < l.cols - 1 && word(b + 1)) b++
        a to b
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        scaler.onTouchEvent(ev)
        if (scaler.isInProgress) return true
        if (selecting) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val t = term ?: return true
                    val (c, r) = cellAt(ev)
                    selection?.let { it.r2 = synchronized(t.lock) { t.historySize - scroll + r }; it.c2 = c }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    selecting = false
                    startSelectionMenu()
                    return true
                }
            }
        }
        return gestures.onTouchEvent(ev) || super.onTouchEvent(ev)
    }

    private fun selectedText(): String {
        val t = term ?: return ""
        val s = selection ?: return ""
        val (a, b) = ordered(s)
        return synchronized(t.lock) {
            val sb = StringBuilder()
            for (r in a.first..b.first) {
                val l = t.lineAbs(r)
                val from = if (r == a.first) a.second else 0
                val to = if (r == b.first) b.second + 1 else l.cols
                sb.append(l.text(from, to))
                if (r != b.first && !l.wrapped) sb.append('\n')
            }
            sb.toString()
        }
    }

    private fun startSelectionMenu() {
        actionMode?.finish()
        actionMode = startActionMode(object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.add(0, 1, 0, "Копировать")
                menu.add(0, 2, 1, "Вставить")
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                when (item.itemId) {
                    1 -> {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm.setPrimaryClip(ClipData.newPlainText("ddterm", selectedText()))
                    }
                    2 -> paste()
                }
                mode.finish()
                return true
            }

            override fun onDestroyActionMode(mode: ActionMode) {
                actionMode = null
                selection = null
                invalidate()
            }

            override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
                val s = selection
                val t = term
                if (s == null || t == null) { outRect.set(0, 0, width, cellH); return }
                val top = synchronized(t.lock) { t.historySize - scroll }
                val r = (min(s.r1, s.r2) - top).coerceAtLeast(0)
                outRect.set(0, r * cellH, width, (r + 1) * cellH)
            }
        }, ActionMode.TYPE_FLOATING)
    }

    private fun clearSelection() {
        actionMode?.finish()
        selection = null
        invalidate()
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        val t = term
        if (t != null) Input.focus(t, gainFocus)?.let { session?.send(it) }
        invalidate()
    }
}
