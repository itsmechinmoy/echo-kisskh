package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.models.StandardFeedItem
import dev.brahmkshatriya.echo.testing.jsonResponse
import dev.brahmkshatriya.echo.testing.test
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

class KissKHExtensionTest {

    @Test
    fun parsesSrtIntoTimedLines() {
        val srt = """
            1
            00:00:01,500 --> 00:00:03,000
            <i>Hello</i> world

            2
            00:00:05,000 --> 00:00:07,250
            Second line
        """.trimIndent()

        val lines = parseSubtitleToLines(srt)
        assertEquals(2, lines.size)
        assertEquals(1_500L, lines[0].startMs)
        assertEquals(3_000L, lines[0].endMs)
        assertEquals("Hello world", lines[0].text)
        assertEquals(5_000L, lines[1].startMs)
        assertEquals("Second line", lines[1].text)
    }

    @Test
    fun searchRemovesDuplicateIds() = runTest {
        kisskh.test(
            start = true,
            configure = {
                id = "kisskh"
                packageId = "dev.brahmkshatriya.echo.extension.kisskh"
                name = "KissKH"
                version = "1.0.0"
                permissions { http("*") }
                http { jsonResponse("""[{"id":1,"title":"Drama"},{"id":1,"title":"Drama"}]""") }
            },
        ) {
            val items = extension.searchResults("Drama").items
                .filterIsInstance<StandardFeedItem.Media>()
                .map { it.item.id }

            assertEquals(listOf("1"), items)
        }
    }
}
