// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveSourcesTest {
    private val title = "Dragon Ball DAIMA"
    private val legacySeries = "https://aniwave.si/series/dragon-ball-daima-dub/"
    private val legacyEp = "https://aniwave.si/dragon-ball-daima-dub-episode-2-english-dubbed/"
    private val cxSeries = "https://aniwave.cx/watch/dragon-ball-daima-170083/ep-1"
    private val row = """"id":170083,"title":{"english":"$title"},"format":"TV","year":2024"""
    private val search = """{"data":{"Page":{"media":[{$row}]}}}"""
    private val details = """{"status":"success","data":{$row,"poster":"https://image.test/cover.jpg",
        "banner":"https://image.test/back.jpg","synopsis":"A synopsis.","genres":["Action"],
        "episodes":[{"episodeNumber":2,"title":"Episode Two","thumbnail":"https://image.test/two.jpg"}]}}"""

    private fun legacyDetail(withEpisode: Boolean): String {
        val row = if (withEpisode) """<li><a href="$legacyEp"><div class="epl-num">2</div>
            <div class="epl-title">$title (Dub) Episode 2 English Dubbed</div></a></li>""" else ""
        return """<div class="postbody"><div class="bigcontent"><div class="infox">
            <h1 class="entry-title">$title (Dub)</h1><div class="spe"><span><b>Released:</b> 2024</span>
            <span><b>Type:</b> Anime</span></div></div></div><div class="eplister"><ul>$row</ul></div></div>"""
    }

    private fun option(dub: Boolean) = AniWaveCxOptions(
        listOf(AniWaveCxStream("https://media.test/$dub.m3u8", "Byse", if (dub) "Auto (HD)" else "720p")),
        listOf(AniWaveCxSubtitle("https://media.test/$dub.vtt", "English"), AniWaveCxSubtitle("https://media.test/shared.vtt", "Spanish")),
    )

    @Test fun dubShelfPreservesIntentAndShowsEpisodePreviews() = runBlocking {
        val selected = mutableListOf<Boolean>()
        val provider = AniWaveProvider({ url ->
            when (url) {
                "https://aniwave.cx/api/home-widget?tab=updated-dub&page=1" -> """{"status":"success","items":[{$row}]}"""
                "https://aniwave.cx/api-proxy/info/170083?source=anilist" -> details
                else -> error("Unexpected fixture request")
            }
        }, { _, _ -> error("Unexpected search") }) { id, number, dub, hint, _ ->
            assertEquals(170083, id); assertEquals(2, number); assertEquals(title, hint)
            selected += dub
            option(dub)
        }
        val cards = provider.getMainPage(1, MainPageRequest("English Dubbed", "DUBBED", false)).items.single().list
        val card = cards.single()
        assertEquals("$cxSeries#dub", card.url)
        val show = provider.load(card.url) as AnimeLoadResponse
        val ep = show.episodes.getValue(DubStatus.None).single()
        assertEquals("Episode Two", ep.name)
        assertEquals("https://image.test/two.jpg", ep.posterUrl)
        assertEquals("https://image.test/back.jpg", show.backgroundPosterUrl)
        assertTrue(show.plot.orEmpty().contains("English dub"))
        val links = mutableListOf<ExtractorLink>()
        val captions = mutableListOf<SubtitleFile>()
        assertTrue(provider.loadLinks(ep.data, false, { captions += it }, { links += it }))
        assertEquals(listOf(true), selected)
        assertTrue(links.single().name.contains("English dub"))
        assertEquals(ExtractorLinkType.M3U8, links.single().type)
        assertEquals(listOf("English", "Spanish"), captions.map { it.lang })
    }

    @Test fun neutralEpisodeOffersDistinctSuccessfulAudioAndCaptionChoices() = runBlocking {
        val provider = AniWaveProvider({ details }, { _, _ -> search }) { _, _, dub, _, _ -> option(dub) }
        val ep = (provider.load(cxSeries) as AnimeLoadResponse).episodes.getValue(DubStatus.None).single()
        val links = mutableListOf<ExtractorLink>()
        val captions = mutableListOf<SubtitleFile>()
        assertTrue(provider.loadLinks(ep.data, false, { captions += it }, { links += it }))
        assertEquals(listOf("https://media.test/true.m3u8", "https://media.test/false.m3u8"), links.map { it.url })
        assertEquals(720, links.last().quality)
        assertEquals(setOf("English (English dub)", "English (Subbed)", "Spanish"), captions.map { it.lang }.toSet())
        assertEquals(3, captions.distinctBy { it.url }.size)
    }

    @Test fun browserHeadersSurviveVideoAndCaptionCallbacksAndAudioMerging() = runBlocking<Unit> {
        val browserHeaders = mapOf("User-Agent" to ANIWAVE_BROWSER_USER_AGENT,
            "Origin" to "https://strm.cx", "Referer" to "https://strm.cx/")
        val provider = AniWaveProvider({ details }, { _, _ -> search }) { _, _, dub, _, _ ->
            val original = option(dub)
            original.copy(
                streams = original.streams.map { it.copy(headers = browserHeaders, referer = "https://strm.cx/") },
                subtitles = original.subtitles.map { it.copy(headers = browserHeaders) },
            )
        }
        val links = mutableListOf<ExtractorLink>()
        val subtitles = mutableListOf<SubtitleFile>()
        assertTrue(provider.loadLinks(cxSeries, false, subtitles::add, links::add))
        assertEquals(2, links.size)
        assertEquals(3, subtitles.size)
        assertTrue(links.all { it.headers == browserHeaders && it.referer == "https://strm.cx/" })
        assertTrue(subtitles.all { it.headers == browserHeaders })
    }

    @Test fun missingRequestedDubNeverPlaysTheSubbedEdition() {
        val attempted = mutableListOf<Boolean>()
        val provider = AniWaveProvider({ details }, { _, _ -> search }) { _, _, dub, _, _ ->
            attempted += dub
            if (dub) AniWaveCxOptions() else option(false)
        }
        assertThrows(ErrorLoadingException::class.java) {
            runBlocking { provider.loadLinks("$cxSeries#dub", false, { error("Unexpected caption") }, { error("Unexpected audio") }) }
        }
        assertEquals(listOf(true), attempted)
    }

    @Test fun searchUsesTheCurrentCatalogWithoutRequestingTheUnavailableSiSite() = runBlocking<Unit> {
        assertEquals(cxSeries, AniWaveProvider({ error("Offline") }, { _, _ -> search }).search(title).single().url)
        assertThrows(ErrorLoadingException::class.java) {
            runBlocking { AniWaveProvider({ error("No legacy requests") }, { _, _ -> error("Offline") }).search(title) }
        }
    }

    @Test fun legacyHomeOutageKeepsEachCxShelfAndItsAudioChoices() = runBlocking {
        val provider = AniWaveProvider { url ->
            if (url.startsWith("https://aniwave.si/")) error("Offline")
            """{"status":"success","items":[{$row}]}"""
        }
        val rows = provider.mainPage.flatMap { provider.getMainPage(1, MainPageRequest(it.name, it.data, false)).items }
            .associate { row -> row.name to row.list.map { it.url } }
        assertEquals(setOf("English Dubbed", "Anime Classics", "Trending on AniWave.cx", "Recently Subbed on AniWave.cx"), rows.keys)
        assertEquals(listOf("$cxSeries#dub"), rows["English Dubbed"])
        assertEquals(listOf(cxSeries), rows["Trending on AniWave.cx"])
        assertEquals(listOf(cxSeries), rows["Recently Subbed on AniWave.cx"])
    }

    @Test fun classicsCanBeBrowsedWithoutNetworkAndFoundByAliasDuringSearchOutages() = runBlocking<Unit> {
        val provider = AniWaveProvider({ error("Offline") }, { _, _ -> error("Rate limited") })
        val shelf = provider.mainPage.single { it.name == "Anime Classics" }
        val request = MainPageRequest(shelf.name, shelf.data, false)
        val first = provider.getMainPage(1, request)
        assertFalse(first.hasNext)
        val cards = first.items.single().list
        assertEquals(cards.size, cards.distinctBy { it.url }.size)
        assertTrue(cards.all { it.posterUrl?.startsWith("https://aniwave.cx/") == true })
        assertTrue(provider.getMainPage(2, request).items.isEmpty())
        assertEquals(cards.single { it.name == "Your Lie in April" }.url, provider.search("kimiuso").single().url)
        assertEquals(listOf("Silver Spoon", "Silver Spoon Season 2"), provider.search("gin no saji").map { it.name })
        assertThrows(ErrorLoadingException::class.java) { runBlocking { provider.search("no such classic") } }
    }

    @Test fun aClassicAlsoFoundByLiveSearchUsesTheLiveCardOnce() = runBlocking {
        val live = """{"data":{"Page":{"media":[{"id":1535,"title":{"english":"Death Note"},"format":"TV",
          "coverImage":{"large":"https://img.test/current.jpg"}}]}}}"""
        val provider = AniWaveProvider({ error("Offline") }, { _, _ -> live })
        assertEquals("https://img.test/current.jpg", provider.search("Death Note").single().posterUrl)
    }

    @Test fun preUpdateBareDubBookmarkRequiresItsPublisherLinkedSeriesAndNumber() = runBlocking {
        val watchPage = """<article><div class="epheader"><h1 class="entry-title">$title (Dub) Episode 2 English Dubbed</h1>
            <div class="entry-info"><a href="$legacySeries">$title (Dub)</a></div></div></article>"""
        var watchFetches = 0
        val provider = AniWaveProvider({ url ->
            when (url) {
                legacyEp -> { watchFetches++; watchPage }
                legacySeries -> legacyDetail(withEpisode = true)
                "https://aniwave.cx/api-proxy/info/170083?source=anilist" -> details
                else -> error("Unexpected request")
            }
        }, { _, _ -> search }) { id, ep, dub, _, _ ->
            assertEquals(170083, id); assertEquals(2, ep); assertTrue(dub); option(true)
        }
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(legacyEp, false, {}, { links += it }))
        assertEquals(1, watchFetches)
        assertEquals("https://media.test/true.m3u8", links.single().url)
    }

    @Test fun matchingDubReachesCxWhileOldPlayerIsStillWaiting() = runBlocking {
        val legacyStarted = CompletableDeferred<Unit>()
        val releaseLegacy = CompletableDeferred<Unit>()
        val provider = AniWaveProvider({ url ->
            when (url) {
                legacySeries -> legacyDetail(withEpisode = true)
                legacyEp -> { legacyStarted.complete(Unit); releaseLegacy.await(); "<html></html>" }
                "https://aniwave.cx/api-proxy/info/170083?source=anilist" -> details
                else -> error("Unexpected fixture request")
            }
        }, { _, _ -> search }) { _, _, dub, _, _ -> assertTrue(dub); legacyStarted.await(); option(true) }
        val show = provider.load(legacySeries) as AnimeLoadResponse
        val data = show.episodes.getValue(DubStatus.Dubbed).single().data
        assertTrue(data.startsWith("$legacyEp#"))
        withTimeout(5_000) {
            assertTrue(provider.loadLinks(data, false, {}, { releaseLegacy.complete(Unit) }))
        }
    }

    @Test fun emptyLegacyEditionUsesNumberedEpisodesFromAnExactMatch() = runBlocking {
        val provider = AniWaveProvider({ if (it == legacySeries) legacyDetail(false).replace("(Dub)", "(English Dubbed)") else details }, { _, _ -> search }) { _, _, dub, _, _ ->
            assertTrue(dub); option(true)
        }
        val response = provider.load(legacySeries) as AnimeLoadResponse
        assertEquals(legacySeries, response.url)
        assertTrue(response.plot.orEmpty().contains("AniWave.cx lists these episodes"))
        val episode = response.episodes.getValue(DubStatus.None).single()
        assertEquals(2, episode.episode)
        assertFalse(response.comingSoon)
        assertTrue(provider.loadLinks(episode.data, false, {}, {}))
    }
}
