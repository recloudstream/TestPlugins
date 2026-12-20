// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class AniWaveFramePlaybackTest {
    private val frame = "https://strm.cx/stream/anilist/21/1/sub?color=5a2e98&autoplay=1"
    private val media = "https://cdn.test/master.m3u8?delivery=unchanged%2Bvalue"
    private val config = """<script id="strmcx-stream" type="application/json">
        {"src":"$media","src_type":"application/x-mpegurl","tracks":[
          {"file":"https://cdn.test/english.jpeg","label":"English","kind":"subtitles"},
          {"file":"https://cdn.test/es.jpeg","lang":"es","kind":"subtitles"},
          {"file":"https://cdn.test/thumb.jpeg","label":"Preview","kind":"thumbnails"}],
          "thumbnails":"https://cdn.test/thumb.jpeg"}</script>"""

    private fun text(field: Int, value: String): ByteArray {
        val bytes = value.toByteArray()
        require(bytes.size < 128)
        return byteArrayOf((field * 8 + 2).toByte(), bytes.size.toByte()) + bytes
    }
    private fun message(field: Int, bytes: ByteArray) = byteArrayOf((field * 8 + 2).toByte(), bytes.size.toByte()) + bytes
    private fun reply(audio: String = "sub", episode: Int = 1, url: String = frame): ByteArray =
        byteArrayOf(8, 1, 16, episode.toByte()) + text(3, audio) + text(4, "vm") +
            message(5, text(1, "vm") + text(2, "Vidstream-1") + text(3, audio) + byteArrayOf(32, 1) + text(5, "frame")) +
            message(6, text(1, url) + text(2, "Auto") + text(4, "frame")) + text(11, "frame")

    @Test fun protobufFrameResponseResolvesPlainPublishedHlsAndCaptions() = runBlocking<Unit> {
        var posts = 0
        val resolver = AniWaveCxPlayback(getFrame = { url -> assertEquals(frame, url); config }) { bytes ->
            posts++
            // The minimal request has exactly ID, episode and audio; no verification token.
            assertTrue(bytes.contentEquals(byteArrayOf(8, 21, 16, 1, 26, 3, 115, 117, 98)))
            reply()
        }
        val result = resolver.resolve(21, 1, false, "")
        assertEquals(1, posts)
        assertEquals(media, result.streams.single().url)
        assertEquals("Vidstream-1", result.streams.single().server)
        assertEquals("https://strm.cx/", result.streams.single().referer)
        assertEquals(ANIWAVE_BROWSER_USER_AGENT, result.streams.single().headers["User-Agent"])
        assertEquals("https://strm.cx", result.streams.single().headers["Origin"])
        assertEquals("https://strm.cx/", result.streams.single().headers["Referer"])
        assertEquals(listOf("English", "es"), result.subtitles.map { it.language })
        assertTrue(result.subtitles.all { it.headers == result.streams.single().headers })
        assertTrue(result.subtitles.none { it.url.contains("thumb") })
    }

    @Test fun wrongEpisodeAudioHostAndCredentialsCannotFetchAnUnrelatedFrame() = runBlocking<Unit> {
        val resolver = AniWaveFramePlayback { error("Unexpected frame request") }
        for (value in listOf(
            frame.replace("/21/", "/900/"), frame.replace("/1/sub", "/2/sub"), frame.replace("/sub?", "/dub?"),
            frame.replace("strm.cx", "other.test"), frame.replace("https://", "http://"),
            frame.replace("https://", "https://guest@"), frame.replace("https://", "https://@"),
        )) assertTrue(resolver.resolve(value, 21, 1, "sub", "Test").streams.isEmpty())
        var fetched = false
        val wrongReply = AniWaveCxPlayback(getFrame = { fetched = true; config }) { reply(audio = "dub") }
        assertTrue(wrongReply.resolve(21, 1, false, "").streams.isEmpty())
        assertTrue(!fetched)
    }

    @Test fun unavailableOrInvalidConfigurationDoesNotBecomeAStream() = runBlocking<Unit> {
        for (html in listOf(
            "<html><script src='player.js'></script></html>",
            "<script id='strmcx-stream'>{\"detail\":\"Verification required\"}</script>",
            "<script id='strmcx-stream'>invalid</script>",
            config.replace("application/x-mpegurl", "text/html"),
            config.replace(media, "https://guest@cdn.test/master.m3u8"),
            config.replace(media, "http://cdn.test/master.m3u8"),
        )) {
            assertTrue(AniWaveFramePlayback { html }.resolve(frame, 21, 1, "sub", "Test").streams.isEmpty())
        }
        assertTrue(AniWaveFramePlayback { throw IOException("Offline") }.resolve(frame, 21, 1, "sub", "Test").streams.isEmpty())
    }

    @Test fun frameCancellationPropagates() {
        assertThrows(CancellationException::class.java) {
            runBlocking { AniWaveFramePlayback { throw CancellationException("Closed") }.resolve(frame, 21, 1, "sub", "Test") }
        }
    }

    @Test fun publishedDubFrameCountsAsAvailableWhenItContainsNativeHls() = runBlocking<Unit> {
        val dubFrame = frame.replace("/sub?", "/dub?")
        val resolver = AniWaveCxPlayback(getFrame = { config }) {
            // Use the same normal frame response with the requested audio edition.
            reply(audio = "dub", url = dubFrame)
        }
        assertTrue(resolver.hasDub(21, 1, ""))
    }
}
