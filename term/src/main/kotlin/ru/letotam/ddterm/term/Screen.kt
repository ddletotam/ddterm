package ru.letotam.ddterm.term

/**
 * Буфер экрана: rows видимых строк и история прокрутки (у основного экрана;
 * у альтернативного истории нет).
 */
class Screen(cols: Int, rows: Int, private val maxHistory: Int) {
    var cols = cols
        private set
    var rows = rows
        private set

    private var lines = Array(rows) { Line(cols) }
    val history = ArrayDeque<Line>()

    /** Сколько строк всего ушло в историю — по нему UI держит позицию прокрутки. */
    var historyPushed = 0L
        private set

    fun row(y: Int): Line = lines[y]

    /** Прокрутка области [top, bottom] вверх на n строк. */
    fun scrollUp(top: Int, bottom: Int, n: Int, attr: Long) {
        val k = n.coerceAtMost(bottom - top + 1)
        if (k <= 0) return
        val toHistory = top == 0 && maxHistory > 0
        for (i in 0 until k) {
            val gone = lines[top + i]
            if (toHistory) {
                history.addLast(gone)
                historyPushed++
                if (history.size > maxHistory) history.removeFirst()
            }
        }
        System.arraycopy(lines, top + k, lines, top, bottom - top + 1 - k)
        for (y in bottom - k + 1..bottom) {
            lines[y] = Line(cols).also { it.clearAll(attr) }
        }
    }

    /** Прокрутка области [top, bottom] вниз на n строк. */
    fun scrollDown(top: Int, bottom: Int, n: Int, attr: Long) {
        val k = n.coerceAtMost(bottom - top + 1)
        if (k <= 0) return
        System.arraycopy(lines, top, lines, top + k, bottom - top + 1 - k)
        for (y in top until top + k) {
            lines[y] = Line(cols).also { it.clearAll(attr) }
        }
    }

    fun clear(attr: Long) {
        for (l in lines) l.clearAll(attr)
    }

    fun clearHistory() {
        history.clear()
    }

    /**
     * Новый размер. Возвращает сдвиг курсора по вертикали: при уменьшении
     * высоты верхние строки уходят в историю, чтобы курсор остался на экране;
     * при увеличении — возвращаются из истории.
     */
    fun resize(newCols: Int, newRows: Int, cursorY: Int, attr: Long): Int {
        for (l in lines) l.resize(newCols, attr)
        for (l in history) l.resize(newCols, attr)
        cols = newCols
        var shift = 0
        val list = lines.toMutableList()
        if (newRows < rows) {
            // Сначала убираем пустые строки снизу, ниже курсора.
            var excess = rows - newRows
            while (excess > 0 && list.size - 1 > cursorY && list.last().isBlank()) {
                list.removeAt(list.size - 1)
                excess--
            }
            while (excess > 0) {
                val gone = list.removeAt(0)
                if (maxHistory > 0) {
                    history.addLast(gone)
                    historyPushed++
                    if (history.size > maxHistory) history.removeFirst()
                }
                shift--
                excess--
            }
        } else if (newRows > rows) {
            var add = newRows - rows
            while (add > 0 && history.isNotEmpty()) {
                list.add(0, history.removeLast())
                historyPushed--
                shift++
                add--
            }
            while (add > 0) {
                list.add(Line(newCols).also { it.clearAll(attr) })
                add--
            }
        }
        lines = list.toTypedArray()
        rows = newRows
        return shift
    }

    private fun Line.isBlank(): Boolean = chars.all { it == 0 }
}
