// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okio.ByteString.Companion.decodeBase64
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal data class AniWaveStream(val url: String, val height: Int?, val server: String? = null)

internal class AniWavePlayback(private val get: suspend (String) -> String) {
    private val mapper = ObjectMapper()
    private val playerRequests = Semaphore(3)
    private data class WatchPlayers(val players: Map<String, String?>, val neighbors: List<URI>)
    private data class RecentPage(val time: Long, val page: WatchPlayers)
    private val recentPages = LinkedHashMap<String, RecentPage>(32, 0.75f, true)

    suspend fun resolve(episodeUrl: String, page: Document? = null): List<AniWaveStream> {
        val location = httpsUri(episodeUrl)?.takeIf { it.host == "aniwave.si" } ?: return emptyList()
        val episode = page ?: Jsoup.parse(get(episodeUrl), episodeUrl)
        val current = rememberPage(location, episode)
        if (current.players.isEmpty()) return emptyList()
        // Some adjacent, correctly numbered watch pages embed the exact same recording.
        // Only a reciprocal episode link is evidence that the embed belongs to two episodes.
        val shared = coroutineScope {
            current.neighbors.map { neighbor -> async {
                val other = neighborPage(neighbor)
                if (other?.neighbors?.any { it.path.trimEnd('/') == location.path.trimEnd('/') } == true) {
                    other.players.keys
                } else emptySet()
            } }.awaitAll().flatten().toSet()
        }
        // Signed media URLs expire. Resolve the publisher's distinct players on each playback attempt.
        return coroutineScope {
            current.players.filterKeys { it !in shared }.map { (player, label) ->
                async { playerRequests.withPermit { resolvePlayer(player, label) } }
            }.awaitAll().flatten().distinctBy { it.url }
        }
    }

    private fun rememberPage(location: URI, doc: Document): WatchPlayers {
        val number = siEpisodeNumber(location.rawPath)
        val neighbors = if (number == null) emptyList() else listOf("prev", "next").mapNotNull { rel ->
            doc.select("article .naveps a[rel=$rel][href]").mapNotNull { link ->
                httpsUri(link.attr("href"), location)?.takeIf {
                    it.host == location.host && it.rawQuery == null &&
                        siEpisodeNumber(it.rawPath)?.let { other -> other != number } == true
                }
            }.distinct().singleOrNull()
        }.distinct()
        val page = WatchPlayers(players(doc, location), neighbors)
        synchronized(recentPages) {
            recentPages[location.rawPath.trimEnd('/')] = RecentPage(System.nanoTime(), page)
            if (recentPages.size > 32) recentPages.remove(recentPages.keys.first())
        }
        return page
    }

    private suspend fun neighborPage(url: URI): WatchPlayers? {
        synchronized(recentPages) {
            val cached = recentPages[url.rawPath.trimEnd('/')]
            if (cached != null && System.nanoTime() - cached.time < TimeUnit.MINUTES.toNanos(5)) return cached.page
        }
        return try {
            val location = url.toString()
            val doc = Jsoup.parse(get(location), location)
            if (doc.matchesSiEpisode(url.rawPath, null)) rememberPage(url, doc) else null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    fun unsupportedPlayerHosts(episode: Document): List<String> {
        val location = httpsUri(episode.location()) ?: return emptyList()
        return embeddedPlayers(episode, location).keys.map { URI(it) }
            .filterNot(::isBloggerPlayer).map { it.host }.distinct().sorted().take(4)
    }

    private fun isBloggerPlayer(uri: URI) = uri.host == "www.blogger.com" && uri.rawPath == "/video.g"

    private fun players(episode: Document, location: URI): Map<String, String?> =
        embeddedPlayers(episode, location).filterKeys { isBloggerPlayer(URI(it)) }

    private fun embeddedPlayers(episode: Document, location: URI): Map<String, String?> {
        val players = linkedMapOf<String, String?>()
        fun add(iframe: Element?, label: String?) {
            val raw = iframe?.attr("src")?.trim() ?: return
            val uri = httpsUri(raw, location) ?: return
            val url = uri.toString()
            players[url] = players[url] ?: label
        }
        add(episode.selectFirst("#pembed iframe[src]"), null)
        // The site's server selector stores each option's iframe as Base64-encoded HTML.
        for (option in episode.select("select.mirror[name=mirror] option[value]")) {
            val markup = option.attr("value").decodeBase64()?.utf8() ?: continue
            val iframe = Jsoup.parseBodyFragment(markup, episode.location()).selectFirst("iframe[src]")
            add(iframe, option.text().trim().takeIf { it.isNotEmpty() })
        }
        return players
    }

    private suspend fun resolvePlayer(url: String, label: String?): List<AniWaveStream> {
        val page = try {
            get(url)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // An unavailable mirror must not discard links from its siblings.
            return emptyList()
        }
        return Jsoup.parse(page).select("c-wiz[data-p]").flatMap { formats(it.attr("data-p"), label) }
    }

    private fun formats(payload: String, label: String?): List<AniWaveStream> {
        // Blogger's data-p uses %.@. as the opening array delimiter. Field 7 of its
        // video record (outer field 7) contains the actual JSON player response.
        if (!payload.startsWith("%.@.")) return emptyList()
        val response = try {
            val fields = mapper.readTree("[" + payload.removePrefix("%.@."))
            val json = fields.path(7).path(7).textValue() ?: return emptyList()
            mapper.readTree(json) ?: return emptyList()
        } catch (_: JsonProcessingException) {
            return emptyList()
        }
        if (response.has("adPlacements") || response.has("playerAds") || response.has("adSlots")) {
            return emptyList()
        }
        val status = response.path("playabilityStatus").path("status").textValue()
        if (status != null && status != "OK") return emptyList()
        return response.path("streamingData").path("formats").mapNotNull { item ->
            val mime = item.path("mimeType").asText().substringBefore(';').trim()
            if (mime != "video/mp4" || item.path("audioChannels").asInt() < 1) return@mapNotNull null
            val url = item.path("url").textValue() ?: return@mapNotNull null
            val uri = httpsUri(url) ?: return@mapNotNull null
            if (uri.host?.endsWith(".googlevideo.com") != true || uri.rawPath != "/videoplayback") {
                return@mapNotNull null
            }
            AniWaveStream(url, item.path("height").asInt().takeIf { it > 0 }, label)
        }
    }

    private fun httpsUri(value: String, base: URI? = null): URI? = try {
        val parsed = URI(value)
        (base?.resolve(parsed) ?: parsed).takeIf {
            it.scheme == "https" && it.host != null && it.rawUserInfo == null &&
                (it.port == -1 || it.port == 443) && it.rawFragment == null
        }
    } catch (_: URISyntaxException) {
        null
    }
}
