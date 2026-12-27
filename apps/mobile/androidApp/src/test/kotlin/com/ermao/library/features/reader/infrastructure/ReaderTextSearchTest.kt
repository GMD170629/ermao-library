package com.ermao.library.features.reader.infrastructure

import java.util.Locale
import org.junit.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.services.search.SearchService

@OptIn(ExperimentalReadiumApi::class)
class ReaderTextSearchTest {
    @Test fun readerSearchMatchesSharedExamples() = runBlocking {
        val fixture = requireNotNull(javaClass.classLoader?.getResource("reader-text-search-v1.json")).readText()
        Json.parseToJsonElement(fixture).jsonArray.forEach { row ->
            val item = row.jsonObject
            val source = item.getValue("source").jsonPrimitive.content
            val hits = item.getValue("hits").jsonArray.map { it.jsonPrimitive.content }
            val ranges = ReaderLiteralSearch.findRanges(
                item.getValue("keyword").jsonPrimitive.content,
                SearchService.Options(
                    caseSensitive = item["caseSensitive"]?.jsonPrimitive?.booleanOrNull,
                    exact = item["exact"]?.jsonPrimitive?.booleanOrNull,
                ),
                source, Locale.ROOT,
            )
            assertEquals(hits, ranges.map { source.substring(it) })
        }
    }
}
