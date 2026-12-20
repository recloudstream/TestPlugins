// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.net.URI
import java.net.URISyntaxException
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal data class AniWaveSavedEpisode(val seriesUrl: String, val number: Int, val dubbed: Boolean)

internal class AniWaveDubMatch(
    private val search: suspend (String) -> List<AniWaveCxCard>,
    private val detail: suspend (String) -> AniWaveCxDetail?,
    private val knownCatalog: List<AniWaveCxCard> = emptyList(),
) {
    private data class Label(val title: String, val dubbed: Boolean?)
    private data class EpisodeLabel(val series: Label, val number: Int)
    private data class EpisodeIdentity(val titleKey: String, val dubbed: Boolean, val titleEdition: Boolean?)
    private data class Identity(val url: String, val label: Label, val year: Int?)
    private data class Cached(val time: Long, val series: AniWaveCxDetail)
    private data class KnownSeason(val id: Int, val watch: String, val premiereYear: Int? = null)
    private val matches = LinkedHashMap<Identity, Cached>(16, 0.75f, true)

    suspend fun catalogTitle(title: String, year: Int, format: String): AniWaveCxDetail? {
        val label = titleLabel(title)?.takeIf { it.dubbed == null } ?: return null
        val known = knownCatalog.filter { sameSeries(label.title, year, it, format) }.distinctBy { it.id }.singleOrNull()
        if (known != null) {
            verifiedDetail(known.id, known.url, label.title, year, format = format)?.let { return it }
        }
        val candidate = search(label.title).filter { sameSeries(label.title, year, it, format) }
            .distinctBy { it.id }.singleOrNull() ?: return null
        return verifiedDetail(candidate.id, candidate.url, label.title, year, format = format)
    }

    fun catalogEpisodes(numbers: Set<Int>, matched: AniWaveCxDetail): List<AniWaveCxEpisode> =
        matched.episodes.groupBy { it.number }.values.mapNotNull { it.singleOrNull() }.filter {
            it.number in numbers && !specialEpisode.matches(it.title.orEmpty().trim())
        }

    suspend fun series(legacy: AniWaveDetail): AniWaveCxDetail? {
        val label = seriesLabel(legacy) ?: return null
        val title = label.title
        val identity = Identity(legacy.card.url, label, legacy.year)
        synchronized(matches) {
            matches[identity]?.takeIf { System.nanoTime() - it.time < CACHE_NANOS }?.let { return it.series }
        }
        // These catalog identities were verified independently of the site's autocomplete.
        val knownSeason = when (legacy.card.url.trimEnd('/')) {
            SOLO_S2_SUB -> soloSeason.takeIf { label.dubbed == false }
            SOLO_S2_DUB -> soloSeason.takeIf { label.dubbed == true }
            DARK_SUMMONER_SUB -> darkSummoner.takeIf {
                label.dubbed == false && legacy.year == it.premiereYear && key(title) == key(DARK_SUMMONER_TITLE)
            }
            else -> null
        }
        return try {
            val known = knownSeason?.let { verifiedDetail(it.id, it.watch, title, legacy.year, it.premiereYear) }
            val matched = known ?: run {
                val candidate = search(title).filter { sameSeries(title, legacy.year, it) }
                    .distinctBy { it.id }.singleOrNull() ?: return null
                // Both watch URLs would address the same detail endpoint.
                if (candidate.id == knownSeason?.id) return null
                verifiedDetail(candidate.id, candidate.url, title, legacy.year) ?: return null
            }
            // Cache catalog identity briefly between adjacent saved episodes. Players resolve afresh.
            synchronized(matches) {
                matches[identity] = Cached(System.nanoTime(), matched)
                if (matches.size > 16) matches.remove(matches.keys.first())
            }
            matched
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The saved .si title remains usable during a .cx catalog outage.
            null
        }
    }

    private suspend fun verifiedDetail(
        id: Int, url: String, title: String, year: Int?, premiereYear: Int? = null, format: String = "TV",
    ): AniWaveCxDetail? {
        val record = try {
            detail(url)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return null
        if (record.card.id != id || !sameSeries(title, year, record.card, format)) return null
        val declaredYear = record.year ?: record.card.year
        if (premiereYear != null) {
            if (key(record.card.title) != key(title)) return null
            // This title's .cx catalog omits its year but publishes the first episode's air date.
            val premiere = record.episodes.singleOrNull { it.number == 1 }?.airDate
            if (premiere != null && !premiere.startsWith("$premiereYear-")) return null
            if (declaredYear == null && premiere != null) return record.copy(year = premiereYear)
        }
        return record.takeIf { declaredYear == year }
    }

    fun episode(
        legacy: AniWaveDetail,
        sourceEpisode: AniWaveEpisode,
        matched: AniWaveCxDetail,
    ): AniWaveCxEpisode? {
        val identity = episodeIdentity(legacy, matched) ?: return null
        val number = sourceEpisode.number ?: return null
        if (legacy.episodes.singleOrNull { it.number == number } != sourceEpisode) return null
        val alternative = matched.episodes.singleOrNull { it.number == number } ?: return null
        return alternative.takeIf { identity.matches(sourceEpisode, it) }
    }

    fun alignedEpisodes(
        legacy: AniWaveDetail,
        matched: AniWaveCxDetail,
    ): Map<String, AniWaveCxEpisode> {
        val identity = episodeIdentity(legacy, matched) ?: return emptyMap()
        // Ambiguous episode numbers on either site cannot supply a fallback or its thumbnail.
        val originalCounts = legacy.episodes.groupingBy { it.number }.eachCount()
        val alternatives = matched.episodes.groupBy { it.number }
        return buildMap {
            for (episode in legacy.episodes) {
                val number = episode.number ?: continue
                if (originalCounts[number] != 1) continue
                val alternative = alternatives[number]?.singleOrNull() ?: continue
                if (identity.matches(episode, alternative)) put(episode.url, alternative)
            }
        }
    }

    private fun episodeIdentity(legacy: AniWaveDetail, matched: AniWaveCxDetail): EpisodeIdentity? {
        val series = seriesLabel(legacy) ?: return null
        val dubbed = series.dubbed ?: return null
        if (!sameSeries(series.title, legacy.year, matched.card) || (matched.year ?: matched.card.year) != legacy.year) return null
        return EpisodeIdentity(key(series.title), dubbed, titleLabel(legacy.card.title)?.dubbed)
    }

    private fun EpisodeIdentity.matches(source: AniWaveEpisode, alternative: AniWaveCxEpisode): Boolean {
        if (source.dubbed != dubbed || alternative.number <= 0) return false
        val record = episodeLabel(source.title.orEmpty()) ?: return false
        return record.number == alternative.number && key(record.series.title) == titleKey &&
            (record.series.dubbed ?: titleEdition) == dubbed && !specialEpisode.matches(alternative.title.orEmpty().trim())
    }

    // A pre-update episode bookmark contains only the watch URL. Use its named series link
    // in the episode header, excluding recommendation links and unverified URL slug guesses.
    fun parentSeries(page: Document): AniWaveSavedEpisode? {
        if (!sourcePath(page.location(), watchPath)) return null
        if (page.selectFirst("main.aw-watch-main") != null) return redesignedParentSeries(page)
        val header = page.select("article .epheader, article .megavid .mvelement").singleOrNull() ?: return null
        val heading = header.selectFirst("h1.entry-title")?.text() ?: return null
        val record = episodeLabel(heading) ?: return null
        val links = if (header.hasClass("epheader")) header.select(".entry-info a[href]") else {
            header.closest("article")?.select(".ts-breadcrumb [itemprop=itemListElement] a[href]") ?: return null
        }
        val parent = links.mapNotNull { link ->
            val label = titleLabel(link.text()) ?: return@mapNotNull null
            val url = link.absUrl("href")
            if (key(label.title) == key(record.series.title) && sourcePath(url, seriesPath)) url to label else null
        }.distinct().singleOrNull() ?: return null
        if (header.hasClass("mvelement")) {
            val allEpisodes = header.select(".naveps .nvsc a[href]").map { it.absUrl("href") }.distinct().singleOrNull()
            if (allEpisodes != parent.first) return null
        }
        val dubbed = record.series.dubbed ?: parent.second.dubbed ?: return null
        if (parent.second.dubbed != null && parent.second.dubbed != dubbed) return null
        return AniWaveSavedEpisode(parent.first, record.number, dubbed)
    }

    private fun redesignedParentSeries(page: Document): AniWaveSavedEpisode? {
        val main = page.select("main.aw-watch-main").singleOrNull() ?: return null
        val parent = main.select(".aw-watch-info h1 a[href]").singleOrNull() ?: return null
        val parentUrl = sourceLink(parent) ?: return null
        if (!sourcePath(parentUrl, seriesPath)) return null
        val label = titleLabel(parent.text()) ?: return null
        // The title heading no longer names the episode. Use the selected episode row,
        // requiring its URL, title and the player's episode label to agree.
        val selected = main.select(".aw-watch-numbers a[aria-current=page][href]").singleOrNull() ?: return null
        val selectedUrl = sourceLink(selected) ?: return null
        if (!sourcePath(selectedUrl, watchPath) || selectedUrl.trimEnd('/') != page.location().trimEnd('/')) return null
        val record = episodeLabel(selected.attr("title")) ?: return null
        if (siEpisodeNumber(URI(selectedUrl).rawPath) != record.number.toString() ||
            selected.attr("data-number").toIntOrNull() != record.number ||
            main.select(".aw-watch-current b").singleOrNull()?.text() != "Episode ${record.number}" ||
            key(label.title) != key(record.series.title)
        ) return null
        val dubbed = record.series.dubbed ?: label.dubbed ?: return null
        if (label.dubbed != null && label.dubbed != dubbed) return null
        return AniWaveSavedEpisode(parentUrl, record.number, dubbed)
    }

    private fun sourceLink(link: Element): String? = try {
        URI(link.baseUri()).resolve(URI(link.attr("href"))).toString()
    } catch (_: URISyntaxException) {
        null
    }

    fun edition(legacy: AniWaveDetail): Boolean? = seriesLabel(legacy)?.dubbed

    private fun seriesLabel(legacy: AniWaveDetail): Label? {
        if (legacy.card.kind != AniWaveKind.ANIME || legacy.year == null || !sourcePath(legacy.card.url, seriesPath)) return null
        val label = titleLabel(legacy.card.title) ?: return null
        // An unmarked series title needs an explicit, numbered episode edition.
        val dubbed = label.dubbed ?: legacy.episodes.firstNotNullOfOrNull { ep ->
            val record = episodeLabel(ep.title.orEmpty()) ?: return@firstNotNullOfOrNull null
            record.series.dubbed?.takeIf { it == ep.dubbed && record.number == ep.number && key(record.series.title) == key(label.title) }
        } ?: return null
        if (legacy.card.dubbed != null && legacy.card.dubbed != dubbed) return null
        if (legacy.episodes.any { it.dubbed != null && it.dubbed != dubbed }) return null
        return label.copy(dubbed = dubbed)
    }

    private fun sameSeries(title: String, year: Int?, card: AniWaveCxCard, format: String = "TV"): Boolean {
        if (card.id <= 0 || card.format != format || (card.year != null && card.year != year) ||
            audioEdition.containsMatchIn(card.title)
        ) return false
        val wanted = key(title)
        val primary = key(card.title)
        if (primary == wanted) return true
        // A shortened alias shared with a film, sequel or differently titled season is unsafe.
        if (primary.isBlank() || primary.startsWith("$wanted ") || primary.endsWith(" $wanted")) return false
        val sourceQualifiers = qualifiers.findAll(wanted).map { it.value }.toSet()
        if (qualifiers.findAll(primary).any { it.value !in sourceQualifiers }) return false
        return card.aliases.any { key(it) == wanted }
    }

    private fun titleLabel(value: String): Label? {
        val text = value.trim()
        val suffix = editionSuffix.find(text)
        val title = suffix?.let { text.substring(0, it.range.first).trim() } ?: text
        if (key(title).isBlank() || audioEdition.containsMatchIn(title)) return null
        return Label(title, suffix?.let { it.value.contains("dub", ignoreCase = true) })
    }

    private fun episodeLabel(value: String): EpisodeLabel? {
        val match = episodeTitle.matchEntire(value.trim()) ?: return null
        val series = titleLabel(match.groupValues[1]) ?: return null
        val number = match.groupValues[2].toIntOrNull() ?: return null
        val suffix = match.groups[3]?.value?.contains("dub", ignoreCase = true)
        if (suffix != null && series.dubbed != null && suffix != series.dubbed) return null
        return EpisodeLabel(series.copy(dubbed = suffix ?: series.dubbed), number)
    }

    private fun key(value: String): String = nonWord.replace(
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT), " ",
    ).trim()

    private fun sourcePath(value: String, path: Regex): Boolean = try {
        val uri = URI(value)
        uri.scheme == "https" && uri.host == "aniwave.si" && uri.port == -1 && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && path.matches(uri.rawPath.orEmpty())
    } catch (_: URISyntaxException) {
        false
    }

    private companion object {
        const val SOLO_S2_SUB = "https://aniwave.si/series/solo-leveling-season-2-arise-from-the-shadow"
        const val SOLO_S2_DUB = "https://aniwave.si/series/solo-leveling-season-2-arise-from-the-shadow-dub"
        val soloSeason = KnownSeason(176496, "https://aniwave.cx/watch/solo-leveling-season-2-arise-from-the-shadow-176496/ep-1")
        const val DARK_SUMMONER_SUB = "https://aniwave.si/series/im-dating-a-dark-summoner"
        const val DARK_SUMMONER_TITLE = "I'm Dating a Dark Summoner"
        val darkSummoner = KnownSeason(208025, "https://aniwave.cx/watch/i-m-dating-a-dark-summoner-208025/ep-1", 2026)
        const val CACHE_NANOS = 5 * 60 * 1_000_000_000L
        val editionSuffix = Regex("""(?:\s*\((?:english\s+)?(?:dub(?:bed)?|sub(?:bed)?)\)|\s+english\s+(?:dubbed|subbed))$""", RegexOption.IGNORE_CASE)
        val episodeTitle = Regex("""(.+?)\s+Episode\s+([1-9][0-9]*)(?:\s+((?:english\s+)?(?:dub(?:bed)?|sub(?:bed)?)))?""", RegexOption.IGNORE_CASE)
        val specialEpisode = Regex("""(?:special|recap|ova|ona|bonus episode)(?:\s+(?:episode\s+)?[0-9]+)?""", RegexOption.IGNORE_CASE)
        val audioEdition = Regex("""\([^()]*\b(?:dub(?:bed)?|sub(?:bed)?)\)|\s(?:dubbed|subbed)$""", RegexOption.IGNORE_CASE)
        val nonWord = Regex("""[^\p{L}\p{N}]+""")
        val qualifiers = Regex("""\b(?:(?:season|part|cour) (?:\d+|[ivx]+)|\d+(?:st|nd|rd|th) (?:season|part|cour))\b""")
        val watchPath = Regex("""/[\w-]+/?""")
        val seriesPath = Regex("""/series/[\w-]+/?""")
    }
}
