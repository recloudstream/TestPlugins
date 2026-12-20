// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.net.URI
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AniWaveLivePlaybackTest {
    @Test(timeout = 180_000)
    fun streamBookmarkReachesPlayableCxMediaAndEnglishCaptions() {
        assumeTrue("Explicit live playback check", System.getenv("ANIMATINEE_PLAYBACK_LIVE") == "1")
        runBlocking {
            withTimeout(150_000) {
                val provider = AniWaveProvider()
                val detail = provider.load("https://aniwaves.stream/watch/one-piece-81553#sub") as AnimeLoadResponse
                val episode = detail.episodes.values.flatten().single { it.episode == 1 }
                val links = mutableListOf<ExtractorLink>()
                val captions = mutableListOf<SubtitleFile>()
                assertTrue(provider.loadLinks(episode.data, false, captions::add, links::add))
                val link = links.first()
                val english = captions.first { it.lang.startsWith("English") }
                assertEquals("https://strm.cx", link.headers["Origin"])
                assertEquals("https://strm.cx", english.headers?.get("Origin"))

                val client = OkHttpClient()
                fun request(url: String, headers: Map<String, String>, referer: String = ""): Request {
                    val builder = Request.Builder().url(url)
                    headers.forEach { (name, value) -> builder.header(name, value) }
                    if (referer.isNotBlank()) builder.header("Referer", referer)
                    return builder.build()
                }
                fun playlist(url: String): String = client.newCall(request(url, link.headers, link.referer)).execute().use {
                    assertEquals("HLS request failed", 200, it.code)
                    it.body.string().also { body -> assertTrue(body.trimStart().startsWith("#EXTM3U")) }
                }
                var manifestUrl = link.url
                var manifest = playlist(manifestUrl)
                if (manifest.contains("#EXT-X-STREAM-INF")) {
                    val variant = manifest.lineSequence().map(String::trim).first { it.isNotEmpty() && !it.startsWith('#') }
                    manifestUrl = URI(manifestUrl).resolve(variant).toString()
                    manifest = playlist(manifestUrl)
                }
                val segment = manifest.lineSequence().map(String::trim).first { it.isNotEmpty() && !it.startsWith('#') }
                val segmentUrl = URI(manifestUrl).resolve(segment).toString()
                client.newCall(request(segmentUrl, link.headers, link.referer)).execute().use {
                    assertTrue("Video segment request failed", it.code in setOf(200, 206))
                    assertTrue(it.body.source().readByteArray(1024).any { byte -> byte.toInt() != 0 })
                }
                client.newCall(request(english.url, english.headers.orEmpty())).execute().use {
                    assertEquals("English subtitle request failed", 200, it.code)
                    val body = it.body.string().trimStart()
                    assertTrue(body.startsWith("[Script Info]") || body.startsWith("WEBVTT"))
                }
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
            }
        }
    }
}
