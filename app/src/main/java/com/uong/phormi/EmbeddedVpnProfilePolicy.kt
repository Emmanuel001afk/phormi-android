package com.uong.phormi

/** Reject directives that could make a downloaded profile execute code or access local files. */
object EmbeddedVpnProfilePolicy {
    // Downloaded profiles are untrusted. ConfigParser passes unknown options through to
    // OpenVPN as custom configuration, so a denylist is not a safe boundary.
    private val allowed = setOf(
        "client", "tls-client", "dev", "proto", "remote", "remote-random", "port", "rport",
        "nobind", "persist-key", "persist-tun", "resolv-retry", "connect-retry",
        "connect-retry-max", "connect-timeout", "server-poll-timeout", "float", "verb",
        "cipher", "data-ciphers", "ncp-ciphers", "auth", "auth-nocache", "remote-cert-tls",
        "verify-x509-name", "tls-version-min", "tls-version-max", "tls-cipher",
        "tls-ciphersuites", "tls-cert-profile", "key-direction", "comp-lzo", "compress",
        "ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2", "crl-verify"
    )
    private val inlineOnly = setOf("ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2", "crl-verify")
    private val tag = Regex("^<([a-zA-Z0-9_-]+)>$")

    /** This is a conservative prefilter, not a complete OpenVPN parser. */
    fun rejection(config: String): String? {
        var inline: String? = null
        for ((index, raw) in config.lineSequence().withIndex()) {
            // ConfigParser strips a UTF-8 BOM only on the first line.
            val line = (if (index == 0) raw.removePrefix("\uFEFF") else raw).trim()
            if (inline != null) {
                if (line == "</$inline>") inline = null
                continue
            }
            if (line.isBlank() || line.startsWith('#') || line.startsWith(';')) continue
            val open = tag.matchEntire(line)
            if (open != null) {
                val name = open.groupValues[1]
                // A <connection> block is parsed as another config by upstream, not as
                // inert certificate data. Unknown blocks may also become custom options.
                if (name !in inlineOnly) return "Profile contains unsupported inline block $name."
                inline = name
                continue
            }
            if (line.startsWith('<')) return "Profile contains an invalid inline block."
            val parts = line.split(Regex("\\s+"), limit = 2)
            val rawName = parts[0].removePrefix("--")
            // Upstream accepts quoting and escapes in option names. Do not try to
            // reinterpret those differently from its parser for downloaded profiles.
            if (!rawName.matches(Regex("[a-zA-Z0-9_-]+")))
                return "Profile contains an unsupported directive name."
            val name = rawName
            if (name !in allowed) return "Profile contains unsupported directive $name."
            if (name in inlineOnly && parts.getOrNull(1)?.substringBefore(' ') != "[inline]")
                return "Profile requires a local $name file; choose a server with inline certificates."
        }
        return if (inline != null) "Profile contains an unfinished inline block." else null
    }
}
