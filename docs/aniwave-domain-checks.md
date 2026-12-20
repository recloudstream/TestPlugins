# AniWave domain checks — December 20, 2026

## Findings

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

The public catalog and episode pages are reachable. However, the sampled player returns a JavaScript shell with no direct media URL in its initial HTML. Its client includes cryptographic decoding and challenge handling. Investigation stopped at that boundary without protected requests or media downloads; no extractor or workaround was developed.

The existing `.si` and `.cx` adapters are not compatible with this site's URLs. No `.stream` provider is enabled by this repair, and supported playback has not been established.

## Verification scope

Focused regression tests cover new and legacy details, metadata and audio editions, fractional episodes, conflicting episode rows, and the provider path from a new title or an old bare bookmark to the existing verified season fallback. Playback responses in those regressions are fixtures. Fresh public HTML also supplies a parsing smoke check. Actual Google TV playback still needs a device retest.

The nightly health probe currently checks only whether the first home section contains a titled item. A passing run does not verify title loading, other shelves, search or playback.

## Reproduce the public page checks

These commands read catalog pages only. Do not include cookie values or signed media URLs in shared diagnostics.

```sh
curl --max-time 30 -sS -o /dev/null -w '%{http_code} %{url_effective}\n' https://aniwave.si/
curl --max-time 30 -sS 'https://aniwave.si/series/solo-leveling-season-2-arise-from-the-shadow/'
curl --max-time 30 -sS -o /dev/null -w '%{http_code} %{url_effective}\n' https://aniwaves.stream/
```
