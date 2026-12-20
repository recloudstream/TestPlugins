// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.ErrorLoadingException
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.encodeUtf8
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveUnsupportedPlayerTest {
    @Test
    fun reportedTitlesIdentifyMegaPlayWithoutRequestingItsPlayer() {
        for (slug in listOf(
            "does-it-count-if-you-lose-your-innocence-to-an-android-uncensored",
            "chuhai-lips-uncensored",
        )) {
            val episode = "https://aniwave.si/$slug-episode-1-english-subbed/"
            // Reduced public episode-one layout. The player URL is an inert fixture.
            val page = """<main class="aw-watch-main"><div class="aw-watch-player">
                <div id="pembed"><iframe src="https://megaplay.buzz/stream/s-2/123/sub?token=private"></iframe></div>
                </div><div class="aw-watch-current">You are watching <b>Episode 1</b></div></main>"""
            val provider = AniWaveProvider { url ->
                assertEquals("Only the episode page should be requested", episode, url)
                page
            }
            val failure = assertThrows(ErrorLoadingException::class.java) {
                runBlocking {
                    provider.loadLinks(episode, false, { error("Unexpected caption") }, { error("Unexpected media") })
                }
            }
            assertEquals(
                "This AniWave episode uses unsupported player hosts: megaplay.buzz. No supported backup was found.",
                failure.message,
            )
        }
    }

    @Test
    fun diagnosticsInspectOnlyAdvertisedPlayersAndNeverIncludeQueriesOrCredentials() {
        val mirror = """<iframe src="https://backup.example/embed?secret=private"></iframe>""".encodeUtf8().base64()
        val page = Jsoup.parse("""
            <iframe src="https://unrelated.example/embed"></iframe>
            <div id="pembed"><iframe src="//megaplay.buzz/stream/s-2/123/sub?token=private"></iframe></div>
            <select class="mirror" name="mirror"><option value="$mirror">Backup</option>
                <option value="%%%">Malformed</option></select>
        """, "https://aniwave.si/example-episode-1-english-subbed/")
        val playback = AniWavePlayback { error("Diagnostics must not fetch players") }
        assertEquals(listOf("backup.example", "megaplay.buzz"), playback.unsupportedPlayerHosts(page))
        for (url in listOf(
            "https://www.blogger.com/video.g?token=private",
            "https://user:private@megaplay.buzz/embed",
            "http://megaplay.buzz/embed",
        )) {
            val ignored = Jsoup.parse("""<div id="pembed"><iframe src="$url"></iframe></div>""", page.location())
            assertTrue(playback.unsupportedPlayerHosts(ignored).isEmpty())
        }
    }
}
