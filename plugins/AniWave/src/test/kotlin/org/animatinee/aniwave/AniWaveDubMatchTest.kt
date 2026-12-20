// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveDubMatchTest {
    @Test fun knownPublicCatalogIdentityStillRequiresFreshMatchingDetails() = runBlocking<Unit> {
        val known = AniWaveCxCard(21, "One Piece", "https://aniwave.cx/watch/one-piece-21/ep-1",
            null, "TV", 1999, listOf("One Piece"))
        val verified = AniWaveCxDetail(known, null, null, 1999, emptyList(), null,
            listOf(AniWaveCxEpisode(1, "First", null, null, null)))
        val matcher = AniWaveDubMatch({ error("Autocomplete should not be needed") }, { verified }, listOf(known))
        assertEquals(verified, matcher.catalogTitle("One Piece", 1999, "TV"))
        val conflicting = AniWaveDubMatch({ emptyList() }, { verified.copy(year = 2025) }, listOf(known))
        assertNull(conflicting.catalogTitle("One Piece", 1999, "TV"))
        assertNull(conflicting.catalogTitle("One Piece", 1999, "MOVIE"))
    }

    private fun AniWaveDubMatch.parentSeries(url: String, html: String) =
        parentSeries(Jsoup.parse(html, url))

    private val seriesUrl = "https://aniwave.si/series/dragon-ball-daima-dub/"
    private val watchUrl = "https://aniwave.si/dragon-ball-daima-dub-episode-2/"
    private val sourceEpisode = AniWaveEpisode(watchUrl, 2, "Dragon Ball Daima (Dub) Episode 2", null, true)
    private val legacy = AniWaveDetail(
        AniWaveCard("Dragon Ball Daima (Dub)", seriesUrl, null, AniWaveKind.ANIME, true),
        null, 2024, emptyList(), listOf(sourceEpisode),
    )
    private val card = AniWaveCxCard(
        170083, "Dragon Ball DAIMA", "https://aniwave.cx/watch/dragon-ball-daima-170083/ep-1",
        null, "TV", 2024, emptyList(),
    )
    private val dubEpisode = AniWaveCxEpisode(2, null, null, null, null)
    private val target = AniWaveCxDetail(card, null, null, 2024, emptyList(), null, listOf(dubEpisode))
    private val soloTitle = "Solo Leveling Season 2: Arise from the Shadow"
    private val soloSub = "https://aniwave.si/series/solo-leveling-season-2-arise-from-the-shadow/"
    private val soloCard = card.copy(
        id = 176496, title = soloTitle, year = 2025,
        url = "https://aniwave.cx/watch/solo-leveling-season-2-arise-from-the-shadow-176496/ep-1",
    )
    private val soloFinale = dubEpisode.copy(number = 13, title = "On to the Next Target")
    private val soloDetail = target.copy(card = soloCard, year = 2025, episodes = listOf(soloFinale))
    private val subFinale = AniWaveEpisode(
        "https://aniwave.si/solo-leveling-season-2-arise-from-the-shadow-episode-13-english-subbed/",
        13, "$soloTitle Episode 13 English Subbed", null, false,
    )
    private val soloLegacy = legacy.copy(
        card = legacy.card.copy(title = soloTitle, url = soloSub, dubbed = false),
        year = 2025, episodes = listOf(subFinale),
    )

    @Test fun coldSoloSeasonBookmarksFindTheirOwnEditionsWithoutSearch() = runBlocking {
        var searches = 0
        var details = 0
        val eighth = dubEpisode.copy(number = 8)
        val all = soloDetail.copy(episodes = listOf(eighth, soloFinale))
        val match = AniWaveDubMatch({
            searches++
            throw IOException("HTTP 429")
        }, {
            details++
            assertEquals(soloCard.url, it)
            all
        })
        assertEquals(all, match.series(soloLegacy))
        assertEquals(soloFinale, match.episode(soloLegacy, subFinale, all))
        val fromDub = subFinale.copy(
            number = 8, title = "$soloTitle (Dub) Episode 8", dubbed = true,
            url = "https://aniwave.si/solo-leveling-season-2-arise-from-the-shadow-dub-episode-8/",
        )
        val dub = soloLegacy.copy(
            card = soloLegacy.card.copy(title = "$soloTitle (Dub)", url = soloSub.dropLast(1) + "-dub/", dubbed = true),
            episodes = listOf(fromDub),
        )
        assertEquals(all, match.series(dub))
        assertEquals(eighth, match.episode(dub, fromDub, all))
        assertNull(match.episode(dub, subFinale, all))
        assertEquals(all, match.series(soloLegacy))
        assertEquals(0, searches)
        assertEquals(2, details)
    }

    @Test fun staleSoloIdentityFallsBackToOneOrdinarySearchAndValidatesTheReplacement() = runBlocking {
        val replacement = soloCard.copy(id = 123, url = "https://example.test/new-catalog-identity")
        val wrong = listOf(
            soloDetail.copy(card = soloCard.copy(id = 42)),
            soloDetail.copy(year = 2024),
            soloDetail.copy(card = soloCard.copy(title = "Solo Leveling")),
            soloDetail.copy(card = soloCard.copy(format = "MOVIE")),
        )
        for (stale in wrong) {
            var searches = 0
            val details = mutableListOf<String>()
            val updated = soloDetail.copy(card = replacement)
            val match = AniWaveDubMatch({
                searches++
                assertEquals(soloTitle, it)
                listOf(replacement)
            }, { url ->
                details.add(url)
                if (url == soloCard.url) stale else updated
            })
            assertEquals(updated, match.series(soloLegacy))
            assertEquals(1, searches)
            assertEquals(listOf(soloCard.url, replacement.url), details)
        }
    }

    @Test fun failedSoloMetadataAndOtherSeasonsLeaveTheLegacyEditionIntact() = runBlocking {
        var searches = 0
        val unavailable = AniWaveDubMatch({ searches++; throw IOException("HTTP 429") }, { throw IOException("Offline") })
        assertNull(unavailable.series(soloLegacy))
        assertEquals(1, searches)
        var details = 0
        val contradicted = AniWaveDubMatch({ listOf(soloCard) }, {
            details++
            soloDetail.copy(card = soloCard.copy(id = 999))
        })
        assertNull(contradicted.series(soloLegacy))
        assertEquals(1, details)
        val firstSeason = soloLegacy.copy(
            card = soloLegacy.card.copy(title = "Solo Leveling", url = "https://aniwave.si/series/solo-leveling/"),
            year = 2024, episodes = listOf(subFinale.copy(title = "Solo Leveling Episode 13 English Subbed")),
        )
        val newerSeason = AniWaveDubMatch({ listOf(soloCard) }, { throw AssertionError("Other season must not be fetched") })
        assertNull(newerSeason.series(firstSeason))
    }

    @Test fun exactPublishedIdentityAndNumberSurviveDifferentOrder() = runBlocking {
        var searches = 0
        var details = 0
        val unordered = target.copy(episodes = listOf(dubEpisode.copy(number = 7), dubEpisode))
        val match = AniWaveDubMatch({ query ->
            searches++
            assertEquals("Dragon Ball Daima", query)
            listOf(card)
        }, { url ->
            details++
            assertEquals(card.url, url)
            unordered
        })
        assertEquals(unordered, match.series(legacy))
        assertEquals(unordered, match.series(legacy))
        assertEquals(dubEpisode, match.episode(legacy, sourceEpisode, unordered))
        assertEquals(1, searches)
        assertEquals(1, details)
    }

    @Test fun wholeSeasonMatchesInLinearPassesAndKeepsOnlyUnambiguousEpisodes() {
        val season = (1..300).map { n ->
            sourceEpisode.copy(number = n, title = "Dragon Ball Daima (Dub) Episode $n", url = "$watchUrl$n")
        }
        val other = season.map { dubEpisode.copy(number = it.number!!) }.reversed()
        val originals = CountedList(season + season.last().copy(url = watchUrl))
        val alternatives = CountedList(other + other.last())
        val match = AniWaveDubMatch({ emptyList() }, { null })

        val aligned = match.alignedEpisodes(legacy.copy(episodes = originals), target.copy(episodes = alternatives))

        assertEquals((2 until 300).toList(), aligned.values.map { it.number })
        assertTrue("Repeatedly traversed the original season", originals.reads <= originals.size * 6)
        assertTrue("Repeatedly traversed the alternate season", alternatives.reads <= alternatives.size * 2)
    }

    private class CountedList<T>(private val entries: List<T>) : AbstractList<T>() {
        var reads = 0
            private set
        override val size get() = entries.size
        override fun get(index: Int): T {
            reads++
            return entries[index]
        }
    }

    @Test fun localizedAliasMustMatchTheCompleteTitle() = runBlocking {
        val source = legacy.copy(card = legacy.card.copy(title = "Solo Leveling Season 2: Arise from the Shadow (Dub)"), year = 2025)
        val localized = card.copy(
            title = "Ore dake Level Up na Ken", year = 2025,
            aliases = listOf("Solo Leveling Season 2 -Arise from the Shadow-"),
        )
        fun lookup(candidate: AniWaveCxCard) = AniWaveDubMatch({ listOf(candidate) }, { target.copy(card = candidate, year = 2025) })
        assertEquals(localized, lookup(localized).series(source)?.card)
        assertNull(lookup(localized.copy(aliases = listOf("Solo Leveling Season 2"))).series(source))
        assertNull(lookup(localized.copy(title = "Ore dake Level Up na Ken Season 3")).series(source))
    }

    @Test fun contradictoryOrAmbiguousIdentityNeverSubstitutesAnotherShow() = runBlocking {
        fun lookup(vararg candidates: AniWaveCxCard) = AniWaveDubMatch({ candidates.toList() }, { target })
        assertNull(lookup(card, card.copy(id = 2)).series(legacy))
        assertNull(lookup(card.copy(year = 2023)).series(legacy))
        assertNull(lookup(card.copy(format = "MOVIE")).series(legacy))
        assertNull(lookup(card.copy(title = "Dragon Ball Daima: Special", aliases = listOf(card.title))).series(legacy))
        assertNull(lookup(card.copy(title = "DAIMA (French Dub)", aliases = listOf(card.title))).series(legacy))
        assertNull(AniWaveDubMatch({ listOf(card) }, { target.copy(year = 2022) }).series(legacy))
        assertNull(AniWaveDubMatch({ listOf(card) }, { target.copy(card = card.copy(id = 2)) }).series(legacy))
        val guarded = AniWaveDubMatch({ throw AssertionError("Unexpected search") }, { throw AssertionError("Unexpected detail") })
        assertNull(guarded.series(legacy.copy(year = null)))
        assertNull(guarded.series(legacy.copy(card = legacy.card.copy(title = "Dragon Ball Daima (French Dub)"))))
        assertNull(guarded.series(legacy.copy(card = legacy.card.copy(title = "Dragon Ball Daima (Sub)"))))
        assertNull(guarded.series(legacy.copy(card = legacy.card.copy(dubbed = false))))
        assertNull(guarded.series(legacy.copy(card = legacy.card.copy(kind = AniWaveKind.OVA))))
    }

    @Test fun releaseMustOfferOneExplicitRegularEpisodeWithTheSameNumber() {
        val match = AniWaveDubMatch({ emptyList() }, { null })
        fun lookup(ep: AniWaveEpisode) = match.episode(legacy.copy(episodes = listOf(ep)), ep, target)
        assertNull(lookup(sourceEpisode.copy(number = null)))
        assertNull(lookup(sourceEpisode.copy(title = "Dragon Ball Daima (Dub) Episode 2.5")))
        assertNull(lookup(sourceEpisode.copy(title = "Dragon Ball Daima (Dub) Episode 2 Recap")))
        assertNull(lookup(sourceEpisode.copy(title = "Another show Episode 2")))
        assertNull(lookup(sourceEpisode.copy(title = "Dragon Ball Daima (Dub) Episode 3")))
        assertNull(lookup(sourceEpisode.copy(dubbed = false)))
        assertNull(match.episode(legacy, sourceEpisode, target.copy(episodes = emptyList())))
        assertNull(match.episode(legacy, sourceEpisode, target.copy(episodes = listOf(dubEpisode.copy(title = "Special Episode 1")))))
        assertNull(match.episode(legacy, sourceEpisode, target.copy(episodes = listOf(dubEpisode, dubEpisode))))
        val ambiguous = legacy.copy(episodes = listOf(sourceEpisode, sourceEpisode.copy(url = watchUrl + "other")))
        assertNull(match.episode(ambiguous, sourceEpisode, target))
    }

    @Test fun savedWatchPageNeedsAnExplicitDubHeadingAndOneCorrespondingParent() {
        val match = AniWaveDubMatch({ emptyList() }, { null })
        fun html(heading: String, links: String) = """
            <article><div class="epheader"><h1 class="entry-title">$heading</h1>
            <div class="entry-info">$links</div></div></article>
            <aside><a href="$seriesUrl">Dragon Ball Daima (Dub)</a></aside>
        """.trimIndent()
        val link = """<a href="$seriesUrl">Dragon Ball Daima (Dub)</a>"""
        val heading = "Dragon Ball Daima (Dub) Episode 2"
        assertEquals(AniWaveSavedEpisode(seriesUrl, 2, true), match.parentSeries(watchUrl, html(heading, link)))
        assertNull(match.parentSeries(watchUrl, html(heading, "")))
        assertNull(match.parentSeries(watchUrl, html("Dragon Ball Daima (Sub) Episode 2", link)))
        assertNull(match.parentSeries(watchUrl, html("$heading.5", link)))
        assertNull(match.parentSeries(watchUrl, html(heading, link.replace("aniwave.si", "example.com"))))
        assertNull(match.parentSeries(watchUrl, html(heading, link + link.replace("-dub/", "-other/"))))
        assertNull(match.parentSeries(watchUrl.replace("aniwave.si", "example.com"), html(heading, link)))
    }

    @Test fun temporaryFailureCanRecoverAndCancellationPropagates() {
        var calls = 0
        val match = AniWaveDubMatch({
            if (++calls == 1) throw IOException("Offline")
            listOf(card)
        }, { target })
        runBlocking {
            assertNull(match.series(legacy))
            assertEquals(target, match.series(legacy))
        }
        val cancelled = AniWaveDubMatch({ throw CancellationException("cancel") }, { target })
        assertThrows(CancellationException::class.java) { runBlocking { cancelled.series(legacy) } }
    }

    @Test fun plainTvSeriesKeepsItsExplicitlySubtitledEpisode() = runBlocking {
        val ep = sourceEpisode.copy(
            url = "https://aniwave.si/dragon-ball-daima-episode-2-english-subbed/",
            title = "Dragon Ball Daima Episode 2 English Subbed", dubbed = false,
        )
        val source = legacy.copy(
            card = legacy.card.copy(title = "Dragon Ball Daima", url = "https://aniwave.si/series/dragon-ball-daima/", dubbed = false),
            episodes = listOf(ep),
        )
        val match = AniWaveDubMatch({ listOf(card) }, { target })
        assertEquals(false, match.edition(source))
        assertEquals(target, match.series(source))
        assertEquals(dubEpisode, match.episode(source, ep, target))
        val short = ep.copy(title = "Dragon Ball Daima Episode 2 Sub")
        assertEquals(dubEpisode, match.episode(source.copy(episodes = listOf(short)), short, target))
        val marked = source.copy(card = source.card.copy(title = "Dragon Ball Daima (Sub)"))
        val inherited = ep.copy(title = "Dragon Ball Daima Episode 2")
        assertEquals(dubEpisode, match.episode(marked.copy(episodes = listOf(inherited)), inherited, target))
    }

    @Test fun subtitleEligibilityRejectsUnknownMixedOrConflictingEditions() {
        val ep = sourceEpisode.copy(title = "Dragon Ball Daima Episode 2 English Subbed", dubbed = false)
        val source = legacy.copy(card = legacy.card.copy(title = "Dragon Ball Daima", dubbed = false), episodes = listOf(ep))
        val match = AniWaveDubMatch({ emptyList() }, { null })
        assertNull(match.edition(source.copy(episodes = emptyList())))
        assertNull(match.edition(source.copy(episodes = listOf(ep.copy(title = "Dragon Ball Daima Episode 2")))))
        assertNull(match.edition(source.copy(episodes = listOf(ep.copy(number = 3)))))
        assertNull(match.edition(source.copy(episodes = listOf(ep.copy(title = "Other show Episode 2 English Subbed")))))
        assertNull(match.edition(source.copy(episodes = listOf(ep.copy(title = "Dragon Ball Daima (Dub) Episode 2 English Subbed")))))
        assertNull(match.edition(source.copy(card = source.card.copy(title = "Dragon Ball Daima (Spanish Sub)"))))
        assertNull(match.edition(source.copy(card = source.card.copy(dubbed = true))))
        assertNull(match.edition(source.copy(episodes = listOf(ep, sourceEpisode.copy(number = 3)))))
        val special = ep.copy(title = "Dragon Ball Daima Episode 2.5 English Subbed")
        assertNull(match.episode(source.copy(episodes = listOf(special)), special, target))
        assertNull(match.episode(source, ep, target.copy(episodes = emptyList())))
    }

    @Test fun originalSubWatchPageRequiresBothPublishedParentLinksAndExplicitAudio() {
        val match = AniWaveDubMatch({ emptyList() }, { null })
        val url = "https://aniwave.si/psyren-episode-1-english-subbed/"
        val parent = "https://aniwave.si/series/psyren/"
        fun html(heading: String, crumb: String = "Psyren", allEpisodes: String = parent) = """
            <article><div class="ts-breadcrumb"><span itemprop="itemListElement"><a href="$parent">$crumb</a></span></div>
            <div class="megavid"><div class="mvelement"><div class="item meta"><div class="lm">
            <h1 class="entry-title">$heading</h1></div></div><div class="naveps bignav">
            <div class="nvs nvsc"><a href="$allEpisodes">All Episodes</a></div></div></div></div></article>
        """.trimIndent()
        val heading = "Psyren Episode 1 English Subbed"
        assertEquals(AniWaveSavedEpisode(parent, 1, false), match.parentSeries(url, html(heading)))
        assertNull(match.parentSeries(url, html(heading, crumb = "Psyren (Dub)")))
        assertNull(match.parentSeries(url, html(heading, allEpisodes = parent.replace("psyren", "other"))))
        assertNull(match.parentSeries(url, html("Psyren Episode 1")))
        assertNull(match.parentSeries(url, html("Psyren Episode 1.5 English Subbed")))
    }
}
