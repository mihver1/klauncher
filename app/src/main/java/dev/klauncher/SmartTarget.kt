package dev.klauncher

import java.net.IDN
import java.net.URI
import java.net.URISyntaxException

internal enum class TargetKind { WEB, PHONE, EMAIL }
internal data class SmartTarget(val kind: TargetKind, val value: String)

private val hidden = Regex("""[\p{Cc}\p{Cf}\p{Cs}]""")
private val localPart = Regex("""[\p{L}\p{Nd}_+'-]+(?:\.[\p{L}\p{Nd}_+'-]+)*""")

/** Recognize the entire query, never a link or number embedded in other text. */
internal fun smartTarget(input: String): SmartTarget? {
    if (input.length !in 1..2048 || hidden.containsMatchIn(input)) return null
    val text = input.trim(' ')
    phoneNumber(text)?.let { return SmartTarget(TargetKind.PHONE, it) }
    if (text.any(Char::isWhitespace)) return null

    val at = text.indexOf('@')
    if (at in 1..64 && text.length <= 254 && localPart.matches(text.substring(0, at)) &&
        validDomain(text.substring(at + 1))) return SmartTarget(TargetKind.EMAIL, text)

    return webAddress(text)?.let { SmartTarget(TargetKind.WEB, it) }
}

// Validate DNS labels locally. Never resolve the host or rewrite the user's spelling.
private fun validDomain(host: String): Boolean {
    if (host.length !in 4..253 || '.' !in host || host.any { !it.isLetterOrDigit() && it !in ".-" }) return false
    val ascii = try {
        IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES)
    } catch (_: IllegalArgumentException) {
        return false
    }
    if (ascii.length > 253) return false
    val labels = ascii.split('.')
    if (labels.any { it.isEmpty() || (it.startsWith("xn--", true) && IDN.toUnicode(it) == it) }) return false
    val suffix = labels.last()
    return suffix.startsWith("xn--", true) || (suffix.length >= 2 && suffix.all(Char::isLetter))
}

// Browsers can interpret leading zeros as octal; accept only canonical decimal octets.
private fun validIpv4(host: String): Boolean {
    if (host.length !in 7..15) return false
    val octets = host.split('.')
    return octets.size == 4 && octets.all {
        val n = it.toIntOrNull()
        n != null && n in 0..255 && n.toString() == it
    }
}

private val escapedControl = Regex("""%(?:[01][0-9a-fA-F]|7[fF])""")

private fun webAddress(text: String): String? {
    val explicit = text.startsWith("http://", true) || text.startsWith("https://", true)
    if (!explicit && '.' !in text) return null
    if ('\\' in text || escapedControl.containsMatchIn(text)) return null
    val url = if (explicit) text else "https://$text"
    val uri = try { URI(url) } catch (_: URISyntaxException) { return null }
    // URI.host/port/userInfo may all be absent for an internationalized authority.
    val authority = uri.rawAuthority ?: return null
    if ('@' in authority || '%' in authority) return null
    val host = if (authority.endsWith(']')) authority else authority.substringBeforeLast(':')
    if (host != authority) {
        val port = authority.substring(host.length + 1)
        if (port.length !in 1..5 || port.any { it !in '0'..'9' } || port.toInt() !in 1..65535) return null
    }
    // Only an explicit web scheme opts in to localhost or a literal IP address.
    val literal = explicit && uri.host != null &&
        (host.equals("localhost", true) || host.startsWith('[') || validIpv4(host))
    if (!literal && !validDomain(host)) return null
    return uri.scheme.lowercase() + url.substring(uri.scheme.length)
}

private val phone = Regex("""(?:\+?[0-9]{1,3}[ -]?)?(?:\([0-9]{2,5}\) ?)?[0-9]+(?:[ -][0-9]{2,})*""")
// A dash could mean subtraction: require a recognizable 555-0123 or 123-45-67 layout.
private val groupedPhone = Regex(
    """\+?(?:[0-9]{1,3}[ -])?(?:[0-9]{3}[ -])?[0-9]{3}[ -](?:[0-9]{4}|[0-9]{2}[ -][0-9]{2})""",
)
private const val YEAR = "(?:19|20)[0-9]{2}"
private const val MONTH = "(?:0[1-9]|1[0-2])"
private const val DAY = "(?:0[1-9]|[12][0-9]|3[01])"
private val dateLike = Regex(
    "$YEAR$MONTH$DAY|$DAY$MONTH$YEAR|$MONTH$DAY$YEAR|" +
        "$YEAR [0-9]{1,2} [0-9]{1,2}|[0-9]{1,2} [0-9]{1,2} $YEAR",
)

private fun phoneNumber(text: String): String? {
    if (text.length !in 7..32 || !phone.matches(text) || dateLike.matches(text)) return null
    if ('-' in text && '(' !in text && !groupedPhone.matches(text)) return null
    val digits = text.filter { it in '0'..'9' }
    if (digits.length !in 7..15) return null
    return if (text.startsWith('+')) "+$digits" else digits
}
