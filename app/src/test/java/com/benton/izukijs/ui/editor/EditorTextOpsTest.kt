package com.benton.izukijs.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class EditorTextOpsTest {

    @Test
    fun codeFromCursorStartsAtCurrentLine() {
        val text = "line1\nline2\nline3"
        assertEquals("line2\nline3", EditorTextOps.codeFromCursor(text, 8))
        assertEquals("line1\nline2\nline3", EditorTextOps.codeFromCursor(text, 0))
    }

    @Test
    fun codeFromCursorHandlesEndAndOutOfRange() {
        val text = "abc\ndef"
        assertEquals("def", EditorTextOps.codeFromCursor(text, text.length))
        assertEquals("abc\ndef", EditorTextOps.codeFromCursor(text, -5))
        assertEquals("def", EditorTextOps.codeFromCursor(text, 99))
    }

    @Test
    fun codeFromCursorRespectsJavaScriptLineTerminators() {
        for (separator in listOf("\n", "\r", "\r\n", "\u2028", "\u2029")) {
            val prefix = "skip();$separator"
            val suffix = "run();\nfinish();"
            assertEquals(suffix, EditorTextOps.codeFromCursor(prefix + suffix, prefix.length))
            assertEquals("", EditorTextOps.codeFromCursor(prefix, prefix.length))
        }
    }

    @Test
    fun codeFromCursorTreatsCrLfAsOneBreak() {
        val text = "a\r\nb"
        assertEquals(text, EditorTextOps.codeFromCursor(text, 1))
        assertEquals("b", EditorTextOps.codeFromCursor(text, 2))
        assertEquals("b", EditorTextOps.codeFromCursor(text, 3))
    }

    @Test
    fun nextMatchWrapsAround() {
        assertEquals(0, EditorTextOps.nextMatch(-1, 3))
        assertEquals(1, EditorTextOps.nextMatch(0, 3))
        assertEquals(0, EditorTextOps.nextMatch(2, 3))
        assertEquals(-1, EditorTextOps.nextMatch(0, 0))
    }

    @Test
    fun previousMatchWrapsAround() {
        assertEquals(2, EditorTextOps.previousMatch(-1, 3))
        assertEquals(1, EditorTextOps.previousMatch(2, 3))
        assertEquals(-1, EditorTextOps.previousMatch(0, 0))
    }

    @Test
    fun replaceRangeUsesInclusiveBounds() {
        assertEquals("abXYef", EditorTextOps.replaceRange("abcdef", 2..3, "XY"))
    }

    @Test
    fun findAllMatchesReturnsNonOverlappingRanges() {
        assertEquals(
            listOf(0..1, 2..3, 4..5),
            findAllMatches("ababab", "ab"),
        )
        assertEquals(emptyList<IntRange>(), findAllMatches("abc", ""))
    }
}
