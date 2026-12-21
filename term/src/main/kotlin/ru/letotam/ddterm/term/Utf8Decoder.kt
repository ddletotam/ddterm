package ru.letotam.ddterm.term

/**
 * Потоковый декодер UTF-8: последовательность может разорваться между
 * пакетами из сети. Ошибочные байты дают U+FFFD.
 */
class Utf8Decoder {
    private var cp = 0
    private var need = 0
    private var min = 0

    inline fun decode(b: ByteArray, off: Int, len: Int, out: (Int) -> Unit) {
        for (i in off until off + len) {
            val r = feed(b[i].toInt() and 0xFF)
            if (r >= 0) out(r) else if (r == AGAIN_WITH_FFFD) {
                out(0xFFFD)
                val r2 = feed(b[i].toInt() and 0xFF)
                if (r2 >= 0) out(r2)
            }
        }
    }

    /** Код символа, [PENDING] или [AGAIN_WITH_FFFD] (байт надо подать снова). */
    fun feed(x: Int): Int {
        if (need == 0) {
            return when {
                x < 0x80 -> x
                x in 0xC2..0xDF -> { cp = x and 0x1F; need = 1; min = 0x80; PENDING }
                x in 0xE0..0xEF -> { cp = x and 0x0F; need = 2; min = 0x800; PENDING }
                x in 0xF0..0xF4 -> { cp = x and 0x07; need = 3; min = 0x10000; PENDING }
                else -> 0xFFFD
            }
        }
        if (x and 0xC0 != 0x80) {
            need = 0
            return AGAIN_WITH_FFFD
        }
        cp = (cp shl 6) or (x and 0x3F)
        if (--need > 0) return PENDING
        val r = cp
        return if (r < min || r > 0x10FFFF || r in 0xD800..0xDFFF) 0xFFFD else r
    }

    companion object {
        const val PENDING = -1
        const val AGAIN_WITH_FFFD = -2
    }
}
