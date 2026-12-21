package ru.letotam.ddterm.term

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalTest {
    private val out = StringBuilder()
    private fun term(cols: Int = 10, rows: Int = 4, history: Int = 100) =
        Terminal(cols, rows, history) { out.append(String(it, Charsets.UTF_8)) }

    private fun Terminal.row(y: Int) = screen.row(y).text()

    @Test fun printsAndWraps() {
        val t = term(5, 3)
        t.feed("abcdefg")
        assertEquals("abcde", t.row(0))
        assertEquals("fg", t.row(1))
        assertTrue(t.screen.row(0).wrapped)
        assertEquals(2, t.cursorX)
        assertEquals(1, t.cursorY)
    }

    @Test fun wrapIsDeferredUntilNextChar() {
        val t = term(5, 3)
        t.feed("abcde")
        assertEquals(4, t.cursorX)
        assertEquals(0, t.cursorY)
        t.feed("\r\n")
        assertEquals(1, t.cursorY)
        assertEquals("", t.row(1))
    }

    @Test fun crLfAndScrollIntoHistory() {
        val t = term(5, 2)
        t.feed("1\r\n2\r\n3")
        assertEquals("2", t.row(0))
        assertEquals("3", t.row(1))
        assertEquals(1, t.historySize)
        assertEquals("1", t.visibleLine(0, 1).text())
    }

    @Test fun cursorPositionAndErase() {
        val t = term(10, 3)
        t.feed("hello\r\nworld\u001b[1;3H\u001b[K")
        assertEquals("he", t.row(0))
        t.feed("\u001b[2J")
        assertEquals("", t.screenText().trim())
    }

    @Test fun eraseUsesBackgroundColor() {
        val t = term(4, 2)
        t.feed("\u001b[41m\u001b[2J")
        assertEquals(Attr.indexed(1), Attr.bg(t.screen.row(1).attrs[3]))
    }

    @Test fun sgrColors() {
        val t = term()
        t.feed("\u001b[1;31mA\u001b[38;5;200mB\u001b[38;2;1;2;3mC\u001b[38:2::4:5:6mD\u001b[0mE")
        val a = t.screen.row(0).attrs
        assertTrue(a[0] and Attr.BOLD != 0L)
        assertEquals(Attr.indexed(1), Attr.fg(a[0]))
        assertEquals(Attr.indexed(200), Attr.fg(a[1]))
        assertEquals(Attr.rgb(1, 2, 3), Attr.fg(a[2]))
        assertEquals(Attr.rgb(4, 5, 6), Attr.fg(a[3]))
        assertEquals(Attr.DEFAULT, a[4])
    }

    @Test fun scrollRegion() {
        val t = term(5, 4)
        t.feed("a\r\nb\r\nc\r\nd")
        t.feed("\u001b[2;3r\u001b[3;1H\n")
        assertEquals(listOf("a", "c", "", "d"), (0..3).map { t.row(it) })
        assertEquals(0, t.historySize)
    }

    @Test fun insertDeleteLines() {
        val t = term(5, 4)
        t.feed("a\r\nb\r\nc\r\nd\u001b[2;1H\u001b[L")
        assertEquals(listOf("a", "", "b", "c"), (0..3).map { t.row(it) })
        t.feed("\u001b[M")
        assertEquals(listOf("a", "b", "c", ""), (0..3).map { t.row(it) })
    }

    @Test fun deleteLinesAtTopDoesNotTouchHistory() {
        val t = term(5, 3)
        t.feed("a\r\nb\u001b[H\u001b[M")
        assertEquals(0, t.historySize)
        assertEquals("b", t.row(0))
    }

    @Test fun insertDeleteChars() {
        val t = term()
        t.feed("abcdef\u001b[1;2H\u001b[2@")
        assertEquals("a  bcdef", t.row(0))
        t.feed("\u001b[3P")
        assertEquals("acdef", t.row(0))
        t.feed("\u001b[2X")
        assertEquals("a  ef", t.row(0))
    }

    @Test fun altScreenKeepsMain() {
        val t = term(5, 2)
        t.feed("main\u001b[?1049h")
        assertTrue(t.isAltScreen)
        assertEquals("", t.row(0))
        t.feed("alt")
        t.feed("\u001b[?1049l")
        assertFalse(t.isAltScreen)
        assertEquals("main", t.row(0))
        assertEquals(4, t.cursorX)
    }

    @Test fun wideCharacters() {
        val t = term(5, 2)
        t.feed("a中b")
        val l = t.screen.row(0)
        assertEquals('中'.code, l.chars[1])
        assertEquals(Line.WIDE_TAIL, l.chars[2])
        assertEquals("a中b", l.text())
        assertEquals(4, t.cursorX)
        // Широкий в последней колонке переносится целиком.
        t.feed("c中")
        assertEquals("a中bc", t.row(0))
        assertEquals("中", t.row(1))
    }

    @Test fun overwritingHalfOfWideClearsOtherHalf() {
        val t = term(5, 1)
        t.feed("中\u001b[1;2Hx")
        assertEquals(" x", t.row(0))
    }

    @Test fun combiningMarks() {
        val t = term()
        t.feed("éx")
        assertEquals("éx", t.row(0))
        assertEquals(2, t.cursorX)
    }

    @Test fun utf8SplitAcrossFeeds() {
        val t = term()
        val b = "Привет".toByteArray(Charsets.UTF_8)
        t.feed(b, 0, 3)
        t.feed(b, 3, b.size - 3)
        assertEquals("Привет", t.row(0))
    }

    @Test fun invalidUtf8GivesReplacement() {
        val t = term()
        t.feed(byteArrayOf(0xD0.toByte(), 'a'.code.toByte()))
        assertEquals("�a", t.row(0))
    }

    @Test fun cursorReportAndDeviceAttributes() {
        val t = term()
        t.feed("\u001b[2;3H\u001b[6n\u001b[c\u001b[5n")
        assertEquals("\u001b[2;3R\u001b[?62;22c\u001b[0n", out.toString())
    }

    @Test fun oscTitleWithBelAndSt() {
        val t = term()
        t.feed("\u001b]0;one\u0007")
        assertEquals("one", t.title)
        t.feed("\u001b]2;two\u001b\\x")
        assertEquals("two", t.title)
        assertEquals("x", t.row(0))
    }

    @Test fun oscBackgroundQuery() {
        val t = term()
        t.defaultBackground = 0x102030
        t.feed("\u001b]11;?\u001b\\")
        assertEquals("\u001b]11;rgb:1010/2020/3030\u001b\\", out.toString())
    }

    @Test fun decSpecialGraphics() {
        val t = term()
        t.feed("\u001b(0lqk\u001b(Bq")
        assertEquals("┌─┐q", t.row(0))
    }

    @Test fun tabs() {
        val t = term(20, 1)
        t.feed("a\tb")
        assertEquals(9, t.cursorX)
        t.feed("\u001b[Z")
        assertEquals(8, t.cursorX)
    }

    @Test fun saveRestoreCursor() {
        val t = term()
        t.feed("\u001b[2;4H\u001b7\u001b[H\u001b8x")
        assertEquals("   x", t.row(1))
    }

    @Test fun originMode() {
        val t = term(5, 5)
        t.feed("\u001b[2;4r\u001b[?6h\u001b[1;1Hx\u001b[6n")
        assertEquals("x", t.row(1))
        assertEquals("\u001b[1;2R", out.toString())
    }

    @Test fun modes() {
        val t = term()
        t.feed("\u001b[?1h\u001b[?2004h\u001b[?1000h\u001b[?1006h\u001b[?25l")
        assertTrue(t.appCursorKeys)
        assertTrue(t.bracketedPaste)
        assertEquals(Terminal.MouseMode.CLICK, t.mouseMode)
        assertTrue(t.mouseSgr)
        assertFalse(t.cursorVisible)
        t.feed("\u001b[?2004\$p")
        assertEquals("\u001b[?2004;1\$y", out.toString())
    }

    @Test fun repeatLastChar() {
        val t = term()
        t.feed("x\u001b[3b")
        assertEquals("xxxx", t.row(0))
    }

    @Test fun resizeShrinkPushesToHistoryAndBack() {
        val t = term(5, 4)
        t.feed("1\r\n2\r\n3\r\n4")
        t.resize(5, 2)
        assertEquals("3", t.row(0))
        assertEquals("4", t.row(1))
        assertEquals(1, t.cursorY)
        t.resize(5, 4)
        assertEquals("1", t.row(0))
        assertEquals(3, t.cursorY)
    }

    @Test fun resizeShrinkDropsBlankBottomFirst() {
        val t = term(5, 4)
        t.feed("1")
        t.resize(5, 2)
        assertEquals("1", t.row(0))
        assertEquals(0, t.historySize)
    }

    @Test fun resizeColumns() {
        val t = term(5, 2)
        t.feed("abcde")
        t.resize(3, 2)
        assertEquals("abc", t.row(0))
        assertEquals(2, t.cursorX)
    }

    @Test fun unknownSequencesAreIgnored() {
        val t = term()
        t.feed("a\u001b[>4;1m\u001b[?1;2;3zb\u001bP1\$tdata\u001b\\c")
        assertEquals("abc", t.row(0))
    }

    @Test fun cancelAbortsSequence() {
        val t = term()
        t.feed("a\u001b[3\u0018b")
        assertEquals("ab", t.row(0))
    }

    @Test fun reverseIndexScrollsDown() {
        val t = term(5, 3)
        t.feed("a\r\nb\u001b[H\u001bM")
        assertEquals(listOf("", "a", "b"), (0..2).map { t.row(it) })
    }
}
