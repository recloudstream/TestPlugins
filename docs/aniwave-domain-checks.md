# AniWave domain checks — December 20, 2026

## Findings

The current catalog origin is **AniWave.cx**, with **AniWave.bz** accepted as a URL alias. A public GET to `https://aniwave.bz/watch/one-piece-21/ep-1` returned HTTP 200 with the One Piece episode title. Home shelves and ordinary text search now use `.cx`; `.si` is retained only for legacy URL handling. The older `.si` observations below describe previous investigations.

## Normal protobuf playback probe

A single `POST https://aniwave.cx/api/p`, after a watch-page GET using the same in-memory cookie jar and browser user agent, returned **HTTP 200**, `application/x-protobuf`, 232 bytes. The watch page set no cookies. The payload contained only media ID `21`, episode `1` and audio `sub`; it contained no verification token. The decoded reply is saved in [aniwave-playback-probe.json](aniwave-playback-probe.json).

The reply selected server `vm` and advertised `vm`, `rv`, `v3` and `v4` as ready frame servers. Its source was `https://strm.cx/stream/anilist/21/1/sub?color=5a2e98&autoplay=1`. That frame returned HTTP 200 and published plain JSON in `script#strmcx-stream`: an HTTPS HLS source, four subtitle tracks including English, and a separate thumbnail track. This path required no AES helper, key recovery, CAPTCHA or verification token.

The resolver now accepts this specific, identity-checked frame route, reads its published configuration, and returns the HLS source and subtitle URLs to CloudStream. It preserves audio selection and delivery parameters and passes the browser user agent, `Origin: https://strm.cx` and `Referer: https://strm.cx/` for both video and subtitles. Caption headers survive server deduplication and audio-edition merging. Preview thumbnails are excluded from subtitles. Arbitrary frame hosts, mismatched media/episode/audio, invalid configuration and unavailable responses yield no links. The initial protobuf request uses a normal watch-page session, following bounded same-origin canonical redirects; cookies remain in memory.

The initial CDN 403 response was a plain nginx HTML error page. A controlled comparison of the same fresh manifest URL returned **403 without Origin** and **200 with `Origin: https://strm.cx`**, matching the browser's cross-origin media element. The English subtitle then returned **200** and contained ASS text despite its `.jpeg` filename. No cookies were set by the frame or needed for these media requests. The fix preserves the normal request context; it does not modify delivery tokens.

Verification now includes actual browser playback advancing from 9.98 to 23.22 seconds with no media error, native decoding of **150 frames over 5.005 seconds** with exit code 0, and an opt-in test through the production provider: a `.stream` bookmark opens the verified `.cx` title, resolves playback, loads HLS master and media playlists, reads a video segment and fetches English captions. The native check consumed a published MPEG-TS segment in memory and saved no media files. Google TV device playback remains untested for this change. These changes have not been promoted to Dev or Stable.

## Earlier .si observations

Live anonymous GET requests returned HTTP 200 from both `https://aniwave.si/` and `https://aniwaves.stream/`, without redirects. Reachability does not establish that an episode can play.

AniWave.si has redesigned its title and watch pages. Its `/series/` archive still supplies the older `.postbody .listupd` cards, but title details now use `main.aw-series`, `.aws-summary`, `.aws-facts` and `.aws-episodes`. The previous parser returned no details for these pages, preventing the existing AniWave.cx edition matching from running. The new watch layout also moved the named parent series and selected episode outside the old episode header, breaking recovery of older bare episode bookmarks.

The repair accepts both layouts. On new watch pages, the named parent series, selected episode URL, title, number and player episode label must agree before a backup can be matched. It retains the existing checks on season identity, audio edition and ambiguous episode numbers.

The sampled Solo Leveling season 2 episode 1 page explicitly said **“No playable server is saved for this episode.”** A parser repair cannot restore a server the publisher has removed. AniWave.cx remains a separate, live dependency; its catalog search has previously returned HTTP 429, so a matching backup is not guaranteed.

## Reported MegaPlay failures

The user reported **No Links Found** after selecting **Start watching** in CloudStream 4.9.1 with AniWave v164 for these titles:

- **Does It Count If You Lose Your Innocence to an Android? (Uncensored)**
- **Chuhai Lips [UNCENSORED]**

Anonymous checks on December 20, 2026 confirmed that both series' episode-one pages advertise `megaplay.buzz` in `#pembed iframe`. The `.si` adapter accepts only Blogger `/video.g` players, so these embeds are ignored. A title appearing in the catalog does not establish supported playback. AniWave v164 and the reviewed `master` have the same AniWave implementation.

The diagnostic change identifies unsupported player hostnames when neither the original player nor the existing verified `.cx` backup supplies links. It preserves the existing playback allowlist and backup matching. Messages contain hostnames only, excluding query strings and credentials. Reduced HTML fixtures cover both reported series; no external player is requested by those tests.

This change does **not** restore MegaPlay playback. The public embed HTML has no direct media URL, and no player decoder, protected request flow or workaround was developed. CloudStream may still summarize a failed link load in its own UI; the provider exception now records the unsupported host. Device verification remains outstanding.

After installing Android SDK Platform 35 and the required build tools and Java 17, the focused run passed all **12 tests**: 2 in `AniWaveUnsupportedPlayerTest`, 8 in `AniWaveMirrorsTest` and 2 in `AniWaveRedesignTest`. There were no failures, errors or skipped tests. The run built and verified the pinned CloudStream 4.8.0 API from source. These are fixture-based regressions; they do not establish live MegaPlay or Google TV playback.

## AniWaves.stream candidate

Anonymous GET requests on December 20, 2026 returned HTTP 200 for `/home`, `/search?keyword=One%20Piece` and `/watch/one-piece-81553`. The public title page supplies its catalog ID, slug, title, format, premiere year and numbered episode links. The local ID `81553` is not AniWave.cx's catalog ID for One Piece. Sharing the AniWave name does not make these interchangeable origins.

The provider now accepts `.stream` title and numbered episode URLs through public metadata matching. A single `.cx` catalog candidate and its fresh detail response must agree on title identity, release year and format. Known classics and One Piece can use their verified catalog identities without autocomplete, which returned HTTP 429 during this check. A known ID never replaces the live detail and episode checks. Only unambiguous episode numbers present in both catalogs are offered; recap and special records are excluded. The requested dub/sub edition is preserved. Missing metadata, conflicting years, multiple candidate IDs or an unavailable matching episode produce an availability error. Generated playback bookmarks use the verified `.cx` catalog entry.

This route reads the public title page and the existing `.cx` catalog endpoints. It does not request `.stream` player iframes or scripts, decode their sources, or use the AES helper. Direct `.stream` playback remains unsupported. Earlier investigation stopped at a player with cryptographic decoding and challenge handling; no extractor or protection bypass has been developed.

Equivalent HTTPS URL spelling is normalized before routing: host and scheme casing, explicit port 443, and a trailing slash on `.cx`, `.bz` and `.stream` watch URLs. `.bz` canonicalizes to `.cx`; `.si` and `.stream` keep their separate catalog identities. Local audio/bookmark fragments are preserved. Credentials, other ports, queries, unrelated domains and paths that would change through dot-segment normalization are rejected.

AniWave title or episode URLs can also be pasted into search. Supported `.si` links resolve their own title; `.cx` and verified `.stream` links return the `.cx` title with the requested audio edition preserved. Foreign and malformed URLs are rejected before any catalog request.

Regression fixtures cover canonical URL variants, malformed links, metadata and episode identity checks, ambiguous candidates, release-year and format conflicts, pasted-URL search and preservation of the requested audio edition. These tests do not establish live cross-catalog playback or Google TV behavior. Home shelves and ordinary text search now use `.cx`; `.stream` URLs retain the public metadata route described above.

The complete AniWave module run, with live playback enabled, passed **110 tests** with no failures or errors. The optional nightly home-page probe was skipped. The build also produced the CloudStream plugin package. Ordinary CI skips the explicit live-playback test unless `ANIMATINEE_PLAYBACK_LIVE=1` is set.

To reproduce the live provider check on Windows, set `ANIMATINEE_PLAYBACK_LIVE=1` for the command and run `gradlew.bat -PaniMatineeModules=AniWave :AniWave:testDebugUnitTest --tests org.animatinee.aniwave.AniWaveLivePlaybackTest --no-daemon`. This workstation's Java verification also used its existing Windows trusted root store through process-local `JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStoreType=Windows-ROOT -Djavax.net.ssl.trustStore=NONE`; certificate and hostname validation remained enabled, and no trust-store or system setting was changed.

## Verification scope

Focused regression tests cover new and legacy details, metadata and audio editions, fractional episodes, conflicting episode rows, and the provider path from a new title or an old bare bookmark to the existing verified season fallback. Playback responses in those regressions are fixtures. Fresh public HTML also supplies a parsing smoke check. Actual Google TV playback still needs a device retest.

The nightly health probe currently checks only whether the first home section contains a titled item. A passing run does not verify title loading, other shelves, search or playback.

## Reproduce the public page checks

These commands read catalog pages only. Do not include cookie values or signed media URLs in shared diagnostics.

```sh
curl --max-time 30 -sS -o /dev/null -w '%{http_code} %{url_effective}\n' https://aniwave.si/
curl --max-time 30 -sS 'https://aniwave.si/series/solo-leveling-season-2-arise-from-the-shadow/'
curl --max-time 30 -sS -o /dev/null -w '%{http_code} %{url_effective}\n' https://aniwaves.stream/
curl --max-time 30 -sS -o /dev/null -w '%{http_code} %{url_effective}\n' https://aniwaves.stream/home
curl --max-time 30 -sS -o /dev/null -w '%{http_code} %{url_effective}\n' 'https://aniwaves.stream/search?keyword=One%20Piece'
curl --max-time 30 -sS -o /dev/null -w '%{http_code} %{url_effective}\n' https://aniwaves.stream/watch/one-piece-81553
```
