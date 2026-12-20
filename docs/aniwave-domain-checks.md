# AniWave domain checks — December 20, 2026

## Findings

Live anonymous GET requests returned HTTP 200 from both `https://aniwave.si/` and `https://aniwaves.stream/`, without redirects. Reachability does not establish that an episode can play.

AniWave.si has redesigned its title and watch pages. Its `/series/` archive still supplies the older `.postbody .listupd` cards, but title details now use `main.aw-series`, `.aws-summary`, `.aws-facts` and `.aws-episodes`. The previous parser returned no details for these pages, preventing the existing AniWave.cx edition matching from running. The new watch layout also moved the named parent series and selected episode outside the old episode header, breaking recovery of older bare episode bookmarks.

The repair accepts both layouts. On new watch pages, the named parent series, selected episode URL, title, number and player episode label must agree before a backup can be matched. It retains the existing checks on season identity, audio edition and ambiguous episode numbers.

The sampled Solo Leveling season 2 episode 1 page explicitly said **“No playable server is saved for this episode.”** A parser repair cannot restore a server the publisher has removed. AniWave.cx remains a separate, live dependency; its catalog search has previously returned HTTP 429, so a matching backup is not guaranteed.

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
