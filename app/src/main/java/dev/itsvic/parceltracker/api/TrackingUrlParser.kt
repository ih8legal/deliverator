// SPDX-License-Identifier: GPL-3.0-or-later
package dev.itsvic.parceltracker.api

import java.net.URLDecoder
import java.net.URLEncoder

private val urlSubstringRegex = """https?://\S+""".toRegex()

// Candidates longer than this are rejected outright (not truncated) before any provider pattern
// runs, which bounds regex work on hostile shared text. Real tracking links are far shorter.
private const val MAX_TRACKING_URL_LENGTH = 2048

data class TrackingUrlMatch(
    val service: Service,
    val trackingId: String,
    val postalCode: String? = null,
)

// Extracts the first http(s) URL substring out of raw shared text (e.g. an
// ACTION_SEND EXTRA_TEXT payload that may contain a title/sentence around
// the link), trimming common trailing punctuation picked up by the regex.
fun extractFirstUrl(rawText: String): String? =
    urlSubstringRegex.find(rawText)?.value?.trimEnd('.', ',', ')', ']', '>', '"', '\'')

// Matches a full URL string against every in-scope provider's trackingUrlPatterns.
fun parseTrackingUrl(url: String): TrackingUrlMatch? {
  if (url.length > MAX_TRACKING_URL_LENGTH) return null
  for (service in serviceOptions) {
    val backend = getDeliveryService(service) ?: continue
    for (pattern in backend.trackingUrlPatterns) {
      val trackingId =
          pattern.urlRegex.find(url)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
              ?: continue
      val postalCode =
          pattern.postalCodeRegex
              ?.find(url)
              ?.groupValues
              ?.getOrNull(1)
              // Decode percent-encoding ("1234%20AB") and "+" before use, and drop whitespace so
              // "1234 AB" and "1234AB" end up identical. Plain values such as "1234AB" are
              // unchanged.
              ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
              ?.filterNot { it.isWhitespace() }
              ?.takeIf { it.isNotBlank() }
      return TrackingUrlMatch(service, trackingId, postalCode)
    }
  }
  return null
}

// Convenience wrapper for ACTION_SEND: extracts a URL from raw text first.
fun parseSharedText(rawText: String): TrackingUrlMatch? =
    extractFirstUrl(rawText)?.let { parseTrackingUrl(it) }

/**
 * The carrier's own public tracking page for a parcel, for "Open in browser" (upstream #168). Only
 * carriers whose page URL is known are listed; every URL here is also recognised by
 * [parseTrackingUrl], which the tests check.
 */
fun websiteTrackingUrl(service: Service, trackingId: String, postalCode: String?): String? {
  fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
  val id = enc(trackingId)
  val zip = postalCode?.filterNot { it.isWhitespace() }?.let(::enc)
  return when (service) {
    Service.UPS -> "https://www.ups.com/track?tracknum=$id"
    Service.USPS -> "https://tools.usps.com/go/TrackConfirmAction?qtc_tLabels1=$id"
    Service.GLS -> "https://gls-group.eu/EU/en/parcel-tracking?match=$id"
    Service.GLS_NETHERLANDS ->
        zip?.let { "https://www.gls-info.nl/tracking/ttlink?parcelNo=$id&zipCode=$it" }
    Service.POST_NL -> zip?.let { "https://jouw.postnl.nl/track-and-trace/$id-NL-$it" }
    Service.POLISH_POST -> "https://emonitoring.poczta-polska.pl/?numer=$id"
    Service.INPOST -> "https://inpost.pl/sledzenie-przesylek?number=$id"
    Service.SAMEDAY_RO -> "https://sameday.ro/#awb=$id"
    Service.SAMEDAY_HU -> "https://sameday.hu/#awb=$id"
    Service.SAMEDAY_BG -> "https://sameday.bg/#awb=$id"
    else -> null
  }
}
