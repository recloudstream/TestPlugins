// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document

private val watchPath = Regex(
    """/[^/]+-episode-([0-9]+(?:\.[0-9]+)?)(?:-english-(?:subbed|dubbed))?/?""",
    RegexOption.IGNORE_CASE,
)
private val watchHeading = Regex(
    """\bEpisode\s+([0-9]+(?:\.[0-9]+)?)(?:\s+(?:English\s+)?(?:Subbed|Dubbed))?$""",
    RegexOption.IGNORE_CASE,
)

private fun MatchResult.number() = groupValues[1].toBigDecimal().stripTrailingZeros().toPlainString()

internal fun siEpisodeNumber(path: String): String? = watchPath.matchEntire(path)?.number()

internal fun Document.matchesSiEpisode(path: String, matchedNumber: Int?): Boolean {
    val pathNumber = siEpisodeNumber(path)
    val expected = matchedNumber?.toString() ?: pathNumber ?: return true
    if (pathNumber != null && pathNumber != expected) return false
    val heading = selectFirst("article .epheader h1.entry-title, article .megavid .mvelement h1.entry-title, main.aw-watch-main .aw-watch-current b")?.text()
    val headingNumber = heading?.let { watchHeading.find(it)?.number() }
    if (headingNumber != null && headingNumber != expected) return false
    val canonical = selectFirst("head link[rel=canonical][href]")?.absUrl("href")?.toHttpUrlOrNull()
        ?.takeIf { it.isHttps && it.host == "aniwave.si" && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() }
    val canonicalNumber = canonical?.let { siEpisodeNumber(it.encodedPath) }
    return canonicalNumber == null || canonicalNumber == expected
}
