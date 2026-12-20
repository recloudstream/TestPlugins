// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.net.URI
import java.net.URISyntaxException
import org.jsoup.Jsoup

private val streamWatchPath = Regex("""/watch/([a-z0-9]+(?:-[a-z0-9]+)*-([1-9][0-9]*))(?:/ep-([1-9][0-9]*))?""")

internal data class AniWaveStreamWatch(val url: String, val slug: String, val id: Int, val number: Int?, val edition: String)

internal fun streamWatch(value: String): AniWaveStreamWatch? {
    val url = aniWaveUrl(value)?.takeIf { it.host == "aniwaves.stream" } ?: return null
    val path = streamWatchPath.matchEntire(url.encodedPath) ?: return null
    val id = path.groupValues[2].toIntOrNull() ?: return null
    val number = path.groups[3]?.value?.let { it.toIntOrNull() ?: return null }
    val edition = url.fragment ?: "all"
    if (edition !in setOf("all", "sub", "dub")) return null
    val slug = path.groupValues[1]
    return AniWaveStreamWatch("https://aniwaves.stream/watch/$slug", slug, id, number, edition)
}

internal data class AniWaveStreamTitle(
    val title: String,
    val year: Int,
    val format: String,
    val episodes: Set<Int>,
)

/** Reads the public title metadata only. Embedded players and scripts are not requested. */
internal class AniWaveStreamCatalog(private val get: suspend (String) -> String) {
    suspend fun detail(watch: AniWaveStreamWatch): AniWaveStreamTitle? {
        val page = Jsoup.parse(get(watch.url), watch.url)
        val root = page.select("#watch-page").singleOrNull() ?: return null
        if (root.attr("data-id").toIntOrNull() != watch.id || root.attr("data-slug") != watch.slug) return null
        val info = root.select("#w-info .binfo .info").singleOrNull() ?: return null
        val title = info.select("h1.title").singleOrNull()?.text()?.takeIf { it.isNotBlank() } ?: return null
        val fields = info.select(".bmeta > .meta > div").mapNotNull { field ->
            val label = field.ownText().trim().removeSuffix(":")
            val value = field.selectFirst("span")?.text() ?: return@mapNotNull null
            label to value
        }.toMap()
        val format = when (fields["Type"]) {
            "TV" -> "TV"
            "Movie" -> "MOVIE"
            "OVA" -> "OVA"
            "ONA" -> "ONA"
            "Special", "TV Special" -> "SPECIAL"
            else -> return null
        }
        val premiered = fields["Premiered"]?.let { YEAR.find(it)?.value?.toIntOrNull() }
        val aired = fields["Date aired"]?.let { YEAR.find(it)?.value?.toIntOrNull() }
        if (premiered != null && aired != null && premiered != aired) return null
        val year = premiered ?: aired ?: return null
        val episodes = root.select("#w-episodes .episodes a[href][data-num]").mapNotNull { row ->
            val number = row.attr("data-num").toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            // Validate the original URI: Jsoup's absUrl can discard credentials.
            val linkedUrl = try {
                URI(row.baseUri()).resolve(URI(row.attr("href"))).toString()
            } catch (_: URISyntaxException) { return@mapNotNull null }
            val linked = streamWatch(linkedUrl) ?: return@mapNotNull null
            number.takeIf { linked.id == watch.id && linked.slug == watch.slug && linked.number == number }
        }.groupingBy { it }.eachCount().filterValues { it == 1 }.keys
        if (watch.number != null && watch.number !in episodes) return null
        return AniWaveStreamTitle(title, year, format, episodes)
    }

    private companion object {
        val YEAR = Regex("""\b(?:19|20)\d{2}\b""")
    }
}
