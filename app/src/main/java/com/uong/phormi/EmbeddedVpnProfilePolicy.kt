package com.uong.phormi

/** Reject directives that could make a downloaded profile execute code or access local files. */
object EmbeddedVpnProfilePolicy {
    private val forbidden = setOf(
        "up", "down", "route-up", "route-pre-down", "ipchange", "tls-verify", "learn-address",
        "client-connect", "client-disconnect", "auth-user-pass-verify", "plugin", "script-security",
        "management", "config", "cd", "chroot", "daemon", "log", "log-append", "status",
        "writepid", "askpass", "pkcs12", "secret", "auth-user-pass", "http-proxy-user-pass",
        "pkcs11-providers", "capath", "extra-certs", "dh"
    )
    private val inlineOnly = setOf("ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2", "crl-verify")
    private val tag = Regex("^<([a-zA-Z0-9_-]+)>$")

    /** This is a conservative prefilter, not a complete OpenVPN parser. */
    fun rejection(config: String): String? {
        var inline: String? = null
        for (raw in config.lineSequence()) {
            val line = raw.trim()
            if (inline != null) {
                if (line.equals("</$inline>", ignoreCase = true)) inline = null
                continue
            }
            if (line.isBlank() || line.startsWith('#') || line.startsWith(';')) continue
            val open = tag.matchEntire(line)
            if (open != null) {
                val name = open.groupValues[1].lowercase()
                if (name in forbidden) return "Profile contains unsupported directive $name."
                inline = name
                continue
            }
            if (line.startsWith('<')) return "Profile contains an invalid inline block."
            val parts = line.split(Regex("\\s+"), limit = 2)
            val name = parts[0].removePrefix("--").lowercase()
            if (name in forbidden) return "Profile contains unsupported directive $name."
            if (name in inlineOnly && parts.getOrNull(1)?.substringBefore(' ') != "[inline]")
                return "Profile requires a local $name file; choose a server with inline certificates."
        }
        return if (inline != null) "Profile contains an unfinished inline block." else null
    }
}
