// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveProviderTest {
    private val titleUrl = "https://aniwave.si/series/example/"
    private val episodeUrl = "https://aniwave.si/example-episode-1-english-subbed/"
    private val poster = "https://aniwave.si/wp-content/uploads/2024/05/example.jpg"

    private val listedEpisode = """
        <div class="eplister"><ul><li data-index="0">
          <a href="$episodeUrl"><div class="epl-num">1</div>
          <div class="epl-title">Example Episode 1 English Subbed</div></a>
        </li></ul></div>
    """.trimIndent()

    private fun titlePage(kind: String, episodeList: String = listedEpisode) = """
        <div class="postbody">
        <div class="bixbox animefull"><div class="bigcontent nobigcv">
          <div class="thumbook"><div class="thumb"><img src="$poster"></div></div>
          <div class="infox"><h1 class="entry-title" itemprop="name">Example</h1>
            <div class="info-content"><div class="spe">
              <span><b>Released:</b> 2024</span><span><b>Duration:</b> 24 min.</span>
              <span><b>Type:</b> $kind</span></div>
              <div class="genxed"><a>Adventure</a></div></div></div>
        </div></div>
        <div class="bixbox synp"><div class="entry-content" itemprop="description"><p>Example synopsis.</p></div></div>
        <div class="bixbox bxcl epcheck">$episodeList</div>
        </div>
    """.trimIndent()

    @Test
    fun eachShelfUsesItsOwnRequestAndAnEmptyOptionalShelfCanBeOmitted() = runBlocking<Unit> {
        val noMatches = """<div class="postbody"><div class="listupd"><h3>Not Found</h3></div></div>"""
        val movie = """<div class="postbody"><div class="listupd"><article class="bs"><div class="bsx">
            <a href="/series/example-movie/"><div class="tt"><h2>Example Movie</h2></div>
            <div class="typez">Movie</div></a></div></article></div></div>"""
        val provider = AniWaveProvider { url ->
            when (url) {
                "https://aniwave.si/series/?status=&type=movie&order=update" -> movie
                "https://aniwave.si/series/?genre%5B%5D=ecchi&status=&type=&order=update" -> movie.replace("Example Movie", "Ecchi Title")
                "https://aniwave.si/series/?genre%5B%5D=erotica&status=&type=&order=update" -> movie.replace("Example Movie", "Erotica Title")
                "https://aniwave.cx/api/home-widget?tab=updated-dub&page=1" -> """{"status":"success","items":[]}"""
                "https://aniwave.si/series/?status=&type=&order=update" -> noMatches
                else -> error("Unexpected category URL")
            }
        }
        val sections = provider.mainPage
        assertEquals("https://aniwave.cx", provider.mainUrl)
        assertEquals("English Dubbed", sections.first().name)
        assertEquals("DUBBED", sections.first().data)
        assertEquals(4, sections.size)
        assertEquals(sections.size, sections.distinctBy { it.data }.size)
        fun request(name: String) = sections.single { it.name == name }.let {
            MainPageRequest(it.name, it.data, it.horizontalImages)
        }
        val movies = provider.getMainPage(1, MainPageRequest("Movies", "MOVIES", false)).items.single()
        assertEquals("Movies", movies.name)
        assertEquals("Example Movie", movies.list.single().name)
        for (genre in listOf("Ecchi", "Erotica")) {
            val row = provider.getMainPage(1, MainPageRequest(genre, genre.uppercase(), false)).items.single()
            assertEquals(genre, row.name)
            assertEquals("$genre Title", row.list.single().name)
        }
        assertTrue(provider.getMainPage(1, request("English Dubbed")).items.flatMap { it.list }.isEmpty())
        assertTrue(provider.getMainPage(1, MainPageRequest("Recently Updated", "catalog", false)).items.isEmpty())
    }

    @Test
    fun animeDetailsExposePreviewsAndTheEpisodePageAsThePlaybackBookmark() = runBlocking {
        val provider = AniWaveProvider({ url ->
            assertEquals(titleUrl, url)
            titlePage("Anime")
        }, { _, _ -> """{"data":{"Page":{"media":[]}}}""" })
        val detail = provider.load(titleUrl) as AnimeLoadResponse
        assertEquals(TvType.Anime, detail.type)
        assertEquals(poster, detail.posterUrl)
        assertEquals("Example synopsis.", detail.plot)
        assertEquals(2024, detail.year)
        assertEquals(24, detail.duration)
        val episode = detail.episodes.getValue(DubStatus.Subbed).single()
        assertEquals(1, episode.episode)
        assertEquals(poster, episode.posterUrl)
        assertEquals(episodeUrl, episode.data)
    }

    @Test
    fun emptyEditionsExplainAvailabilityAndKeepTheirPreview() = runBlocking {
        val emptyList = """
            <div class="lastend">
              <a href="#"><span>First Episode</span></a>
              <a href="$titleUrl"><span>New Episode</span></a>
            </div>
            <div class="eplister"><ul></ul></div>
        """.trimIndent()
        val html = titlePage("Anime", emptyList)
        val detail = AniWaveProvider { html }.load(titleUrl) as AnimeLoadResponse
        assertTrue(detail.episodes.isEmpty())
        assertTrue(detail.comingSoon)
        assertEquals(poster, detail.posterUrl)
        assertEquals("AniWave has no episode links for this edition.\n\nExample synopsis.", detail.plot)
    }

    @Test
    fun moviesPlayTheirEpisodePageAndUnsupportedPlayersReportAnError() {
        val provider = AniWaveProvider { url ->
            when (url) {
                titleUrl -> titlePage("Movie")
                episodeUrl -> """<div id="pembed"><iframe src="https://unsupported.example/embed"></iframe></div>"""
                else -> error("Unexpected request")
            }
        }
        runBlocking {
            val detail = provider.load(titleUrl) as MovieLoadResponse
            assertEquals(TvType.AnimeMovie, detail.type)
            assertEquals(episodeUrl, detail.dataUrl)
            assertFalse(detail.comingSoon)
        }
        assertThrows(ErrorLoadingException::class.java) {
            runBlocking {
                provider.loadLinks(episodeUrl, false, { error("Unexpected subtitle") }, { error("Unexpected link") })
            }
        }
    }
}
