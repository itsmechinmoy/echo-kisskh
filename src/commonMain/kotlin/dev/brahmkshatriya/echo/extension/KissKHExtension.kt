package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.Extension
import dev.brahmkshatriya.echo.dsl.extension
import dev.brahmkshatriya.echo.models.Album
import dev.brahmkshatriya.echo.models.ByteChunkReader
import dev.brahmkshatriya.echo.models.ChoiceOption
import dev.brahmkshatriya.echo.models.ItemAction
import dev.brahmkshatriya.echo.models.Lyrics
import dev.brahmkshatriya.echo.models.QuickSearchItem
import dev.brahmkshatriya.echo.models.SeekableByteStream
import dev.brahmkshatriya.echo.models.StandardFeedItem
import dev.brahmkshatriya.echo.models.StreamMedia
import dev.brahmkshatriya.echo.models.Streamable
import dev.brahmkshatriya.echo.models.Track
import dev.brahmkshatriya.echo.models.toFeedPage
import dev.brahmkshatriya.echo.models.toImageSource
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLQueryComponent
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.Json

@Extension("kisskh")
val kisskh = extension {
    val domain by settings.choice(
        key = "preferred_domain",
        title = "Preferred Domain",
        options = DOMAIN_ENTRIES.map { ChoiceOption("https://$it", it) },
        default = "https://${DOMAIN_ENTRIES.first()}",
        summary = "Choose the domain to access KissKH",
    )
    val preferredQuality by settings.choice(
        key = "preferred_quality",
        title = "Preferred Quality",
        options = QUALITY_OPTIONS.map { ChoiceOption(it, "${it}p") },
        default = "1080",
        summary = "Preferred video streaming quality",
    )
    val hideUnaired by settings.switch(
        key = "pref_hide_unaired_episodes",
        title = "Hide Unaired Episodes",
        default = true,
        summary = "Hide upcoming episodes that only have a countdown timer",
    )

    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    val videoKeyCache = mutableMapOf<String, String>()
    val subKeyCache = mutableMapOf<String, String>()

    fun baseUrl(): String = domain.value.removeSuffix("/")

    suspend fun httpGet(url: String, sendBaseHeaders: Boolean = true): String {
        val base = baseUrl()
        val response = http.get(url) {
            header("User-Agent", USER_AGENT)
            if (sendBaseHeaders) {
                header("Referer", "$base/")
                header("Origin", base)
            }
        }
        check(response.status.value in 200..299) { "HTTP ${response.status.value} for $url" }
        return response.bodyAsText()
    }

    suspend fun decryptSub(subUrl: String): String =
        SubDecryptor(http, baseUrl()).decryptToString(subUrl)

    fun fixUrl(url: String): String? {
        val base = baseUrl()
        return when {
            url.isBlank() -> null
            url.startsWith("http") -> url
            url.startsWith("//") -> "https:$url"
            url.contains("https://") -> url.substring(url.indexOf("https://"))
            url.contains("http://") -> url.substring(url.indexOf("http://"))
            url.startsWith("/") -> "$base$url"
            else -> url
        }
    }

    fun String?.toProxiedImageSource() = this?.takeIf { it.isNotBlank() }?.let { raw ->
        val url = if (raw.startsWith("https://wsrv.nl/?url=") || raw.startsWith("http://wsrv.nl/?url=")) {
            raw
        } else {
            val fullUrl = when {
                raw.startsWith("//") -> "https:$raw"
                raw.startsWith("/") -> "${baseUrl()}$raw"
                else -> raw
            }
            "https://wsrv.nl/?url=$fullUrl"
        }
        url.toImageSource()
    }

    suspend fun requestVideoKey(id: String): String {
        videoKeyCache[id]?.let { return it }
        val body = httpGet("$KISSKH_API$id&version=2.8.10", sendBaseHeaders = false)
        val key = json.decodeFromString<KeyResponseDto>(body).key
            ?: error("Failed to get video key")
        videoKeyCache[id] = key
        return key
    }

    suspend fun requestSubKey(id: String): String {
        subKeyCache[id]?.let { return it }
        val body = httpGet("$KISSKH_SUB_API$id&version=2.8.10", sendBaseHeaders = false)
        val key = json.decodeFromString<KeyResponseDto>(body).key
            ?: error("Failed to get subtitle key")
        subKeyCache[id] = key
        return key
    }

    suspend fun fetchEpisodeVideo(id: String): EpisodeVideoDto {
        val kkey = requestVideoKey(id)
        val body = httpGet("${baseUrl()}/api/DramaList/Episode/$id.png?err=false&ts=&time=&kkey=$kkey")
        return json.decodeFromString<EpisodeVideoDto>(body)
    }

    fun isCountdownWidget(videoUrl: String?, type: Int?): Boolean {
        if (type == TYPE_COUNTDOWN) return true
        if (videoUrl.isNullOrBlank()) return false
        return videoUrl.contains("tickcounter.com", ignoreCase = true) ||
            videoUrl.contains("/widget/countdown/", ignoreCase = true)
    }

    suspend fun getCountdownDetails(url: String?): String? = try {
        val widgetUrl = fixUrl(url ?: return null) ?: return null
        val html = httpGet(widgetUrl, sendBaseHeaders = false)
        val match = COUNTDOWN_REGEX.find(html) ?: return null
        val (dateStr, tzStr) = match.destructured
        "$dateStr ($tzStr)"
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    fun DramaItemDto.toAlbum(): Album? {
        val id = this.id?.toString() ?: return null
        val title = this.title?.takeIf { it.isNotBlank() } ?: return null
        return Album(
            id = id,
            title = title,
            cover = this.thumbnail.toProxiedImageSource(),
            actions = setOf(ItemAction.Share),
            extras = mapOf("dramaId" to id),
        )
    }

    suspend fun listPage(page: Int, order: String): Pair<List<Album>, String?> {
        val body = httpGet(
            "${baseUrl()}/api/DramaList/List?page=$page&type=0&sub=0&country=0&status=0&order=$order&pageSize=$PAGE_SIZE"
        )
        val response = json.decodeFromString<DramaPageDto>(body)
        val items = response.data.orEmpty().mapNotNull { it.toAlbum() }.distinctBy { it.id }
        val totalPages = ((response.totalCount ?: 0) + PAGE_SIZE - 1) / PAGE_SIZE
        val next = if (page < totalPages) (page + 1).toString() else null
        return items to next
    }

    suspend fun searchDramas(query: String): List<Album> {
        val encoded = query.trim().encodeURLQueryComponent()
        val body = httpGet("${baseUrl()}/api/DramaList/Search?q=$encoded&type=0")
        return json.decodeFromString<List<DramaItemDto>>(body)
            .mapNotNull { it.toAlbum() }
            .distinctBy { it.id }
    }

    suspend fun fetchSubtitles(episodeId: String): List<SubtitleItemDto> = try {
        val kkey = requestSubKey(episodeId)
        val body = httpGet("${baseUrl()}/api/Sub/$episodeId?kkey=$kkey")
        json.decodeFromString<List<SubtitleItemDto>>(body)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    suspend fun filterUnairedEpisodes(episodes: List<EpisodeDto>): List<EpisodeDto> {
        var firstAiredIndex = 0
        for ((index, ep) in episodes.withIndex()) {
            val epId = ep.id?.toString() ?: break
            val isUnaired = try {
                val dto = fetchEpisodeVideo(epId)
                isCountdownWidget(dto.video, dto.type)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                break
            }
            if (isUnaired) firstAiredIndex = index + 1 else break
        }
        return episodes.drop(firstAiredIndex)
    }

    fun List<Album>.toItems(): List<StandardFeedItem> = map { StandardFeedItem.Media(it) }

    home {
        feed {
            tabs("popular" to "Popular", "latest" to "Latest Updates")
            page { tab, cursor ->
                val page = cursor?.toIntOrNull() ?: 1
                val order = if (tab?.id == "latest") "2" else "1"
                val (items, next) = listPage(page, order)
                items.toItems().toFeedPage(nextCursor = next)
            }
        }
    }

    search {
        suggestions {
            load { query ->
                if (query.isBlank()) return@load emptyList<QuickSearchItem>()
                searchDramas(query).take(8).map { QuickSearchItem.Media(it) }
            }
            delete { }
        }
        feed { query ->
            page { _, cursor ->
                if (query.isBlank()) {
                    val page = cursor?.toIntOrNull() ?: 1
                    val (items, next) = listPage(page, "1")
                    items.toItems().toFeedPage(nextCursor = next)
                } else {
                    searchDramas(query).toItems().toFeedPage()
                }
            }
        }
    }

    albums {
        load { album ->
            val dramaId = album.id.substringAfter("id=").substringBefore("&")
            val body = httpGet("${baseUrl()}/api/DramaList/Drama/$dramaId?isq=false")
            val drama = json.decodeFromString<DramaDetailDto>(body)
            val desc = buildString {
                drama.status?.let { append("Status: $it\n") }
                drama.country?.let { append("Country: $it\n") }
                drama.type?.let { append("Type: $it\n") }
                drama.episodesCount?.let { append("Episodes: $it\n\n") }
                drama.description?.let { append(it) }
            }
            album.copy(
                title = drama.title ?: album.title,
                description = desc.ifBlank { null },
                cover = drama.thumbnail.toProxiedImageSource() ?: album.cover,
                actions = setOf(ItemAction.Share),
                extras = album.extras + ("dramaId" to dramaId),
            )
        }
        tracks { album, _ ->
            val dramaId = album.id.substringAfter("id=").substringBefore("&")
            val body = httpGet("${baseUrl()}/api/DramaList/Drama/$dramaId?isq=false")
            val drama = json.decodeFromString<DramaDetailDto>(body)
            val type = drama.type
            val episodesCount = drama.episodesCount ?: 1
            val status = drama.status.orEmpty().lowercase()
            val isAiringOrUpcoming = "ongoing" in status || "upcoming" in status

            val rawEpisodes = drama.episodes.orEmpty()
            val episodes = if (hideUnaired.value && isAiringOrUpcoming) {
                filterUnairedEpisodes(rawEpisodes)
            } else {
                rawEpisodes
            }

            episodes
                .sortedBy { it.number ?: 0.0 }
                .mapNotNull { ep ->
                    val episodeId = ep.id?.toString() ?: return@mapNotNull null
                    val number = ep.number?.toString()?.removeSuffix(".0") ?: "1"
                    val name = when {
                        type.isNullOrBlank() -> "Video $number"
                        (type.contains("Hollywood", ignoreCase = true) && episodesCount == 1) ||
                            type.contains("Movie", ignoreCase = true) -> "Movie"
                        else -> "Episode $number"
                    }
                    Track(
                        id = "${dramaId}_$episodeId",
                        title = name,
                        type = Track.Type.Video,
                        album = album,
                        cover = drama.thumbnail.toProxiedImageSource() ?: album.cover,
                        actions = setOf(ItemAction.Share),
                        extras = mapOf(
                            "dramaId" to dramaId,
                            "episodeId" to episodeId,
                        ),
                    )
                }
                .distinctBy { it.id }
                .toFeedPage()
        }
        feed { album ->
            page { _, _ ->
                val currentId = album.extras["dramaId"]
                    ?: album.id.substringAfter("id=").substringBefore("&")
                val shelves = mutableListOf<StandardFeedItem>()

                val baseTitle = extractBaseTitle(album.title)
                if (baseTitle.isNotBlank()) {
                    runCatching {
                        val seasonAlbums = searchDramas(baseTitle)
                            .filter { it.id != currentId }
                            .map { it.copy(subtitle = detectRelationFromTitle(it.title)) }
                        if (seasonAlbums.isNotEmpty()) {
                            shelves.add(
                                StandardFeedItem.Section(
                                    id = "seasons",
                                    title = "Seasons & Franchise",
                                    items = seasonAlbums,
                                )
                            )
                        }
                    }
                }

                runCatching {
                    val (popular, _) = listPage(1, "1")
                    val filtered = popular.filter { it.id != currentId }.take(20)
                    if (filtered.isNotEmpty()) {
                        shelves.add(
                            StandardFeedItem.Section(
                                id = "popular",
                                title = "Popular Dramas & Anime",
                                items = filtered,
                            )
                        )
                    }
                }

                shelves.toFeedPage()
            }
        }
    }

    tracks {
        load { track ->
            val episodeId = track.extras["episodeId"] ?: track.id.substringAfter("_")
            val qualityInt = preferredQuality.value.toIntOrNull() ?: 1080
            val streamables = mutableListOf(
                Streamable(
                    id = "server_$episodeId",
                    kind = Streamable.Kind.Video,
                    quality = qualityInt,
                    label = "KissKH Server",
                    extras = mapOf("episodeId" to episodeId),
                )
            )

            fetchSubtitles(episodeId).forEachIndexed { idx, sub ->
                val src = sub.src ?: return@forEachIndexed
                val label = sub.label ?: "Subtitle $idx"
                streamables.add(
                    Streamable(
                        id = "sub_${episodeId}_$idx",
                        kind = Streamable.Kind.Subtitle,
                        label = label,
                        extras = mapOf(
                            "subUrl" to src,
                            "label" to label,
                            "lang" to sub.land.orEmpty(),
                        ),
                    )
                )
            }

            track.copy(streamables = streamables)
        }
        stream { _, streamable ->
            val base = baseUrl()
            when (streamable.kind) {
                Streamable.Kind.Subtitle -> {
                    val subUrl = streamable.extras["subUrl"] ?: error("Subtitle URL not found")
                    val lang = streamable.extras["lang"]?.ifBlank { null }
                    if (subUrl.contains(".txt", ignoreCase = true)) {
                        val decrypted = decryptSub(subUrl)
                        StreamMedia.Raw(
                            stream = ByteArrayStream(decrypted.encodeToByteArray()),
                            mimeType = "application/x-subrip",
                        )
                    } else {
                        val format = when {
                            subUrl.contains(".vtt", ignoreCase = true) -> StreamMedia.Subtitle.SubtitleFormat.Vtt
                            subUrl.contains(".ass", ignoreCase = true) -> StreamMedia.Subtitle.SubtitleFormat.Ass
                            else -> StreamMedia.Subtitle.SubtitleFormat.Srt
                        }
                        StreamMedia.Subtitle(
                            url = subUrl,
                            format = format,
                            headers = mapOf("Referer" to "$base/", "Origin" to base, "User-Agent" to USER_AGENT),
                            language = lang,
                        )
                    }
                }
                else -> {
                    val episodeId = streamable.extras["episodeId"] ?: streamable.id.removePrefix("server_")
                    val videoDto = fetchEpisodeVideo(episodeId)

                    if (isCountdownWidget(videoDto.video, videoDto.type)) {
                        val countdown = getCountdownDetails(videoDto.video)
                        val message = if (countdown != null) {
                            "This episode has not aired yet ($countdown)"
                        } else {
                            "This episode has not aired yet (countdown timer active)"
                        }
                        error(message)
                    }

                    val rawVideoUrl = videoDto.video ?: error("No stream available for episode $episodeId")
                    val videoUrl = fixUrl(rawVideoUrl) ?: error("Invalid stream URL for episode $episodeId")
                    val format = if (videoUrl.contains(".m3u8", ignoreCase = true)) {
                        StreamMedia.Http.Format.Hls
                    } else {
                        StreamMedia.Http.Format.Progressive
                    }

                    StreamMedia.Http(
                        url = videoUrl,
                        headers = mapOf(
                            "Referer" to "$base/",
                            "Origin" to base,
                            "User-Agent" to USER_AGENT,
                        ),
                        format = format,
                        isVideo = true,
                    )
                }
            }
        }
    }

    lyrics {
        forTrack { track, _ ->
            val episodeId = track.extras["episodeId"] ?: track.id.substringAfter("_")
            fetchSubtitles(episodeId).mapIndexedNotNull { idx, sub ->
                val src = sub.src ?: return@mapIndexedNotNull null
                Lyrics(
                    id = "lyrics_${episodeId}_$idx",
                    title = sub.label ?: "Subtitle $idx",
                    subtitle = sub.land,
                    extras = mapOf("subUrl" to src),
                )
            }.toFeedPage()
        }
        load { lyrics ->
            val subUrl = lyrics.extras["subUrl"] ?: lyrics.id
            val content = if (subUrl.contains(".txt", ignoreCase = true)) {
                decryptSub(subUrl)
            } else {
                httpGet(subUrl)
            }
            lyrics.copy(content = Lyrics.Line(parseSubtitleToLines(content)))
        }
    }

    actions {
        share { item ->
            val base = baseUrl()
            when (item) {
                is Album -> {
                    val titleUri = item.title.replace(TITLE_URI_REGEX, "-")
                    "$base/Drama/$titleUri?id=${item.id}"
                }
                is Track -> {
                    val titleUri = (item.album?.title ?: item.title).replace(TITLE_URI_REGEX, "-")
                    val dramaId = item.extras["dramaId"] ?: item.album?.id ?: ""
                    val epId = item.extras["episodeId"] ?: ""
                    "$base/Drama/$titleUri?id=$dramaId&ep=$epId"
                }
                else -> base
            }
        }
    }
}

private class ByteArrayStream(private val data: ByteArray) : SeekableByteStream {
    override val contentLength: Long = data.size.toLong()
    override val seekable: Boolean = true

    override suspend fun open(offset: Long, length: Long?): ByteChunkReader {
        var pos = offset.toInt().coerceIn(0, data.size)
        val end = length?.let { (pos + it.toInt()).coerceAtMost(data.size) } ?: data.size
        return object : ByteChunkReader {
            override suspend fun read(maxBytes: Int): ByteArray? {
                if (pos >= end) return null
                val next = (pos + maxBytes).coerceAtMost(end)
                return data.copyOfRange(pos, next).also { pos = next }
            }

            override suspend fun close() {}
        }
    }
}

internal fun parseSubtitleToLines(content: String): List<Lyrics.LineLyric> {
    val items = mutableListOf<Lyrics.LineLyric>()
    val lines = content.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i].trim()
        val match = TIMESTAMP_REGEX.find(line)
        if (match != null) {
            val startMs = toMillis(match, 1)
            val endMs = toMillis(match, 5)
            val textBuilder = StringBuilder()
            i++
            while (i < lines.size && lines[i].isNotBlank()) {
                val textLine = lines[i].trim()
                if (!TIMESTAMP_REGEX.matches(textLine) && !textLine.matches(DIGITS_REGEX)) {
                    if (textBuilder.isNotEmpty()) textBuilder.append("\n")
                    textBuilder.append(textLine.replace(HTML_TAG_REGEX, ""))
                }
                i++
            }
            val text = textBuilder.toString().trim()
            if (text.isNotBlank()) {
                items.add(Lyrics.LineLyric(startMs, maxOf(endMs, startMs + 500), text))
            }
        } else {
            i++
        }
    }
    return items
}

private fun toMillis(match: MatchResult, groupStart: Int): Long {
    val hours = match.groupValues[groupStart].toLongOrNull() ?: 0L
    val minutes = match.groupValues[groupStart + 1].toLongOrNull() ?: 0L
    val seconds = match.groupValues[groupStart + 2].toLongOrNull() ?: 0L
    val millis = match.groupValues[groupStart + 3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
    return ((hours * 3600 + minutes * 60 + seconds) * 1000) + millis
}

private fun extractBaseTitle(title: String): String {
    val parts = title.split(" - ")
    val mainPart = if (parts.size > 1) parts.last() else parts.first()
    return mainPart
        .replace(Regex("""(?i)\s*(?:Season|\bS\b|\bSS\b|\bPart|\bCour|\bChapter)\s*\d+.*"""), "")
        .replace(Regex("""(?i)\s*\d+(?:st|nd|rd|th)\s*Season.*"""), "")
        .replace(Regex("""(?i)\s*:\s*(?:Workshop Battle|Final Season|Entertainment District|Swordsmith Village|Hashira Training|Shibuya Incident|Invasion).*"""), "")
        .replace(Regex("""\s*\(\d{4}\).*"""), "")
        .replace(Regex("""\s*\([^\)]*\)"""), "")
        .trim()
}

private fun detectRelationFromTitle(title: String): String = when {
    Regex("""(?i)\b(?:Season\s*1|1st\s*Season)\b""").containsMatchIn(title) -> "Season 1"
    Regex("""(?i)\b(?:Season\s*2|2nd\s*Season)\b""").containsMatchIn(title) -> "Season 2"
    Regex("""(?i)\b(?:Season\s*3|3rd\s*Season)\b""").containsMatchIn(title) -> "Season 3"
    Regex("""(?i)\b(?:Season\s*4|4th\s*Season)\b""").containsMatchIn(title) -> "Season 4"
    Regex("""(?i)\b(?:Season\s*5|5th\s*Season)\b""").containsMatchIn(title) -> "Season 5"
    Regex("""(?i)\b(?:Season\s*6|6th\s*Season)\b""").containsMatchIn(title) -> "Season 6"
    Regex("""(?i)\b(?:Final\s*Season|Part\s*2|Part\s*3|Cour\s*2)\b""").containsMatchIn(title) ->
        Regex("""(?i)\b(Final\s*Season|Part\s*\d+|Cour\s*\d+)\b""").find(title)?.value?.trim() ?: "Sequel"
    Regex("""(?i)\b(?:Movie|The\s*Movie|Film)\b""").containsMatchIn(title) -> "Movie"
    Regex("""(?i)\b(?:OVA|OAD|Special|Side\s*Story)\b""").containsMatchIn(title) -> "OVA / Special"
    Regex("""(?i)\b(?:Prequel|Prolog)\b""").containsMatchIn(title) -> "Prequel"
    Regex("""(?i)\b(?:Sequel)\b""").containsMatchIn(title) -> "Sequel"
    Regex("""(?i)\b(?:Spin-off|Spinoff)\b""").containsMatchIn(title) -> "Spin-off"
    else -> "Franchise"
}

private const val PAGE_SIZE = 40
private const val TYPE_COUNTDOWN = 2
private const val USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

private const val KISSKH_API =
    "https://script.google.com/macros/s/AKfycbzn8B31PuDxzaMa9_CQ0VGEDasFqfzI5bXvjaIZH4DM8DNq9q6xj1ALvZNz_JT3jF0suA/exec?id="
private const val KISSKH_SUB_API =
    "https://script.google.com/macros/s/AKfycbyq6hTj0ZhlinYC6xbggtgo166tp6XaDKBCGtnYk8uOfYBUFwwxBui0sGXiu_zIFmA/exec?id="

private val DOMAIN_ENTRIES = listOf(
    "kisskh.do",
    "kisskh.is",
    "kisskh.ovh",
    "kisskh.co",
    "kisskh.id",
    "kisskh.la",
)
private val QUALITY_OPTIONS = listOf("1080", "720", "480", "360")
private val TITLE_URI_REGEX = Regex("[^a-zA-Z0-9]")
private val DIGITS_REGEX = Regex("""^\d+$""")
private val HTML_TAG_REGEX = Regex("<[^>]*>")
private val COUNTDOWN_REGEX =
    Regex("""window\.countdown\("([^"]+)",\s*"[^"]*",\s*\d+,\s*"[^"]*",\s*"([^"]+)"""")
private val TIMESTAMP_REGEX =
    Regex("""(?:(\d{1,2}):)?(\d{2}):(\d{2})[,.](\d{2,3})\s*-->\s*(?:(\d{1,2}):)?(\d{2}):(\d{2})[,.](\d{2,3})""")
