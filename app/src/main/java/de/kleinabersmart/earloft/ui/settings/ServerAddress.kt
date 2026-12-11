package de.kleinabersmart.earloft.ui.settings

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * [address] for display in a server row: the path with its escapes decoded, so a share's folder reads
 * `…/Hörbücher/` instead of `…/H%C3%B6rb%C3%BCcher/`. Only for showing; requests and comparisons keep the stored address.
 * Unchanged if it has no escapes or isn't a web address.
 */
internal fun readableAddress(address: String): String {
    if ('%' !in address) return address
    val url = address.toHttpUrlOrNull() ?: return address
    val schemeEnd = address.indexOf("://").takeIf { it >= 0 } ?: return address
    val start = address.indexOf(url.encodedPath, schemeEnd + 3)
    if (start < 0) return address
    val decoded = url.pathSegments.joinToString("/", prefix = "/")
    return address.substring(0, start) + decoded + address.substring(start + url.encodedPath.length)
}
