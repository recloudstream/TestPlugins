// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.net.URI
import java.net.URISyntaxException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun aniWaveUrl(value: String): HttpUrl? {
    // Existing local bookmark fragments contain '|', which HttpUrl supports but URI does not.
    val original = try { URI(value.substringBefore('#')) } catch (_: URISyntaxException) { return null }
    val url = value.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.host !in setOf("aniwave.si", "aniwave.cx", "aniwave.bz", "aniwaves.stream") ||
        url.port != 443 || original.rawUserInfo != null || url.query != null ||
        original.rawPath != url.encodedPath
    ) return null
    // Catalog origins and default HTTPS ports are equivalent; catalog IDs are not.
    val canonical = if (url.host == "aniwave.bz") url.newBuilder().host("aniwave.cx").build() else url
    return if (canonical.host != "aniwave.si" && canonical.encodedPath.endsWith('/')) {
        canonical.newBuilder().encodedPath(canonical.encodedPath.removeSuffix("/")).build()
    } else canonical
}
