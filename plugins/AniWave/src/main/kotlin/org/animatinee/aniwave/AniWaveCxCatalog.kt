// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.Jsoup

internal enum class AniWaveCxShelf(val label: String, val tab: String? = null) {
    DUBBED("English Dubbed", "updated-dub"),
    CLASSICS("Anime Classics"),
    TRENDING("Trending on AniWave.cx", "trending"),
    UPDATED_SUB("Recently Subbed on AniWave.cx", "updated-sub");

    val data: String get() = if (this == DUBBED) name else "CX_$name"
}

internal data class AniWaveCxCard(
    val id: Int,
    val title: String,
    val url: String,
    val poster: String?,
    val format: String,
    val year: Int?,
    val aliases: List<String>,
)

internal data class AniWaveCxPage(val cards: List<AniWaveCxCard>, val hasNext: Boolean)

internal data class AniWaveCxEpisode(
    val number: Int,
    val title: String?,
    val poster: String?,
    val plot: String?,
    val airDate: String?,
)

internal data class AniWaveCxDetail(
    val card: AniWaveCxCard,
    val plot: String?,
    val banner: String?,
    val year: Int?,
    val genres: List<String>,
    val duration: Int?,
    val episodes: List<AniWaveCxEpisode>,
)

internal class AniWaveCxCatalog(
    baseUrl: String,
    private val get: suspend (String) -> String,
    private val postJson: suspend (String, String) -> String,
) {
    private val origin = URI(baseUrl.trimEnd('/'))
    private val mapper = ObjectMapper()

    // These cards stay browsable when the site's rotating widgets change or autocomplete is busy.
    // Episode metadata, audio options and playback still resolve live through each catalog ID.
    val classics = listOf(
        classic(1535, "Death Note", 2006, "/i/9/97/97b726328918cae635c20646ea6c45aa.jpg"),
        classic(20665, "Your Lie in April", 2014, "/i/0/04/042102d7490ac6d56a7fcb71c6f8edc1.jpg", "Shigatsu wa Kimi no Uso", "kimiuso", "四月は君の嘘"),
        classic(1, "Cowboy Bebop", 1998, "/i/c/c4/c4115efbec791c64b6f262875f40a6c5.png", "カウボーイビバップ"),
        classic(16918, "Silver Spoon", 2013, "/i/f/f2/f2ce20208dec97b17888f0aac71a278c.png", "Gin no Saji", "銀の匙"),
        classic(19363, "Silver Spoon Season 2", 2014, "/i/0/07/0722f01ff7557eda674088af2aa92cc9.png", "Gin no Saji 2", "銀の匙 2"),
        classic(19, "Monster", 2004, "/i/c/c7/c7d07c6726fb3e80a0d22543f22092f1.jpg"),
    )

    // These catalog identities can be verified through live details without depending on autocomplete.
    val verifiedTitles: List<AniWaveCxCard>
        get() = classics + AniWaveCxCard(21, "One Piece", watchUrl(21, "One Piece"), null,
            "TV", 1999, listOf("One Piece", "ONE PIECE"))

    private fun classic(id: Int, title: String, year: Int, poster: String, vararg aliases: String) =
        AniWaveCxCard(id, title, watchUrl(id, title), origin.resolve(poster).toString(), "TV", year, listOf(title, *aliases))

    private class ShelfPages {
        val lock = Mutex()
        var started = 0L
        val pages = mutableListOf<List<AniWaveCxCard>>()
        val ids = mutableSetOf<Int>()
        var nextSourcePage = 1
        var ended = false
    }

    private val states = AniWaveCxShelf.entries.filter { it.tab != null }.associateWith { ShelfPages() }

    suspend fun home(page: Int, shelf: AniWaveCxShelf): AniWaveCxPage {
        if (page < 1) return AniWaveCxPage(emptyList(), false)
        val tab = shelf.tab ?: return AniWaveCxPage(if (page == 1) classics else emptyList(), false)
        val state = states.getValue(shelf)
        return state.lock.withLock {
            val now = System.nanoTime()
            if (state.nextSourcePage == 1 || now - state.started >= TimeUnit.MINUTES.toNanos(5)) {
                state.started = now
                state.pages.clear()
                state.ids.clear()
                state.nextSourcePage = 1
                state.ended = false
            }
            // The widget wraps to its first page after the last. It supplies no next-page flag.
            while (!state.ended && state.pages.size < page) {
                val root = mapper.readTree(get("$origin/api/home-widget?tab=$tab&page=${state.nextSourcePage}"))
                val items = root?.get("items")
                if (root?.text("status") != "success" || items?.isArray != true) {
                    throw IOException("AniWave returned an unreadable category.")
                }
                val unseen = items.filter { it.positiveInt("id")?.let(state.ids::add) == true }
                state.nextSourcePage++
                if (unseen.isEmpty()) {
                    state.ended = true
                } else {
                    val cards = unseen.filterNot {
                        it.text("status") == "NOT_YET_RELEASED" || it.path("nextAiringEpisode").positiveInt("episode") == 1
                    }.mapNotNull(::card)
                    if (cards.isNotEmpty()) state.pages.add(cards)
                }
            }
            AniWaveCxPage(state.pages.getOrNull(page - 1).orEmpty(), page < state.pages.size || !state.ended)
        }
    }

    suspend fun search(query: String): List<AniWaveCxCard> {
        if (query.isBlank()) return emptyList()
        val request = mapper.createObjectNode().apply {
            put("query", SEARCH_QUERY)
            putObject("variables").put("search", query.trim())
        }
        val root = mapper.readTree(postJson("$origin/api/anilist", request.toString()))
        val media = root?.at("/data/Page/media")
        if (media?.isArray != true) throw IOException("AniWave search is unavailable.")
        return media.mapNotNull(::card).distinctBy { it.id }
    }

    suspend fun detail(url: String): AniWaveCxDetail? {
        val uri = try { URI(url) } catch (_: URISyntaxException) { return null }
        if (!origin.scheme.equals(uri.scheme, true) || !origin.host.equals(uri.host, true) ||
            uri.userInfo != null || uri.port != origin.port || uri.rawQuery != null ||
            (uri.rawFragment != null && uri.rawFragment != "dub")
        ) return null
        val id = WATCH_PATH.matchEntire(uri.rawPath.orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val root = mapper.readTree(get("$origin/api-proxy/info/$id?source=anilist"))
        val data = root?.get("data")
        if (root?.text("status") != "success" || data?.isObject != true) {
            throw IOException("AniWave title details are unavailable.")
        }
        val card = card(data)?.takeIf { it.id == id } ?: return null
        val utcDay = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())
        val nextEpisode = data.path("nextAiring").positiveInt("episode")
        val unreleased = data.text("status") in setOf("NOT_YET_RELEASED", "Not yet aired") || nextEpisode == 1
        // Playback identifies an episode solely by number. Conflicting records for one number
        // cannot be matched unambiguously, and a season's total can include unaired episodes.
        val episodes = if (unreleased) emptyList() else data.path("episodes").filter { it.isObject }.mapNotNull { ep ->
            val number = ep.positiveInt("episodeNumber") ?: return@mapNotNull null
            val date = ep.text("airDate")?.take(10)?.takeIf { ISO_DATE.matches(it) }
            if ((nextEpisode != null && number >= nextEpisode) || (date != null && date > utcDay)) return@mapNotNull null
            AniWaveCxEpisode(number, ep.text("title"), ep.image("thumbnail"), ep.plain("synopsis"), date)
        }.distinct().groupBy { it.number }.values.mapNotNull { it.singleOrNull() }.sortedBy { it.number }
        return AniWaveCxDetail(
            card, data.plain("synopsis") ?: data.plain("description"), data.image("banner") ?: data.image("fanart"),
            card.year, data.strings("genres"), data.positiveInt("duration"), episodes,
        )
    }

    private fun card(row: JsonNode): AniWaveCxCard? {
        val id = row.positiveInt("id") ?: return null
        val names = row.path("title")
        val titles = listOfNotNull(names.text("english"), names.text("romaji"), names.text("native"))
        val title = titles.firstOrNull() ?: return null
        val cover = row.path("coverImage")
        return AniWaveCxCard(
            id, title, watchUrl(id, title), row.image("poster") ?: cover.image("extraLarge") ?: cover.image("large"),
            row.text("format")?.uppercase(Locale.ROOT) ?: "UNKNOWN", row.positiveInt("year") ?: row.path("startDate").positiveInt("year"),
            (titles + row.strings("synonyms")).distinct(),
        )
    }

    private fun watchUrl(id: Int, title: String): String {
        val slug = SLUG_BREAK.replace(title.lowercase(Locale.ROOT), "-").trim('-')
        val segment = if (slug.isEmpty()) id.toString() else "$slug-$id"
        return "$origin/watch/$segment/ep-1"
    }

    private fun JsonNode.text(field: String) = get(field)?.takeIf { it.isTextual }?.textValue()?.trim()?.ifEmpty { null }
    private fun JsonNode.image(field: String): String? {
        val value = text(field) ?: return null
        val uri = try { URI(value) } catch (_: URISyntaxException) { return null }
        // The catalog serves artwork both from its own root and from HTTPS image hosts.
        val resolved = when {
            uri.isAbsolute -> uri
            value.startsWith("/") && !value.startsWith("//") -> origin.resolve(uri)
            else -> return null
        }
        return resolved.takeIf {
            it.scheme.equals("https", ignoreCase = true) && it.host != null && it.rawUserInfo == null &&
                (it.port == -1 || it.port in 1..65535)
        }?.toString()
    }
    private fun JsonNode.strings(field: String): List<String> = get(field)?.takeIf { it.isArray }?.mapNotNull {
        it.takeIf { value -> value.isTextual }?.textValue()?.trim()?.ifEmpty { null }
    }.orEmpty()
    private fun JsonNode.plain(field: String) = text(field)?.let { Jsoup.parseBodyFragment(it).text().ifBlank { null } }
    private fun JsonNode.positiveInt(field: String) =
        get(field)?.takeIf { it.isIntegralNumber && it.canConvertToInt() }?.intValue()?.takeIf { it > 0 }

    private companion object {
        val SLUG_BREAK = Regex("[^a-z0-9]+")
        val WATCH_PATH = Regex("/watch/(?:[a-z0-9]+(?:-[a-z0-9]+)*-)?([1-9][0-9]*)/ep-[1-9][0-9]*/?")
        val ISO_DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        // The public site's autocomplete uses this query. The static /filter page ignores the search term.
        val SEARCH_QUERY = """
            query (${'$'}search: String) {
              Page(page: 1, perPage: 10) {
                media(type: ANIME, search: ${'$'}search, sort: POPULARITY_DESC, isAdult: false) {
                  id title { romaji english } coverImage { large } episodes averageScore format startDate { year } siteUrl
                }
              }
            }
        """.trimIndent()
    }
}
