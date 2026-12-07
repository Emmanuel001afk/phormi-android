package com.uong.phormi

import java.net.URI
import java.util.Locale

/**
 * Address policy for everything that is not ordinary public web traffic.
 *
 * A browser has to open the addresses people actually use on a phone. Phormi used
 * to reject cleartext HTTP outright (`network_security_config` + a URI check), so a
 * LAN server such as `http://192.168.1.20:8080` could not be opened at all - Chrome
 * opens it, warns about it, and offers a one-tap override when needed.
 *
 * Rules kept from before:
 * - Public sites stay HTTPS-only. Cleartext is never silently allowed there.
 * - No arbitrary schemes, no `file:` browsing, no inline credentials in a URL.
 *
 * Rules added:
 * - Loopback, private LAN ranges, `.local` names, single-label hostnames
 *   (`http://files:8080`) and already-known LAN destinations may use HTTP.
 * - A user who explicitly types `http://` for a public host reaches a clear,
 *   dismissible "continue anyway" prompt instead of being silently blocked.
 */
object PhormiNetworkPolicy {
    /** Hosts the user already opened in cleartext, so revisits do not re-prompt. */
    const val KEY_CLEARTEXT_HOSTS = "cleartext_trusted_hosts"
    const val KEY_ALLOW_LAN_HTTP = "allow_lan_http"

    data class Reach(val allowed: Boolean, val reason: String)

    fun host(url: String?): String {
        val value = url?.trim().orEmpty()
        if (value.isEmpty()) return ""
        return runCatching {
            (URI(value).host ?: "").lowercase(Locale.ROOT).removePrefix("www.")
        }.getOrDefault("").removeSuffix(".")
    }

    fun isLoopback(host: String): Boolean =
        host == "localhost" || host == "127.0.0.1" || host == "::1" || host.endsWith(".localhost")

    /** RFC1918, CGNAT, link-local and mDNS names: the phone's own network. */
    fun isPrivateHost(rawHost: String): Boolean {
        val host = rawHost.lowercase(Locale.ROOT).removeSuffix(".")
            .removePrefix("[").removeSuffix("]")
        if (host.isEmpty()) return false
        if (isLoopback(host) || host.endsWith(".local") || host.endsWith(".lan") ||
            host.endsWith(".home.arpa") || host.endsWith(".internal")) return true
        fun octets(value: String): IntArray? {
            val parts = value.split('.')
            if (parts.size != 4) return null
            val nums = parts.mapNotNull { it.toIntOrNull()?.takeIf { n -> n in 0..255 } }
            return if (nums.size == 4) nums.toIntArray() else null
        }
        octets(host)?.let { o ->
            return when {
                o[0] == 10 -> true
                o[0] == 172 && o[1] in 16..31 -> true
                o[0] == 192 && o[1] == 168 -> true
                o[0] == 169 && o[1] == 254 -> true
                o[0] == 100 && o[1] in 64..127 -> true
                else -> false
            }
        }
        // IPv6 unique-local (fc00::/7) and link-local (fe80::/10).
        if (host.contains(':')) {
            if (host.startsWith("fc") || host.startsWith("fd")) return true
            if (host.startsWith("fe8") || host.startsWith("fe9") ||
                host.startsWith("fea") || host.startsWith("feb")) return true
        }
        // A bare single-label name (`http://nas`, `http://files:8080`) is an on-network
        // device, not a public domain, which always has at least one dot.
        return !host.contains('.') && !host.contains(':')
    }

    fun isCleartext(url: String?): Boolean = url?.trim()?.startsWith("http://", true) == true

    /**
     * @param trustedHosts hosts the user already chose to open over HTTP
     * @param allowLan whether site information should apply the local-network label
     */
    fun reach(
        url: String?,
        trustedHosts: Set<String> = emptySet(),
        allowLan: Boolean = true
    ): Reach {
        val value = url?.trim().orEmpty()
        if (value.isEmpty()) return Reach(false, "The address is empty.")
        if (value.startsWith("about:", true) || value.startsWith("https://phormi.local/", true)) {
            return Reach(true, "New tab")
        }
        val parsed = runCatching { URI(value) }.getOrNull()
            ?: return Reach(false, "The address is not a valid web URL.")
        val scheme = parsed.scheme?.lowercase(Locale.ROOT).orEmpty()
        if (scheme != "http" && scheme != "https") return Reach(false, "Only http and https addresses can be opened.")
        if (parsed.host.isNullOrBlank() || parsed.rawUserInfo != null) {
            return Reach(false, "A valid web host is required; embedded username and password are not allowed.")
        }
        if (scheme == "https") return Reach(true, "Secure connection")
        val target = host(value)
        val trusted = trustedHosts.map { it.lowercase(Locale.ROOT).removePrefix("www.") }.toSet()
        if (target.isNotEmpty() && target in trusted) return Reach(true, "You chose to open this address over HTTP.")
        // A private target remains usable regardless of the display preference. The
        // setting controls the extra local-network label, not whether the URL can load.
        if (isPrivateHost(target)) return Reach(
            true,
            if (allowLan) "Local network page over HTTP" else "HTTP page; local-network label disabled"
        )
        return Reach(
            false,
            "This address uses HTTP, which is not encrypted. " +
                "Phormi keeps public sites on HTTPS; continue only if you trust ${target.ifBlank { "this address" }}."
        )
    }

    /** Copy shown in the "continue over HTTP" prompt. */
    fun warningMessage(url: String): String {
        val target = host(url).ifBlank { url.orEmpty() }
        return "http:// addresses are not encrypted, so someone on the same network could read or change what is sent.\n\n" +
            "You asked to open:\n$url\n\nPurpose: browsing a site that has not enabled HTTPS, or a device on your local network.\n" +
            "Continue only if you trust $target."
    }

    /** Remember a host only after the user deliberately continued. */
    fun withTrustedHost(trusted: Set<String>, url: String): Set<String> {
        val target = host(url)
        if (target.isBlank()) return trusted
        return (trusted + target).toSet()
    }

    // --- What typed or pasted text becomes --------------------------------------

    /**
     * Schemes this browser recognises. Recognised is not the same as openable: a
     * `file:` address is recognised so it can be refused with a reason instead of
     * being treated as a host named "file".
     */
    private val KNOWN_SCHEMES = setOf(
        "http", "https", "file", "about", "data", "blob", "chrome", "content",
        "mailto", "tel", "ftp", "ftps", "ws", "wss", "javascript", "intent", "market"
    )
    private val OPENABLE_SCHEMES = setOf("http", "https")
    private val SCHEME_TEXT = Regex("^[a-z][a-z0-9+.-]*$")
    private val HOST_TEXT = Regex("^[A-Za-z0-9._:\\[\\]-]+$")

    /**
     * Turns what someone typed into an address this browser can open, or "" when it
     * should open nothing and the caller ought to say so.
     *
     * Screens that launch a URL used to prepend `https://` to anything without a
     * scheme, which broke three ordinary cases:
     * - `192.168.1.20:8080` became an HTTPS request to a LAN box that only speaks
     *   HTTP, although this policy explicitly allows cleartext on the local network;
     * - `HTTP://example.com` was handed back unchanged, and callers that test for a
     *   lowercase `http`/`https` prefix dropped it without a word;
     * - `kotlin tutorial` became `https://kotlin tutorial`.
     *
     * A single word is a search rather than a host unless it is addressed like a
     * device: `nas` is a query, `nas:8080` and `localhost` are not, and nothing else
     * can tell them apart.
     */
    fun launchTarget(raw: String?): String {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return ""
        val scheme = schemeOf(value)
        if (scheme != null) {
            if (!OPENABLE_SCHEMES.contains(scheme)) return ""
            val rest = value.substringAfter(':').trimStart('/')
            if (rest.isBlank()) return ""
            // Rebuilt rather than passed through: the scheme is lowercased because that
            // is the part callers match on, the authority because host names are not
            // case-sensitive, and the slashes are restored because "https:example.com"
            // is a scheme with no authority, which nothing opens. The path and query
            // keep their case, because those are case-sensitive.
            return "$scheme://" + withLowerAuthority(rest)
        }
        if (!looksLikeHost(value)) {
            // Punctuation alone is neither an address nor a query worth running.
            return if (value.none { it.isLetterOrDigit() }) "" else PhormiSearchHistory.searchUrl(value)
        }
        val hostOnly = hostOf(value.substringBefore('/'))
        val onNetwork = isLoopback(hostOnly) || isPrivateHost(hostOnly)
        return (if (onNetwork) "http://" else "https://") + withLowerAuthority(value)
    }

    /**
     * The scheme of an address, or null when it has none.
     *
     * A whitelist rather than "everything before the first colon", because
     * `localhost:8080` and `nas:8080` are a host and a port, not a scheme.
     */
    fun schemeOf(value: String?): String? {
        val text = value?.trim().orEmpty()
        val index = text.indexOf(':')
        if (index <= 0) return null
        val candidate = text.substring(0, index).lowercase(Locale.ROOT)
        if (!SCHEME_TEXT.matches(candidate)) return null
        return candidate.takeIf { KNOWN_SCHEMES.contains(it) }
    }

    /** True when typed text is a bare host or `host:port` rather than a phrase to search for. */
    fun looksLikeHost(value: String?): Boolean {
        val text = value?.trim().orEmpty()
        if (text.isEmpty() || text.contains(' ')) return false
        val authority = text.substringBefore('/')
        if (authority.isEmpty() || !HOST_TEXT.matches(authority)) return false
        // Punctuation alone is not an address; searching for it is more honest than
        // returning "https://:" for the browser to refuse later.
        if (authority.none { it.isLetterOrDigit() }) return false
        if (authority.contains('.') || authority.contains(':')) return true
        return isLoopback(authority.lowercase(Locale.ROOT))
    }

    /**
     * Lowercases the authority of an address and leaves the path and query alone.
     *
     * `HTTPS://Example.com/Path` and `https://example.com/Path` are the same page, but
     * a caller matching on a lowercase scheme prefix would drop the first one, and two
     * spellings of one host are two entries in history, bookmarks and site settings.
     */
    fun withLowerAuthority(value: String): String {
        val authority = value.substringBefore('/')
        val rest = if (value.length > authority.length) value.substring(authority.length) else ""
        return authority.lowercase(Locale.ROOT) + rest
    }

    /** The host of a bare `host`, `host:port` or `[IPv6]:port` authority. */
    fun hostOf(authority: String?): String {
        val text = authority?.trim().orEmpty()
        if (text.startsWith("[")) return text.substringBefore(']').removePrefix("[")
        val parts = text.split(':')
        if (parts.size == 2 && parts[1].isNotEmpty() && parts[1].all { it.isDigit() }) return parts[0]
        return text
    }
}
