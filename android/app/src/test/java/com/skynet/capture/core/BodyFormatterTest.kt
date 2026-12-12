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

    @Test
    fun parsesQueryParamsCookiesAndExportsSnippets() {
        val params = BodyFormatter.parseQueryParams("/v1/search?q=hello+world&page=2&empty")
        assertEquals(listOf("q" to "hello world", "page" to "2", "empty" to ""), params)

        val reqCookies = BodyFormatter.parseCookies(
            listOf(listOf("Cookie", "sid=abc123; theme=dark")),
            isResponse = false
        )
        assertEquals(listOf("sid" to "abc123", "theme" to "dark"), reqCookies)

        val resCookies = BodyFormatter.parseCookies(
            listOf(listOf("Set-Cookie", "sid=xyz; Path=/; HttpOnly")),
            isResponse = true
        )
        assertEquals(1, resCookies.size)
        assertEquals("sid", resCookies[0].first)
        assertTrue(resCookies[0].second.contains("xyz"))

        val flow = com.skynet.capture.data.model.FlowDetail(
            id = 1,
            method = "POST",
            url = "https://api.example.com/v1/items",
            reqHeaders = listOf(listOf("Authorization", "Bearer tok"), listOf("Content-Type", "application/json")),
            reqBodyText = """{"a":1}""",
            reqIsBinary = false
        )
        val py = BodyFormatter.buildPythonRequestsSnippet(flow)
        assertTrue(py.contains("import requests"))
        assertTrue(py.contains("Bearer tok"))

        val okhttp = BodyFormatter.buildOkHttpKotlinSnippet(flow)
        assertTrue(okhttp.contains("OkHttpClient()"))
        assertTrue(okhttp.contains(".addHeader(\"Authorization\", \"Bearer tok\")"))

        val httpie = BodyFormatter.buildHttpieCommand(flow)
        assertTrue(httpie.contains("http POST 'https://api.example.com/v1/items'"))
    }
}
