package com.bargames.venuebox.client

import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom

/** scheme://host:port with the default port filled in; null for anything that isn't http(s). */
fun origin(url: String?): String? {
    val u = try {
        URI(url ?: return null)
    } catch (_: Exception) {
        return null
    }
    val scheme = u.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") return null
    val host = u.host?.lowercase()?.trim('[', ']') ?: return null
    val port = if (u.port > 0) u.port else if (scheme == "https") 443 else 80
    return "$scheme://$host:$port"
}

/**
 * Box 0.36.0 kiosks: a tap may only open a page on the shown page's origin. When the shown
 * page has no origin (the box's data: idle page), only the box's own address is allowed.
 */
fun kioskAllows(target: String, shown: String?, box: String?): Boolean {
    val t = origin(target) ?: return false
    val s = origin(shown)
    if (s != null) return t == s
    val b = origin(box) ?: return false
    return t == b
}

/** The kiosk-lock PIN: 4 to 8 digits. */
fun validPin(pin: String) = pin.length in 4..8 && pin.all { it in '0'..'9' }

/** "salt:sha256(salt + pin)", hex; stored instead of the PIN. */
fun hashPin(pin: String, salt: String = newSalt()): String = "$salt:${sha256(salt + pin)}"

fun checkPin(pin: String, stored: String?): Boolean {
    val (salt, hash) = stored?.split(':', limit = 2)?.takeIf { it.size == 2 } ?: return false
    return MessageDigest.isEqual(sha256(salt + pin).toByteArray(), hash.toByteArray())
}

private fun newSalt() = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
