// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.addDubStatus
import com.lagradost.cloudstream3.addEpisodes
import com.lagradost.cloudstream3.newAnimeLoadResponse
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup

// Keep the same client identity from the guest player request through MP4 startup and seeking.
private const val GUEST_USER_AGENT = "AniMatinee-AniWave/1.0 (CloudStream)"
private const val CX_ORIGIN = "https://aniwave.cx"
private val guestCxPlayback = AniWaveCxPlayback()
private val cxWatchPath = Regex("""/watch/(?:([a-z0-9]+(?:-[a-z0-9]+)*)-)?([1-9][0-9]*)/ep-([1-9][0-9]*)""")
private val videoHeight = Regex("""(?i)\b(\d{3,4})p\b""")

private enum class CxEdition(val key: String, val audioChoices: List<Boolean>) {
    ALL("all", listOf(true, false)), DUB("dub", listOf(true)), SUB("sub", listOf(false));

    companion object {
        fun single(dubbed: Boolean) = if (dubbed) DUB else SUB
    }
}

private data class CxWatch(val id: Int, val number: Int, val title: String, val edition: CxEdition)

private fun cxWatch(value: String): CxWatch? {
    val url = aniWaveUrl(value)?.takeIf { it.host == "aniwave.cx" } ?: return null
    val path = cxWatchPath.matchEntire(url.encodedPath) ?: return null
    val id = path.groupValues[2].toIntOrNull() ?: return null
    val number = path.groupValues[3].toIntOrNull() ?: return null
    val key = url.fragment?.substringBefore('|') ?: CxEdition.ALL.key
    val edition = CxEdition.entries.firstOrNull { it.key == key } ?: return null
    val title = url.fragment?.substringAfter('|', "").orEmpty().ifBlank { path.groupValues[1].replace('-', ' ') }
    return CxWatch(id, number, title, edition)
}

private fun cxEpisodeUrl(card: AniWaveCxCard, number: Int, edition: CxEdition): String {
    // The fragment is local bookmark data. The dated media URL is resolved at play time.
    val watch = card.url.substringBeforeLast("/ep-") + "/ep-$number"
    return checkNotNull(watch.toHttpUrlOrNull()).newBuilder().fragment("${edition.key}|${card.title}").build().toString()
}

private suspend fun <T> available(block: suspend () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

internal class AniWaveProvider(
    private val get: suspend (String) -> String,
    postJson: suspend (String, String) -> String,
    hasCxDub: suspend (Int, Int, String) -> Boolean = guestCxPlayback::hasDub,
    private val resolveCx: suspend (Int, Int, Boolean, String, Int?) -> AniWaveCxOptions = guestCxPlayback::resolve,
) : MainAPI() {
    constructor(get: suspend (String) -> String = ::aniWaveGuestPage) : this(get, ::aniWaveGuestJson)
    override var name = "AniWave"
    override var mainUrl = CX_ORIGIN
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)
    override val hasMainPage = true
    override val mainPage = AniWaveCxShelf.entries.map { MainPageData(name = it.label, data = it.data) }
    override val hasDownloadSupport = false
    override val hasChromecastSupport = false

    private val catalog = AniWaveCatalog("https://aniwave.si", get)
    private val playback = AniWavePlayback(get)
    private val cx = AniWaveCxCatalog(CX_ORIGIN, get, postJson)
    private val streamCatalog = AniWaveStreamCatalog(get)
    private val match = AniWaveDubMatch(cx::search, cx::detail, cx.verifiedTitles)
    private val dubGaps = AniWaveDubGaps(hasCxDub)

    private val AniWaveKind.tvType: TvType
        get() = when (this) {
            AniWaveKind.ANIME -> TvType.Anime
            AniWaveKind.MOVIE -> TvType.AnimeMovie
            AniWaveKind.OVA -> TvType.OVA
        }

    private fun card(item: AniWaveCard) =
        newAnimeSearchResponse(item.title, item.url, item.kind.tvType, fix = false) {
            posterUrl = item.poster
            item.dubbed?.let { addDubStatus(it) }
        }

    private fun cxType(format: String) = when (format) {
        "MOVIE" -> TvType.AnimeMovie
        "OVA" -> TvType.OVA
        else -> TvType.Anime
    }

    private fun cxCard(
        item: AniWaveCxCard,
        dubOnly: Boolean,
        disambiguate: Boolean = false,
        edition: CxEdition = if (dubOnly) CxEdition.DUB else CxEdition.ALL,
    ): SearchResponse {
        val title = if (disambiguate) "${item.title} (AniWave.cx)" else item.title
        val url = if (edition == CxEdition.ALL) item.url else item.url + "#${edition.key}"
        return newAnimeSearchResponse(title, url, cxType(item.format), fix = false) {
            posterUrl = item.poster
            if (edition == CxEdition.DUB) addDubStatus(true)
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val cxShelf = AniWaveCxShelf.entries.firstOrNull { it.data == request.data }
        if (cxShelf != null) {
            val result = available { cx.home(page, cxShelf) }
                ?: return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
            if (result.cards.isEmpty()) return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
            return newHomePageResponse(request, result.cards.map { cxCard(it, dubOnly = cxShelf == AniWaveCxShelf.DUBBED) }, hasNext = result.hasNext)
        }
        val shelf = AniWaveShelf.entries.firstOrNull { it.data == request.data }
            ?: throw ErrorLoadingException("This AniWave category is unavailable.")
        val result = available { catalog.home(page, shelf) }
            ?: return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
        if (page == 1 && result.cards.isEmpty()) {
            return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
        }
        return newHomePageResponse(request, result.cards.map(::card), hasNext = result.hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val term = query.trim().takeIf { it.isNotEmpty() } ?: return emptyList()
        if (term.toHttpUrlOrNull() != null) return searchUrl(term)
        val newer = available { cx.search(term) }
        val classics = cx.classics.filter { card -> card.aliases.any { it.contains(term, ignoreCase = true) } }
        if (newer == null && classics.isEmpty()) throw ErrorLoadingException("Unable to search the AniWave catalog.")
        return (newer.orEmpty() + classics).distinctBy { it.id }.map { cxCard(it, false) }
    }

    private suspend fun searchUrl(value: String): List<SearchResponse> {
        val url = aniWaveUrl(value)?.toString() ?: return emptyList()
        cxWatch(url)?.let { watch ->
            val detail = cx.detail(url.substringBefore('#')) ?: return emptyList()
            return listOf(cxCard(detail.card, watch.edition == CxEdition.DUB, edition = watch.edition))
        }
        streamWatch(url)?.let { watch ->
            val detail = streamMatch(watch)
            val edition = CxEdition.entries.single { it.key == watch.edition }
            return listOf(cxCard(detail.card, edition == CxEdition.DUB, edition = edition))
        }
        if (aniWaveUrl(url)?.host != "aniwave.si") return emptyList()
        val detail = catalog.detail(url) ?: run {
            val original = url.substringBefore('#')
            val path = original.toHttpUrlOrNull()?.encodedPath ?: return emptyList()
            if (siEpisodeNumber(path) == null) return emptyList()
            val page = Jsoup.parse(get(original), original)
            if (!page.matchesSiEpisode(path, null)) return emptyList()
            val parent = match.parentSeries(page) ?: return emptyList()
            catalog.detail(parent.seriesUrl)
        } ?: return emptyList()
        return listOf(card(detail.card))
    }

    override suspend fun load(url: String): LoadResponse {
        val canonical = aniWaveUrl(url)?.toString() ?: throw ErrorLoadingException("This AniWave URL is unavailable.")
        cxWatch(canonical)?.let { watch ->
            val detail = cx.detail(canonical.substringBefore('#')) ?: throw ErrorLoadingException("This AniWave.cx title is unavailable.")
            return cxDetail(detail, canonical, watch.edition)
        }
        streamWatch(canonical)?.let { watch ->
            val matched = streamMatch(watch)
            return cxDetail(matched, canonical, CxEdition.entries.single { it.key == watch.edition })
        }
        val detail = catalog.detail(canonical) ?: throw ErrorLoadingException("This AniWave title is unavailable.")
        val item = detail.card
        val type = item.kind.tvType
        val matched = match.series(detail)
        val dubbed = match.edition(detail)
        if (detail.episodes.isEmpty() && matched != null && matched.episodes.isNotEmpty() && dubbed != null) {
            return cxDetail(matched, canonical, CxEdition.single(dubbed)).also {
                val edition = if (dubbed) "English dub" else "Subbed playback"
                it.plot = listOfNotNull("AniWave.cx lists these episodes for the matching edition. $edition availability is checked when you play.", detail.plot ?: matched.plot).joinToString("\n\n")
            }
        }
        val alignedEpisodes = matched?.let { match.alignedEpisodes(detail, it) }.orEmpty()
        val extraDubs = if (dubbed == true && matched != null) {
            dubGaps.additions(detail, matched, alignedEpisodes.mapValues { it.value.number })
        } else emptyList()
        fun bookmark(ep: AniWaveEpisode): String {
            val edition = ep.dubbed?.let { CxEdition.single(it) } ?: return ep.url
            val number = alignedEpisodes[ep.url]?.number ?: return ep.url
            val card = matched?.card ?: return ep.url
            val secondary = cxEpisodeUrl(card, number, edition)
            return ep.url.toHttpUrlOrNull()?.newBuilder()?.fragment("aniwave-${edition.key}=$secondary")?.build()?.toString() ?: ep.url
        }
        val response = if (type == TvType.AnimeMovie && detail.episodes.size <= 1) {
            newMovieLoadResponse(item.title, item.url, type, dataUrl = detail.episodes.singleOrNull()?.let(::bookmark).orEmpty())
        } else {
            newAnimeLoadResponse(item.title, item.url, type) {
                for ((dubbed, episodes) in detail.episodes.groupBy { it.dubbed }) {
                    val status = when (dubbed) {
                        true -> DubStatus.Dubbed
                        false -> DubStatus.Subbed
                        null -> DubStatus.None
                    }
                    val originalEpisodes = episodes.map { ep ->
                        newEpisode(bookmark(ep), initializer = {
                            name = ep.title
                            episode = ep.number
                            posterUrl = alignedEpisodes[ep.url]?.poster ?: ep.poster ?: item.poster
                        }, fix = false)
                    }
                    if (status == DubStatus.Dubbed && matched != null && extraDubs.isNotEmpty()) {
                        val additions = extraDubs.map { ep -> cxEpisode(matched, ep, CxEdition.DUB) }
                        addEpisodes(status, (originalEpisodes + additions).sortedBy { it.episode })
                    } else addEpisodes(status, originalEpisodes)
                }
            }
        }
        response.posterUrl = item.poster
        response.plot = if (detail.episodes.isEmpty()) {
            val notice = "AniWave has no episode links for this edition."
            detail.plot?.let { "$notice\n\n$it" } ?: notice
        } else detail.plot
        response.tags = detail.tags
        response.year = detail.year
        response.duration = detail.durationMinutes
        return response
    }

    private fun cxEpisode(detail: AniWaveCxDetail, ep: AniWaveCxEpisode, edition: CxEdition) =
        newEpisode(cxEpisodeUrl(detail.card, ep.number, edition), initializer = {
            episode = ep.number
            name = ep.title
            posterUrl = ep.poster ?: detail.card.poster ?: detail.banner
            description = ep.plot
        }, fix = false)

    private suspend fun cxDetail(detail: AniWaveCxDetail, url: String, edition: CxEdition): LoadResponse {
        val item = detail.card
        val type = cxType(item.format)
        val response = if (type == TvType.AnimeMovie && detail.episodes.size <= 1) {
            val ep = detail.episodes.singleOrNull()
            newMovieLoadResponse(item.title, url, type, dataUrl = ep?.let { cxEpisodeUrl(item, it.number, edition) }.orEmpty())
        } else {
            newAnimeLoadResponse(item.title, url, type) {
                // The metadata lists episode numbers. Only a playback response confirms the audio for an episode.
                addEpisodes(DubStatus.None, detail.episodes.map { ep -> cxEpisode(detail, ep, edition) })
            }
        }
        response.posterUrl = item.poster
        response.backgroundPosterUrl = detail.banner
        response.plot = when {
            detail.episodes.isEmpty() -> listOfNotNull("AniWave.cx lists no episodes for this title.", detail.plot).joinToString("\n\n")
            edition == CxEdition.DUB -> listOfNotNull("English dub availability is checked when you play an episode.", detail.plot).joinToString("\n\n")
            else -> detail.plot
        }
        response.year = detail.year
        response.tags = detail.genres
        response.duration = detail.duration
        return response
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        if (isCasting) return false
        val canonical = aniWaveUrl(data)?.toString() ?: return false
        streamWatch(canonical)?.let { watch ->
            val number = watch.number ?: return false
            val matched = streamMatch(watch)
            val edition = CxEdition.entries.single { it.key == watch.edition }
            if (loadCxLinks(CxWatch(matched.card.id, number, matched.card.title, edition), subtitleCallback, callback)) return true
            throw ErrorLoadingException("No supported player is available for this AniWave episode.")
        }
        cxWatch(canonical)?.let { watch ->
            if (loadCxLinks(watch, subtitleCallback, callback)) return true
            throw ErrorLoadingException(when (watch.edition) {
                CxEdition.DUB -> "No English dub is available for this episode."
                CxEdition.SUB -> "No subbed player is available for this episode."
                CxEdition.ALL -> "No supported player is available for this episode."
            })
        }
        val url = canonical.toHttpUrlOrNull() ?: return false
        if (!url.isHttps || url.host != "aniwave.si" || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        val fragment = url.fragment
        val secondary = when (fragment?.substringBefore('=')) {
            "aniwave-dub" -> cxWatch(fragment.substringAfter('='))?.takeIf { it.edition == CxEdition.DUB }
            "aniwave-sub" -> cxWatch(fragment.substringAfter('='))?.takeIf { it.edition == CxEdition.SUB }
            else -> null
        }
        if (fragment != null && secondary == null) return false
        val original = url.newBuilder().fragment(null).build().toString()
        suspend fun watchPage() = available {
            Jsoup.parse(get(original), original).takeIf { it.matchesSiEpisode(url.encodedPath, secondary?.number) }
        }
        // Old bookmarks contain the watch URL alone. Parse it once for the mirrors and parent link.
        val page = if (secondary == null) watchPage() else null
        val parent = page?.let(match::parentSeries)
        val publishPrimaryWhenReady = secondary?.edition != CxEdition.DUB && parent?.dubbed != true
        val callbackLock = Any()
        val emitLink: (ExtractorLink) -> Unit = { link -> synchronized(callbackLock) { callback(link) } }
        val emitCaption: (SubtitleFile) -> Unit = { track -> synchronized(callbackLock) { subtitleCallback(track) } }
        return coroutineScope {
            val legacyRequest = async {
                val primaryPage = if (secondary == null) page else watchPage()
                val streams = primaryPage?.let { available { playback.resolve(original, it) } }.orEmpty()
                // Native playback may reject a URL after loadLinks. Publish the original source as soon as it resolves.
                if (publishPrimaryWhenReady) emitLegacy(streams, emitLink)
                primaryPage to streams
            }
            val cxWatch = secondary ?: parent?.let { available { oldMatch(original, it) } }
            val hasCx = cxWatch != null && loadCxLinks(cxWatch, emitCaption, emitLink)
            val (primaryPage, streams) = legacyRequest.await()
            if (!publishPrimaryWhenReady) emitLegacy(streams, emitLink)
            if (streams.isEmpty() && !hasCx) {
                val hosts = primaryPage?.let(playback::unsupportedPlayerHosts).orEmpty()
                throw ErrorLoadingException(if (hosts.isNotEmpty()) {
                    "This AniWave episode uses unsupported player hosts: ${hosts.joinToString(", ")}. No supported backup was found."
                } else "No supported guest player is available for this AniWave episode.")
            }
            true
        }
    }

    private suspend fun streamMatch(watch: AniWaveStreamWatch): AniWaveCxDetail {
        val title = available { streamCatalog.detail(watch) }
            ?: throw ErrorLoadingException("This AniWave title is unavailable.")
        val matched = available { match.catalogTitle(title.title, title.year, title.format) }
            ?: throw ErrorLoadingException("No supported playback was found for this AniWave title.")
        val episodes = match.catalogEpisodes(title.episodes, matched)
        if (episodes.isEmpty() || (watch.number != null && episodes.none { it.number == watch.number })) {
            throw ErrorLoadingException("No matching episode was found in the supported AniWave catalog.")
        }
        return matched.copy(episodes = episodes)
    }

    private suspend fun emitLegacy(streams: List<AniWaveStream>, callback: (ExtractorLink) -> Unit) {
        for (stream in streams) {
            val displayName = stream.server?.let { "$name · $it" } ?: name
            callback(newExtractorLink(name, displayName, stream.url, ExtractorLinkType.VIDEO) {
                headers = mapOf("User-Agent" to GUEST_USER_AGENT)
                stream.height?.let { quality = it }
            })
        }
    }

    private suspend fun oldMatch(url: String, parent: AniWaveSavedEpisode): CxWatch? {
        val detail = catalog.detail(parent.seriesUrl) ?: return null
        val ep = detail.episodes.singleOrNull {
            it.dubbed == parent.dubbed && it.number == parent.number && it.url.trimEnd('/') == url.trimEnd('/')
        } ?: return null
        val matched = match.series(detail) ?: return null
        val sameEpisode = match.episode(detail, ep, matched) ?: return null
        return CxWatch(matched.card.id, sameEpisode.number, matched.card.title, CxEdition.single(parent.dubbed))
    }

    private suspend fun loadCxLinks(watch: CxWatch, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val options = coroutineScope {
            val requests = watch.edition.audioChoices.map { dub ->
                async { dub to available { resolveCx(watch.id, watch.number, dub, watch.title, null) } }
            }
            requests.map { it.await() }
        }
        val streams = mutableSetOf<String>()
        val captions = linkedMapOf<String, Pair<AniWaveCxSubtitle, String>>()
        for ((dub, option) in options) {
            if (option == null || option.streams.isEmpty()) continue
            val edition = if (dub) "English dub" else "Subbed"
            for (stream in option.streams) {
                if (!streams.add(stream.url)) continue
                val label = listOf("AniWave.cx", edition, stream.server, stream.quality).filter { it.isNotBlank() }.joinToString(" · ")
                callback(newExtractorLink(name, label, stream.url, ExtractorLinkType.M3U8) {
                    headers = stream.headers
                    referer = stream.referer
                    // Auto is an adaptive master. Report a resolution only when the source specifies one.
                    videoHeight.find(stream.quality)?.groupValues?.get(1)?.toIntOrNull()?.let { quality = it }
                })
            }
            for (caption in option.subtitles) {
                captions.getOrPut(caption.url) { caption to edition }
            }
        }
        val ambiguous = captions.values.groupBy { it.first.language }
            .filterValues { rows -> rows.map { it.second }.distinct().size > 1 }.keys
        for ((url, track) in captions) {
            val (caption, edition) = track
            val label = if (caption.language in ambiguous) "${caption.language} ($edition)" else caption.language
            subtitleCallback(newSubtitleFile(label, url) { headers = caption.headers })
        }
        return streams.isNotEmpty()
    }
}

private val guestHttp by lazy {
    OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).followRedirects(false).build()
}

private suspend fun aniWaveGuestJson(url: String, body: String): String = guestText(
    Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType())),
)

internal suspend fun aniWaveGuestPage(url: String): String = guestText(Request.Builder().url(url))

private suspend fun guestText(builder: Request.Builder): String = try {
    val request = builder.header("User-Agent", GUEST_USER_AGENT).build()
    guestHttp.newCall(request).readGuestBody { response ->
        if (!response.isSuccessful) throw ErrorLoadingException("AniWave returned HTTP ${response.code}.")
        response.body.string()
    }
} catch (error: IOException) {
    throw ErrorLoadingException("Unable to reach the AniWave catalog or player.").apply { initCause(error) }
}
