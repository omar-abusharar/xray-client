package com.oabsh.xrayclient

import android.net.Uri
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Parser / serialiser for `vless://` share links.
 *
 * Format:
 *   vless://UUID@host:port?type=tcp&security=reality&pbk=..&fp=..&sni=..&sid=..&spx=..#label
 *
 * Only Reality-over-TCP is handled, which is what this app supports. Anything else
 * (ws, grpc, xtls, plain tls) is rejected rather than silently mis-parsed into a
 * profile that would fail at connect time with a confusing error.
 */
object VlessUri {

    class ParseError(message: String) : Exception(message)

    fun parse(raw: String): Profile {
        val text = raw.trim()
        if (!text.startsWith("vless://", ignoreCase = true)) {
            throw ParseError("Not a vless:// link")
        }

        val uri = try {
            Uri.parse(text)
        } catch (e: Exception) {
            throw ParseError("Malformed link")
        }

        val uuid = uri.userInfo?.takeIf { it.isNotBlank() }
            ?: throw ParseError("Missing UUID")
        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: throw ParseError("Missing server address")
        val port = uri.port.takeIf { it > 0 } ?: 443

        fun q(key: String): String? = try {
            uri.getQueryParameter(key)?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }

        val security = q("security")?.lowercase()
        if (security != "reality") {
            throw ParseError("Only Reality is supported (got: ${security ?: "none"})")
        }
        val network = q("type")?.lowercase() ?: "tcp"
        if (network != "tcp") {
            throw ParseError("Only TCP transport is supported (got: $network)")
        }

        val publicKey = q("pbk") ?: throw ParseError("Missing public key (pbk)")
        val serverName = q("sni") ?: throw ParseError("Missing SNI")

        // Label lives in the fragment, percent-encoded.
        val label = uri.fragment
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?.takeIf { it.isNotBlank() }
            ?: host

        return Profile(
            name = label,
            address = host,
            port = port,
            uuid = uuid,
            publicKey = publicKey,
            shortId = q("sid").orEmpty(),
            serverName = serverName,
            fingerprint = q("fp") ?: "chrome",
            spiderX = q("spx") ?: "/"
            // mtu and dns keep their defaults; they are client-side choices, not part
            // of the link. MTU 1400 matters on this network - see XrayConfig.
        )
    }

    /** Round-trips a Profile back to a share link. */
    fun serialise(p: Profile): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        val query = listOf(
            "type=tcp",
            "security=reality",
            "pbk=${enc(p.publicKey)}",
            "fp=${enc(p.fingerprint)}",
            "sni=${enc(p.serverName)}",
            "sid=${enc(p.shortId)}",
            "spx=${enc(p.spiderX)}"
        ).joinToString("&")
        return "vless://${p.uuid}@${p.address}:${p.port}?$query#${enc(p.name)}"
    }
}
