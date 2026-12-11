package com.skynet.capture.core

import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EncodedJsonPreviewTest {
    private fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    @Test
    fun expandsSearchLinkAndAnEmbeddedCopyWithoutChangingRawText() {
        val payload = """{"title":"搜索 C++","urls":["a&b=c#d"]}"""
        val url = "bilibili://video/1?player_preload=${encode(payload)}&tag=A+B&tag=A%2BB&report_flow_data=%7b%7d&flag#clip"
        val embedded = buildJsonObject { put("link", url) }.toString()
        val raw = buildJsonObject { put("direct", url); put("embedded", embedded) }.toString()
        val preview = BodyFormatter.preparePreview(raw, "", false, false, raw.length.toLong())
        val json = Json.parseToJsonElement(preview.jsonText).jsonObject
        val direct = json.getValue("direct").jsonObject
        assertEquals(JsonPrimitive("bilibili://video/1"), direct["url"])
        assertEquals(JsonPrimitive("clip"), direct["fragment"])
        val query = direct.getValue("query").jsonObject
        assertEquals(Json.parseToJsonElement(payload), query["player_preload"])
        assertEquals(Json.parseToJsonElement("{}"), query["report_flow_data"])
        assertEquals(listOf("A+B", "A+B"), query.getValue("tag").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(JsonNull, query["flag"])
        assertEquals(direct, json.getValue("embedded").jsonObject["link"])
        assertEquals(raw, BodyFormatter.formatBodyPage(preview, "", BodyViewMode.TEXT, BodyCursor(), 0).chunks.single())
    }

    @Test
    fun handlesEncodedArraysAndPreservesTruncatedDocuments() {
        val encoded = encode(encode("""["🙂","+"]"""))
        assertEquals(Json.parseToJsonElement("""["🙂","+"]"""), EncodedJsonPreview.value(encoded))
        val partial = """{"%7B%7D":"$encoded","incomplete":"%7B%22"""
        assertEquals("""{"%7B%7D":["🙂","+"],"incomplete":"%7B%22""", EncodedJsonPreview.expandDocument(partial))
    }

    @Test
    fun unrelatedAndInvalidOrOversizedJsonValuesStayVerbatim() {
        for (raw in listOf(
            "100%", "bilibili://video/1?q=a%2Fb",
            "%7B%22x%22%3A%FF%7D", "%7B%22bad%ZZ", "%7B%22a%22%3A",
            encode("[".repeat(64) + "]".repeat(64)), encode("[" + "0,".repeat(9000) + "1]")
        )) assertNull(EncodedJsonPreview.value(raw))
    }
}
