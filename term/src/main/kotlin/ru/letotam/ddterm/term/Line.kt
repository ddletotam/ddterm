package ru.letotam.ddterm.term

/** Строка экрана: коды символов и атрибуты по ячейкам. */
class Line(cols: Int) {
    /** Код символа; 0 — пусто; [WIDE_TAIL] — правая половина широкого. */
    var chars = IntArray(cols)
        private set
    var attrs = LongArray(cols)
        private set
    /** Комбинирующие знаки, приклеенные к ячейке (редко, поэтому лениво). */
    var combining: Array<String?>? = null
        private set
    /** Строка продолжается на следующей (перенос по ширине, не перевод строки). */
    var wrapped = false

    val cols: Int get() = chars.size

    fun set(x: Int, cp: Int, attr: Long) {
        chars[x] = cp
        attrs[x] = attr
        combining?.set(x, null)
    }

    fun addCombining(x: Int, cp: Int) {
        val c = combining ?: arrayOfNulls<String>(cols).also { combining = it }
        c[x] = (c[x] ?: "") + String(Character.toChars(cp))
    }

    fun combiningAt(x: Int): String? = combining?.get(x)

    fun clear(from: Int, to: Int, attr: Long) {
        val a = from.coerceIn(0, cols)
        val b = to.coerceIn(0, cols)
        if (a >= b) return
        chars.fill(0, a, b)
        attrs.fill(attr, a, b)
        combining?.fill(null, a, b)
    }

    fun clearAll(attr: Long) {
        clear(0, cols, attr)
        wrapped = false
    }

    /** Сдвиг ячеек [from, end) вправо на n; освободившееся заполняется attr. */
    fun insertCells(from: Int, n: Int, attr: Long) {
        if (from >= cols) return
        val k = n.coerceAtMost(cols - from)
        System.arraycopy(chars, from, chars, from + k, cols - from - k)
        System.arraycopy(attrs, from, attrs, from + k, cols - from - k)
        combining?.let { System.arraycopy(it, from, it, from + k, cols - from - k) }
        clear(from, from + k, attr)
        fixTail()
    }

    /** Удаление n ячеек с from, хвост сдвигается влево. */
    fun deleteCells(from: Int, n: Int, attr: Long) {
        if (from >= cols) return
        val k = n.coerceAtMost(cols - from)
        System.arraycopy(chars, from + k, chars, from, cols - from - k)
        System.arraycopy(attrs, from + k, attrs, from, cols - from - k)
        combining?.let { System.arraycopy(it, from + k, it, from, cols - from - k) }
        clear(cols - k, cols, attr)
        if (from < cols && chars[from] == WIDE_TAIL) chars[from] = 0
    }

    /** Широкий символ, разрезанный краем строки, становится пустой ячейкой. */
    private fun fixTail() {
        val last = cols - 1
        if (last >= 0 && chars[last] != WIDE_TAIL && chars[last] != 0 &&
            CharWidth.of(chars[last]) == 2) chars[last] = 0
    }

    fun resize(n: Int, attr: Long) {
        if (n == cols) return
        val old = cols
        chars = chars.copyOf(n)
        attrs = attrs.copyOf(n)
        combining = combining?.copyOf(n)
        if (n > old) attrs.fill(attr, old, n) else fixTail()
    }

    fun copyFrom(o: Line) {
        chars = o.chars.copyOf()
        attrs = o.attrs.copyOf()
        combining = o.combining?.copyOf()
        wrapped = o.wrapped
    }

    /** Текст ячеек [from, to) без хвостовых пробелов. */
    fun text(from: Int = 0, to: Int = cols): String {
        val sb = StringBuilder()
        for (x in from.coerceAtLeast(0) until to.coerceAtMost(cols)) {
            val c = chars[x]
            if (c == WIDE_TAIL) continue
            sb.appendCodePoint(if (c == 0) ' '.code else c)
            combiningAt(x)?.let { sb.append(it) }
        }
        return sb.trimEnd().toString()
    }

    companion object {
        const val WIDE_TAIL = -1
    }
}
