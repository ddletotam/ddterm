package ru.letotam.ddterm.term

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InputTest {
    private fun s(b: ByteArray?) = b?.let { String(it, Charsets.ISO_8859_1) }
    private val t = Terminal(80, 24) {}

    @Test fun arrowsNormalAndApplication() {
        assertEquals("\u001b[A", s(Input.key(t, Key.UP)))
        t.feed("\u001b[?1h")
        assertEquals("\u001bOA", s(Input.key(t, Key.UP)))
        assertEquals("\u001b[1;5A", s(Input.key(t, Key.UP, Mods(ctrl = true))))
    }

    @Test fun functionKeys() {
        assertEquals("\u001bOP", s(Input.key(t, Key.F1)))
        assertEquals("\u001b[15~", s(Input.key(t, Key.F5)))
        assertEquals("\u001b[24;2~", s(Input.key(t, Key.F12, Mods(shift = true))))
        assertEquals("\u001b[3~", s(Input.key(t, Key.DELETE)))
    }

    @Test fun ctrlAndAlt() {
        assertEquals("\u0003", s(Input.char('c'.code, Mods(ctrl = true))))
        assertEquals("\u0003", s(Input.char('с'.code, Mods(ctrl = true)))) // русская «с» = C
        assertEquals("\u001bx", s(Input.char('x'.code, Mods(alt = true))))
        assertEquals("\u001b", s(Input.char('['.code, Mods(ctrl = true))))
        assertEquals("\u007f", s(Input.key(t, Key.BACKSPACE)))
        assertEquals("\u001b[Z", s(Input.key(t, Key.TAB, Mods(shift = true))))
    }

    @Test fun bracketedPaste() {
        assertEquals("a\rb", s(Input.paste(t, "a\nb")))
        t.feed("\u001b[?2004h")
        assertEquals("\u001b[200~a\rb\u001b[201~", s(Input.paste(t, "a\r\nb\u001b[201~")))
    }

    @Test fun mouse() {
        assertNull(Input.mouse(t, 0, 0, 0, true))
        t.feed("\u001b[?1000h")
        assertEquals("\u001b[M !!", s(Input.mouse(t, 0, 0, 0, true)))
        t.feed("\u001b[?1006h")
        assertEquals("\u001b[<64;3;2M", s(Input.mouse(t, 64, 2, 1, true)))
        assertEquals("\u001b[<0;1;1m", s(Input.mouse(t, 0, 0, 0, false)))
    }

    @Test fun charWidth() {
        assertEquals(1, CharWidth.of('a'.code))
        assertEquals(1, CharWidth.of('ж'.code))
        assertEquals(2, CharWidth.of('中'.code))
        assertEquals(2, CharWidth.of(0x1F600))
        assertEquals(0, CharWidth.of(0x0301))
        assertEquals(0, CharWidth.of(0x200D))
    }
}
