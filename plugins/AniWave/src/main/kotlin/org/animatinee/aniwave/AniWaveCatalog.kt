// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

internal enum class AniWaveKind { ANIME, MOVIE, OVA }

internal enum class AniWaveShelf(
    val label: String,
    private val path: String,
    private val query: String = "",
    private val genre: String? = null,
) {
    LATEST("Recently Updated", "/series/", "status=&type=&order=update"),
    POPULAR("Popular", "/series/", "status=&type=&order=popular"),
    ACTION("Action", "/genres/action/"),
    COMEDY("Comedy", "/genres/comedy/"),
    FANTASY("Fantasy", "/genres/fantasy/"),
    MYSTERY("Mystery", "/genres/mystery/"),
    ROMANCE("Romance", "/genres/romance/"),
    ECCHI("Ecchi", "/series/", "status=&type=&order=update", genre = "ecchi"),
    EROTICA("Erotica", "/series/", "status=&type=&order=update", genre = "erotica"),
    SCI_FI("Sci-Fi", "/genres/sci-fi/"),
    MOVIES("Movies", "/series/", "status=&type=movie&order=update"),
    DUBBED("English Dubbed (playback unverified)", "/", "s=Dub");

    // Keep the existing archive request usable after an extension update.
    val data: String get() = if (this == LATEST) "catalog" else name

    fun path(page: Int): String {
        if (path == "/series/") {
            val pageParam = if (page == 1) "" else "page=$page&"
            // The search form submits genre[], and the publisher's Next link indexes it as genre[0].
            val genreParam = when {
                genre == null -> ""
                page == 1 -> "genre%5B%5D=$genre&"
                else -> "genre%5B0%5D=$genre&"
            }
            return "$path?$pageParam$genreParam$query"
        }
        val pagePath = if (page == 1) path else "${path}page/$page/"
        return if (query.isEmpty()) pagePath else "$pagePath?$query"
    }
}

internal data class AniWaveCard(
    val title: String,
    val url: String,
    val poster: String?,
    val kind: AniWaveKind,
    val dubbed: Boolean? = null,
)

internal data class AniWavePage(val cards: List<AniWaveCard>, val hasNext: Boolean)

internal data class AniWaveEpisode(
    val url: String,
    val number: Int?,
    val title: String?,
    val poster: String?,
    val dubbed: Boolean? = null,
)

internal data class AniWaveDetail(
    val card: AniWaveCard,
    val plot: String?,
    val year: Int?,
    val tags: List<String>,
    val episodes: List<AniWaveEpisode>,
    val durationMinutes: Int? = null,
)

internal class AniWaveCatalog(baseUrl: String, private val get: suspend (String) -> String) {
    private val base = baseUrl.trimEnd('/')
    private val origin = URI(base)

    suspend fun home(page: Int, shelf: AniWaveShelf = AniWaveShelf.LATEST): AniWavePage {
        if (page < 1) return AniWavePage(emptyList(), false)
        val result = listing(base + shelf.path(page), URI(base + shelf.path(page + 1)))
        // The source's Dub search can also match words in a title or description.
        return if (shelf == AniWaveShelf.DUBBED) {
            result.copy(cards = result.cards.filter { it.dubbed == true })
        } else result
    }

    suspend fun search(query: String): List<AniWaveCard> {
        if (query.isBlank()) return emptyList()
        val term = URLEncoder.encode(query.trim(), "UTF-8")
        return listing("$base/?s=$term").cards
    }

    private suspend fun listing(url: String, expectedNext: URI? = null): AniWavePage {
        val doc = Jsoup.parse(get(url), url)
        val list = doc.selectFirst(".postbody .listupd")
            ?: throw IOException("AniWave did not return its title list.")
        val entries = list.select("article.bs .bsx > a[href]")
        if (entries.isEmpty() && list.selectFirst("h3")?.text() != "Not Found") {
            throw IOException("AniWave returned an unrecognized title list.")
        }
        val cards = entries.mapNotNull { link ->
            val titleUrl = link.siteUri("href")?.toString()?.let(::seriesUrl) ?: return@mapNotNull null
            val title = link.selectFirst(".tt h2")?.text()?.takeIf(String::isNotBlank)
                ?: return@mapNotNull null
            val kind = kind(link.selectFirst(".typez")?.text()) ?: return@mapNotNull null
            if (link.selectFirst(".epx")?.text().equals("Upcoming", ignoreCase = true)) return@mapNotNull null
            val badge = dubStatus(link.selectFirst(".sb")?.text())
            AniWaveCard(title, titleUrl, poster(link), kind, dubStatus(title, badge))
        }.distinctBy { it.url }
        val hasNext = expectedNext != null &&
            doc.select(".postbody .hpage a.r[href], .postbody .pagination a.next.page-numbers[href]")
                .any { it.siteUri("href") == expectedNext }
        return AniWavePage(cards, hasNext)
    }

    suspend fun detail(url: String): AniWaveDetail? {
        val titleUrl = seriesUrl(url) ?: return null
        val doc = Jsoup.parse(get(titleUrl), titleUrl)
        val modern = doc.selectFirst("main.aw-series")
        val info = modern ?: doc.selectFirst(".postbody .bigcontent") ?: return null
        val titleSelector = if (modern != null) ".aws-summary h1" else ".infox h1.entry-title"
        val title = info.selectFirst(titleSelector)?.text()?.takeIf(String::isNotBlank) ?: return null
        val fields = info.select(if (modern != null) ".aws-facts > div" else ".spe > span").mapNotNull { field ->
            val key = field.selectFirst(if (modern != null) "dt" else "b")?.text() ?: return@mapNotNull null
            val value = if (modern != null) field.selectFirst("dd")?.text() ?: return@mapNotNull null
                else field.text().removePrefix(key).trim()
            key.removeSuffix(":") to value
        }.toMap()
        val kind = kind(fields["Type"]) ?: return null
        val poster = if (modern != null) {
            info.selectFirst(".aws-hero > img.aws-poster[src]")?.siteUri("src")?.toString()
        } else info.selectFirst(".thumb")?.let(::poster)
        val badge = modern?.select(".aws-badges > span")?.firstNotNullOfOrNull { dubStatus(it.text()) }
        val edition = dubStatus(title, badge)
        val links = if (modern != null) info.select(".aws-episodes > a.aws-episode[href]")
            else doc.select(".eplister > ul > li > a[href]")
        val episodes = links.mapNotNull { link ->
            val episodeUrl = link.siteUri("href")?.takeIf { WATCH_PATH.matches(it.path) }
                ?: return@mapNotNull null
            val name = (if (modern != null) link.attr("title") else link.selectFirst(".epl-title")?.text())
                ?.takeIf(String::isNotBlank)
            val listed = if (modern != null) link.attr("data-number") else link.selectFirst(".epl-num")?.text()
            val listedNumber = listed?.toBigDecimalOrNull()
            val pathNumber = siEpisodeNumber(episodeUrl.rawPath)
            // A mislabeled row must not claim the preceding episode's watch URL during deduplication.
            if (listedNumber != null && pathNumber != null && listedNumber.compareTo(pathNumber.toBigDecimal()) != 0) {
                return@mapNotNull null
            }
            val number = listed?.toIntOrNull()
            AniWaveEpisode(episodeUrl.toString(), number, name, poster, dubStatus(name, edition))
        }.distinctBy { it.url }.asReversed() // The publisher lists newest first, including fractional specials.

        return AniWaveDetail(
            card = AniWaveCard(title, titleUrl, poster, kind, episodes.map { it.dubbed }.distinct().singleOrNull()),
            plot = (modern?.selectFirst(".aws-synopsis") ?: doc.selectFirst(".postbody .synp .entry-content"))
                ?.text()?.takeIf(String::isNotBlank),
            year = fields["Released"]?.let { YEAR.find(it)?.value?.toIntOrNull() },
            tags = info.select(if (modern != null) ".aws-genres a" else ".genxed a").eachText().distinct(),
            episodes = episodes,
            durationMinutes = fields["Duration"]?.let { duration ->
                val hours = HOURS.find(duration)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val minutes = MINUTES.find(duration)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                (hours * 60 + minutes).takeIf { it > 0 }
            },
        )
    }

    private fun poster(container: Element): String? =
        container.selectFirst("img[src]")?.siteUri("src")?.toString()

    private fun Element.siteUri(attribute: String): URI? = try {
        // Jsoup's absUrl drops credentials. Validate the original URI components after resolution.
        this@AniWaveCatalog.siteUri(URI(baseUri()).resolve(URI(attr(attribute))).toString())
    } catch (_: URISyntaxException) {
        null
    }

    private fun seriesUrl(value: String): String? = siteUri(value)
        ?.takeIf { SERIES_PATH.matches(it.path) && it.rawQuery == null }
        ?.toString()?.trimEnd('/')?.plus("/")

    private fun siteUri(value: String): URI? {
        val uri = try { URI(value) } catch (_: URISyntaxException) { return null }
        return uri.takeIf {
            it.scheme.equals("https", true) && it.host.equals(origin.host, true) &&
                it.port == origin.port && it.rawUserInfo == null && it.rawFragment == null
        }
    }

    private fun kind(label: String?): AniWaveKind? = when (label?.trim()) {
        "Anime" -> AniWaveKind.ANIME
        "Movie" -> AniWaveKind.MOVIE
        "Special", "OVA" -> AniWaveKind.OVA
        else -> null
    }

    private fun dubStatus(label: String?, fallback: Boolean? = null): Boolean? {
        // A series can put (Dub) before the episode number. A later episode-specific label wins.
        val marker = AUDIO_MARKER.findAll(label.orEmpty()).lastOrNull() ?: return fallback
        val language = marker.value.trim().removeSurrounding("(", ")").trim()
        return when {
            DUB.matches(language) -> true
            SUB.matches(language) -> false
            else -> null // A qualified edition such as (Spanish Dub) has no English audio claim.
        }
    }

    private companion object {
        val SERIES_PATH = Regex("""/series/(?!\.{1,2}/?$)[^/]+/?""")
        val WATCH_PATH = Regex("""/(?!\.{1,2}/?$)[^/]+/?""")
        val YEAR = Regex("""\b\d{4}\b""")
        val HOURS = Regex("""(\d+)\s*hr""")
        val MINUTES = Regex("""(\d+)\s*min""")
        val AUDIO_MARKER = Regex(
            """\([^()]*\b(?:dub(?:bed)?|sub(?:bed)?)\s*\)|\b(?:[\p{L}-]+\s+)?(?:dub(?:bed)?|sub(?:bed)?)\s*$""",
            RegexOption.IGNORE_CASE,
        )
        val DUB = Regex("""(?:English\s+)?Dub(?:bed)?""", RegexOption.IGNORE_CASE)
        val SUB = Regex("""(?:English\s+)?Sub(?:bed)?""", RegexOption.IGNORE_CASE)
    }
}
