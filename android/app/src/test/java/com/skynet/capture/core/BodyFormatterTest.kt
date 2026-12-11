package com.skynet.capture.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BodyFormatterTest {
    @Test
    fun pagesPreserveFormattingAcrossEscapesSurrogatesAndContainers() {
        val value = """汉字🙂\n\\\"x,{}[]"""
        val raw = """{"key":["$value",{},[]]}"""
        val expected = """
            {
              "key": [
                "$value",
                {},
                []
              ]
            }
        """.trimIndent()
        for (limit in 1..raw.length) {
            val pages = StringBuilder()
            var cursor = BodyCursor()
            while (true) {
                val (page, next) = BodyFormatter.formatJsonPage(raw, cursor, limit)
                assertFalse(page.last().isHighSurrogate())
                pages.append(page)
                if (next == null) break
                assertTrue(next.offset > cursor.offset)
                cursor = next
            }
            assertEquals(expected, pages.toString())
        }
    }

    @Test
    fun largeTruncatedJsonUsesBoundedPagesAndSmallRenderChunks() {
        // A 1 MiB source whose pretty-printed representation is much larger.
        val raw = "\uFEFF[" + "[".repeat(64) + "0,".repeat(524_250)
        val body = BodyFormatter.preparePreview(raw, "", false, true, raw.length.toLong())
        assertTrue(body.json)
        assertTrue(body.truncated)
        var cursor = BodyCursor()
        repeat(10) {
            val page = BodyFormatter.formatBodyPage(body, "", BodyViewMode.JSON, cursor, 0)
            assertTrue(page.chunks.all { it.length <= 2049 })
            assertTrue(page.chunks.sumOf { it.length } <= BodyFormatter.PAGE_CHARS + 130)
            assertNotNull(page.nextPage)
            cursor = requireNotNull(page.nextPage)
        }
        assertTrue(cursor.offset < raw.length)
    }
}
