// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.runBlocking
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveRedesignTest {
    private val title = "Solo Leveling Season 2: Arise from the Shadow"
    private val slug = "solo-leveling-season-2-arise-from-the-shadow"
    private fun series(dub: Boolean) = "https://aniwave.si/series/$slug${if (dub) "-dub" else ""}/"
    private fun episode(dub: Boolean) = "https://aniwave.si/$slug${if (dub) "-dub" else ""}-episode-13-english-${if (dub) "dubbed" else "subbed"}/"
    private fun label(dub: Boolean) = "$title${if (dub) " (Dub)" else ""}"
    private fun episodeLabel(dub: Boolean) = "${label(dub)} Episode 13 English ${if (dub) "Dubbed" else "Subbed"}"

    // Reduced public HTML from the December 2026 series and watch layouts.
    private fun detail(dub: Boolean) = """<main class="aw-series"><section class="aws-hero">
        <img class="aws-poster" src="/poster.jpg"><div class="aws-summary"><h1>${label(dub)}</h1></div></section>
        <div class="aws-layout"><section class="aws-panel"><div class="aws-synopsis">Plot</div></section>
        <div class="aws-episodes"><a class="aws-episode" data-number="13" href="${episode(dub)}"
        title="${episodeLabel(dub)}"><span>13</span></a></div><dl class="aws-facts">
        <div><dt>Type</dt><dd>Anime</dd></div><div><dt>Released</dt><dd>2025</dd></div></dl></div></main>"""

    private fun watch(dub: Boolean) = """<head><link rel="canonical" href="${episode(dub)}"></head>
        <main class="aw-watch-main"><div class="aw-watch-player">No playable server is saved for this episode.</div>
        <div class="aw-watch-current">You are watching <b>Episode 13</b></div><div class="aw-watch-numbers">
        <a href="${episode(dub)}" data-number="13" aria-current="page" title="${episodeLabel(dub)}">13</a></div>
        <section class="aw-watch-info"><h1><a href="${series(dub)}">${label(dub)}</a></h1></section></main>"""

    @Test fun redesignedSeriesAndOldBareBookmarksReachTheSameVerifiedAudioFallback() = runBlocking {
        for (dub in listOf(false, true)) {
            val resolved = mutableListOf<Pair<Int, Boolean>>()
            val provider = AniWaveProvider({ url ->
                when (url) {
                    series(dub) -> detail(dub)
                    episode(dub) -> watch(dub)
                    "https://aniwave.cx/api-proxy/info/176496?source=anilist" -> """{"status":"success","data":{
                        "id":176496,"title":{"english":"$title"},"format":"TV","year":2025,
                        "episodes":[{"episodeNumber":13,"title":"On to the Next Target"}]}}"""
                    else -> error("Unexpected fixture URL: $url")
                }
            }, { _, _ -> error("Known season must not require search") },
                hasCxDub = { _, _, _ -> true },
                resolveCx = { id, number, dubbed, _, _ ->
                    assertEquals(176496, id)
                    resolved += number to dubbed
                    AniWaveCxOptions(listOf(AniWaveCxStream("https://media.test/episode.m3u8", "MyCloud", "Auto")), emptyList())
                })
            val loaded = provider.load(series(dub)) as AnimeLoadResponse
            val saved = loaded.episodes.getValue(if (dub) DubStatus.Dubbed else DubStatus.Subbed).single().data
            assertTrue(saved.contains("#aniwave-${if (dub) "dub" else "sub"}="))
            for (bookmark in listOf(saved, episode(dub))) {
                val links = mutableListOf<ExtractorLink>()
                assertTrue(provider.loadLinks(bookmark, false, {}, { links += it }))
                assertEquals("https://media.test/episode.m3u8", links.single().url)
            }
            assertEquals(listOf(13 to dub, 13 to dub), resolved)
        }
    }

    @Test fun redesignedSavedEpisodeRejectsConflictingRowsAndRecommendations() {
        val url = episode(false)
        val match = AniWaveDubMatch({ emptyList() }, { null })
        fun parent(html: String) = match.parentSeries(Jsoup.parse(html, url))
        assertEquals(AniWaveSavedEpisode(series(false), 13, false), parent(watch(false)))
        assertNull(parent(watch(false).replace("data-number=\"13\"", "data-number=\"12\"")))
        assertNull(parent(watch(false).replace("<b>Episode 13</b>", "<b>Episode 12</b>")))
        assertNull(parent(watch(false).replace("title=\"$title Episode 13", "title=\"Another Show Episode 13")))
        assertNull(parent(watch(false).replace("class=\"aw-watch-info\"", "class=\"aw-watch-sidebar\"")))
        assertNull(parent(watch(false).replace("href=\"${series(false)}\"", "href=\"${series(false).replace("https://", "https://guest@")}\"")))
        assertNull(parent(watch(false).replace("href=\"$url\"", "href=\"${url.replace("https://", "https://guest@")}\"")))
        assertFalse(Jsoup.parse(watch(false).replace("<b>Episode 13</b>", "<b>Episode 12</b>"), url).matchesSiEpisode(java.net.URI(url).path, 13))
    }
}
