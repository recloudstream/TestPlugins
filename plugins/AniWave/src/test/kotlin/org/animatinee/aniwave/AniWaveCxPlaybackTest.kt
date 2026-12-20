// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveCxPlaybackTest {
    // Assemble nested fields independently of the production codec. Tests use synthetic
    // URIs that preserve the structure of the site's HLS and caption delivery links.
    private fun integer(value: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var part = value
        while (part > 127) {
            out.write(128 + part % 128)
            part /= 128
        }
        out.write(part)
        return out.toByteArray()
    }

    private fun n(field: Int, v: Int) = integer(field * 8) + integer(v)
    private fun m(field: Int, bytes: ByteArray) = integer(field * 8 + 2) + integer(bytes.size) + bytes
    private fun s(field: Int, text: String) = m(field, text.toByteArray())
    private fun server(code: String, label: String, mode: String = "hls", audio: String = "dub", ready: Int = 1) =
        m(5, s(1, code) + s(2, label) + s(3, audio) + n(4, ready) + s(5, mode))
    private fun source(url: String, hls: Int = 1, mode: String = "hls") =
        m(6, s(1, url) + s(2, "Auto (HD)") + n(3, hls) + s(4, mode))
    private fun caption(url: String, label: String = "English", kind: String = "captions") =
        m(7, s(1, url) + s(2, label) + s(3, "en") + s(5, kind))
    private fun status(active: String, audio: String = "dub", episode: Int = 1, mode: String = "hls") =
        n(1, 1) + n(2, episode) + s(3, audio) + s(4, active) + s(11, mode)
    private val defaultReply = status("by") + server("by", "Byse")
    private val video = "/api/m?k=fixture%2Bvideo%3D&delivery=public%2Fstream"
    private val captions = "/api/m?k=fixture%2Bcaptions%3D"

    @Test fun dubAvailabilityUsesOneDefaultRequestAndNeverRequestsOtherMirrors() = runBlocking {
        val title = "Solo Leveling Season 2"
        val expected = n(1, 176496) + n(2, 13) + s(3, "dub")
        var requests = 0
        val resolver = AniWaveCxPlayback { input ->
            requests++
            assertArrayEquals(expected, input)
            status("by", episode = 13) + server("by", "Byse") + server("mc", "MyCloud") + source(video)
        }
        assertTrue(resolver.hasDub(176496, 13, title))
        assertEquals(1, requests)
        assertFalse(resolver.hasDub(0, 13, title))
        assertFalse(resolver.hasDub(176496, 0, title))
        assertEquals(1, requests)
    }

    @Test fun dubAvailabilityRequiresAnActiveReadyDubWithAnActualNativeVideo() = runBlocking {
        for (reply in listOf(
            status("by", audio = "sub") + server("by", "Byse") + source(video),
            status("by", episode = 2) + server("by", "Byse") + source(video),
            status("off") + server("by", "Other ready mirror") + source(video),
            status("by") + server("by", "Byse", audio = "sub") + source(video),
            status("by") + server("by", "Byse", ready = 0) + source(video),
            status("by", mode = "frame") + server("by", "Byse", mode = "frame") + server("mc", "Alternative") + source(video),
            defaultReply + n(1, 0) + source(video),
            defaultReply + source(video, hls = 0),
            defaultReply + source(video, mode = "frame"),
            defaultReply + source("https://unrelated.example/api/m?k=x"),
            defaultReply + source("https://user@aniwave.cx/api/m?k=x"),
            defaultReply + caption(captions),
            "<html>unavailable</html>".toByteArray(), ByteArray(270_000),
        )) {
            var calls = 0
            val resolver = AniWaveCxPlayback { calls++; reply }
            assertFalse(resolver.hasDub(21, 1, "Example"))
            assertEquals(1, calls)
        }
    }

    @Test fun dubAvailabilityCanRetryTransportFailureAndPropagatesCancellation() {
        var calls = 0
        val resolver = AniWaveCxPlayback {
            if (++calls == 1) throw IOException("Offline")
            defaultReply + source(video)
        }
        runBlocking {
            assertFalse(resolver.hasDub(21, 1, "Example"))
            assertTrue(resolver.hasDub(21, 1, "Example"))
        }
        assertEquals(2, calls)
        assertThrows(CancellationException::class.java) {
            runBlocking { AniWaveCxPlayback { throw CancellationException("closed") }.hasDub(21, 1, "Example") }
        }
    }

    @Test fun matchesGuestRequestAndPreservesFirstPartyHlsAndPublishedCaptions() = runBlocking {
        val resolver = AniWaveCxPlayback { request ->
            // Omitted default server and absent MAL ID, as in the public player's prefetch.
            assertArrayEquals(byteArrayOf(8, 21, 16, 1, 26, 3, 100, 117, 98), request)
            defaultReply + source(video) + caption(captions)
        }
        val result = resolver.resolve(21, 1, true, "One Piece")
        assertEquals(listOf(AniWaveCxStream("https://aniwave.cx$video", "Byse", "Auto (HD)")), result.streams)
        assertEquals(listOf(AniWaveCxSubtitle("https://aniwave.cx$captions", "English")), result.subtitles)
    }

    @Test fun queriesAllReadyNativeAlternativesAndIsolatesFailuresAndDuplicates() = runBlocking {
        val common = n(1, 21) + n(2, 1) + s(3, "dub")
        val resolver = AniWaveCxPlayback { request ->
            when {
                request.contentEquals(common) -> defaultReply + server("vs", "Vidstream") +
                    server("mc", "MyCloud") + server("fm", "Frame", mode = "frame") +
                    server("jp", "Other audio", audio = "sub") + server("x", "Offline", ready = 0) +
                    source(video) + caption(captions)
                request.contentEquals(common + s(4, "vs")) -> throw IOException("Offline")
                request.contentEquals(common + s(4, "fm")) -> status("fm", mode = "frame") +
                    source("https://unsupported.example/player", mode = "frame")
                request.contentEquals(common + s(4, "mc")) -> status("mc") + source(video) +
                    source("/api/m?k=second") + caption(captions) + caption("/api/m?k=second-caption", "French")
                else -> error("Unexpected server selection")
            }
        }
        val result = resolver.resolve(21, 1, true, "Example", malId = 500)
        assertEquals(listOf("Byse", "MyCloud"), result.streams.map { it.server })
        assertEquals(listOf("English", "French"), result.subtitles.map { it.language })
    }

    @Test fun defaultFrameStillTriesAdvertisedNativePlayer() = runBlocking {
        val resolver = AniWaveCxPlayback { request ->
            if (request.contentEquals(n(1, 21) + n(2, 1) + s(3, "sub"))) {
                status("fm", audio = "sub", mode = "frame") + server("fm", "Frame", mode = "frame", audio = "sub") +
                    server("by", "Byse", audio = "sub") + source("/api/m?k=frame", mode = "frame")
            } else {
                status("by", audio = "sub") + source(video)
            }
        }
        assertEquals("Byse", resolver.resolve(21, 1, false, "Test").streams.single().server)
    }

    @Test fun wrongEditionWrongEpisodeMalformedAndOversizedResponsesFailCleanly() = runBlocking {
        for (reply in listOf(
            status("by", audio = "sub"), status("by", episode = 2),
            byteArrayOf(0x3a, 0x7f), ByteArray(270_000),
        )) {
            val resolver = AniWaveCxPlayback { reply + server("by", "Byse") + source(video) + caption(captions) }
            assertEquals(AniWaveCxOptions(), resolver.resolve(21, 1, true, "Example"))
        }
        assertEquals(AniWaveCxOptions(), AniWaveCxPlayback { error("Invalid episode sent") }.resolve(21, 0, true, ""))
    }

    @Test fun skipsFramesUnexpectedOriginsCredentialsAndThumbnailTracks() = runBlocking {
        val resolver = AniWaveCxPlayback {
            defaultReply + source("//other.example/api/m?k=x") + source("https://user@aniwave.cx/api/m?k=x") +
                source("http://aniwave.cx/api/m?k=x") + source("/watch/example") + source("/api/m") +
                source("/api/m?k=bad", hls = 0) + source("/api/m?k=frame", mode = "frame") + source(video) +
                caption("https://elsewhere.test/api/m?k=x") + caption("/api/m?k=image", kind = "thumbnails") +
                caption(captions, label = "")
        }
        val result = resolver.resolve(21, 1, true, "Example")
        assertEquals(listOf("https://aniwave.cx$video"), result.streams.map { it.url })
        assertEquals(listOf(AniWaveCxSubtitle("https://aniwave.cx$captions", "en")), result.subtitles)
    }

    @Test fun identicalCaptionUrlsCollapseWhileDistinctSameLanguageTracksNameTheirServer() = runBlocking {
        val resolver = AniWaveCxPlayback { request ->
            if (request.contentEquals(n(1, 21) + n(2, 1) + s(3, "dub"))) {
                defaultReply + server("mc", "MyCloud") + source(video) + caption(captions)
            } else {
                status("mc") + source("/api/m?k=mc") + caption(captions) + caption("/api/m?k=other")
            }
        }
        val result = resolver.resolve(21, 1, true, "")
        assertEquals(listOf("English (Byse)", "English (MyCloud)"), result.subtitles.map { it.language })
        assertEquals(listOf("https://aniwave.cx$captions", "https://aniwave.cx/api/m?k=other"), result.subtitles.map { it.url })
    }

    @Test fun cancellationPropagates() {
        var cancelled = false
        try {
            runBlocking { AniWaveCxPlayback { throw CancellationException("closed") }.resolve(21, 1, true, "Example") }
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }
}
