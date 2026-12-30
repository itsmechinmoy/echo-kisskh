package dev.brahmkshatriya.echo.extension

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

internal class SubDecryptor(
    private val http: HttpClient,
    private val baseUrl: String,
) {
    suspend fun decryptToString(subUrl: String): String {
        val response = http.get(subUrl) {
            header("Accept", "application/json, text/plain, */*")
            header("Origin", baseUrl)
            header("Referer", "$baseUrl/")
        }
        check(response.status.value in 200..299) {
            "Failed to fetch subtitle from $subUrl (code ${response.status.value})"
        }
        return decryptSubtitleData(response.bodyAsText())
    }

    internal companion object {
        private val CHUNK_REGEX = Regex("^\\d+$", RegexOption.MULTILINE)

        private const val KEY = "AmSmZVcH93UQUezi"
        private const val KEY2 = "8056483646328763"

        private val IV = intArrayOf(1382367819, 1465333859, 1902406224, 1164854838)
        private val IV2 = intArrayOf(909653298, 909193779, 925905208, 892483379)

        private fun IntArray.toByteArray(): ByteArray = ByteArray(size * 4).also { bytes ->
            forEachIndexed { index, value ->
                bytes[index * 4] = (value shr 24).toByte()
                bytes[index * 4 + 1] = (value shr 16).toByte()
                bytes[index * 4 + 2] = (value shr 8).toByte()
                bytes[index * 4 + 3] = value.toByte()
            }
        }

        private val KEY_IV_PAIRS = listOf(
            KEY.encodeToByteArray() to IV.toByteArray(),
            KEY2.encodeToByteArray() to IV2.toByteArray(),
        )

        fun decryptSubtitleData(subtitleData: String): String {
            val chunks = subtitleData.split(CHUNK_REGEX)
                .filter { it.isNotBlank() }
                .map { it.trim() }

            var decryptedCount = 0
            val decrypted = chunks.mapIndexed { index, chunk ->
                val parts = chunk.lines()
                val text = parts.drop(1)
                val d = text.joinToString("\n") { line ->
                    val decryptedLine = decryptLine(line)
                    if (decryptedLine.isNotBlank()) decryptedCount++
                    decryptedLine
                }
                "${index + 1}\n${parts.first()}\n$d"
            }.joinToString("\n\n")

            if (chunks.isNotEmpty() && decryptedCount == 0) {
                error("Failed to decrypt subtitles: no cues could be decrypted")
            }

            return decrypted
        }

        @OptIn(ExperimentalEncodingApi::class)
        fun decryptLine(encryptedB64: String): String {
            val trimmed = encryptedB64.trim()
            if (trimmed.isBlank()) return ""
            val encryptedBytes = runCatching { Base64.Mime.decode(trimmed) }.getOrNull() ?: return ""
            for ((key, iv) in KEY_IV_PAIRS) {
                val decoded = runCatching {
                    AesCbc.decrypt(encryptedBytes, key, iv).decodeToString()
                }.getOrNull()
                if (decoded != null) return decoded
            }
            return ""
        }
    }
}
