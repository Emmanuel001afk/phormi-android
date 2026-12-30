package com.uong.phormi

import java.util.Base64

/**
 * Pure parsing and wording for the free public VPN server list.
 *
 * The feed is a CSV published by VPN Gate and mirrored by a community repository. Both are
 * written by volunteers and both put free text in the middle of the row, so the two things this
 * object refuses to do are guess and flatter:
 *
 * - columns are found by **name** from the header the feed publishes, with the documented fixed
 *   order only as a fallback. A naive comma split on fixed indices silently shifts every later
 *   column the first time an operator writes a comma inside a quoted message, and the base64
 *   profile that lands in the wrong column is handed straight to a VPN engine;
 * - a decoded profile is checked for the directives that make it an OpenVPN config before
 *   Phormi offers to use it;
 * - the numbers on a row are labelled as what they are. "Ping 17 ms" is the operator's own
 *   measurement, usually taken in Japan, not a measurement of this device, and the feed also
 *   carries who runs the exit node and how long they keep logs - which a privacy tool has no
 *   business discarding.
 */
object PhormiVpnSourcePolicy {

    /** Per-source cap, so a runaway mirror cannot grow the list without bound. */
    const val MAX_ROWS = 400

    /** How long a fetched list may be reused without touching the network again. */
    const val CACHE_TTL_MS = 10 * 60_000L

    /** Whole-fetch budget. Both sources are asked at once, so this is not per source. */
    const val FETCH_TIMEOUT_MS = 25_000L

    /** Individual socket budgets, kept short enough to fit inside [FETCH_TIMEOUT_MS]. */
    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 20_000

    private const val CACHE_HEADER = "phormi-vpn-cache-v1"
    private const val FIELD_SEPARATOR = '\u0001'

    /** A place the list is fetched from. HTTPS only; a plain-HTTP mirror is not a source. */
    data class Source(val label: String, val url: String)

    val sources = listOf(
        Source("VPN Gate", "https://www.vpngate.net/api/iphone/"),
        Source("Community mirror", "https://raw.githubusercontent.com/sinspired/VpngateAPI/main/servers.csv")
    )

    /**
     * One usable server.
     *
     * @param score the operator's own throughput score; it says nothing about this device
     * @param ping the operator's own last measurement in milliseconds, not a local one
     * @param logType how long the operator declares they keep logs, verbatim from the feed
     * @param operator who runs the exit node
     * @param sources which feeds published this address, so a row found twice says so
     */
    data class Server(
        val country: String,
        val countryCode: String,
        val host: String,
        val ip: String,
        val score: Long,
        val ping: Int,
        val speed: Long,
        val sessions: Int,
        val logType: String,
        val operator: String,
        val message: String,
        val ovpnBase64: String,
        val sources: List<String>
    ) {
        val identity: String get() = ip.ifBlank { host }
    }

    /**
     * What one source produced: servers, or the reason it produced none.
     *
     * @param bytes what the feed cost over the wire after compression, so the list is not
     *   presented as free
     */
    data class Outcome(
        val source: Source,
        val servers: List<Server>,
        val error: String?,
        val bytes: Long = 0L
    ) {
        val ok: Boolean get() = error == null
    }

    /** The documented column order, used only when the feed publishes no header line. */
    private val fallbackColumns = listOf(
        "HostName", "IP", "Score", "Ping", "Speed", "CountryLong", "CountryShort",
        "NumVpnSessions", "Uptime", "TotalUsers", "TotalTraffic", "LogType", "Operator",
        "Message", "OpenVPN_ConfigData_Base64"
    )

    /**
     * Split one CSV line honouring double quotes.
     *
     * `"a,b",c` is two fields, and `""` inside a quoted field is one literal quote. The feed
     * already publishes quoted messages, so this is not a hypothetical.
     */
    fun splitCsvLine(line: String): List<String> {
        val fields = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var index = 0
        while (index < line.length) {
            val char = line[index]
            when {
                inQuotes && char == '"' -> {
                    if (index + 1 < line.length && line[index + 1] == '"') {
                        field.append('"')
                        index++
                    } else {
                        inQuotes = false
                    }
                }
                char == '"' -> inQuotes = true
                char == ',' && !inQuotes -> {
                    fields.add(field.toString())
                    field.setLength(0)
                }
                else -> field.append(char)
            }
            index++
        }
        fields.add(field.toString())
        return fields
    }

    /**
     * Parse one feed.
     *
     * Lines starting with `*` are the feed's own marker and lines starting with `#` are its
     * header comment; both are skipped as data, and the header is what names the columns.
     */
    fun parseCsv(csv: String, sourceLabel: String): List<Server> {
        val lines = csv.lineSequence().map { it.trimEnd('\r') }.toList()
        val headerLine = lines.firstOrNull { it.startsWith("#") }
        val columns = if (headerLine != null) {
            splitCsvLine(headerLine.removePrefix("#")).map { it.trim() }
        } else {
            emptyList()
        }
        // The header is used when it names the two columns this parser cannot work without.
        // Anything less and the documented fixed order is the only honest fallback.
        val names = if (columns.any { it.equals("IP", ignoreCase = true) } &&
            columns.any { it.equals("OpenVPN_ConfigData_Base64", ignoreCase = true) }
        ) {
            columns
        } else {
            fallbackColumns
        }
        val indexOf: (String) -> Int = { name -> names.indexOfFirst { it.equals(name, ignoreCase = true) } }
        val ipAt = indexOf("IP")
        val configAt = indexOf("OpenVPN_ConfigData_Base64")
        if (ipAt < 0 || configAt < 0) return emptyList()
        val hostAt = indexOf("HostName")
        val scoreAt = indexOf("Score")
        val pingAt = indexOf("Ping")
        val speedAt = indexOf("Speed")
        val countryAt = indexOf("CountryLong")
        val codeAt = indexOf("CountryShort")
        val sessionsAt = indexOf("NumVpnSessions")
        val logAt = indexOf("LogType")
        val operatorAt = indexOf("Operator")
        val messageAt = indexOf("Message")

        val servers = mutableListOf<Server>()
        for (line in lines) {
            if (servers.size >= MAX_ROWS) break
            if (line.isBlank() || line.startsWith("*") || line.startsWith("#")) continue
            val fields = splitCsvLine(line)
            if (fields.size <= maxOf(ipAt, configAt)) continue
            val ip = fields[ipAt].trim()
            val config = fields[configAt].trim().filter { !it.isWhitespace() }
            if (ip.isBlank() || config.isBlank()) continue
            servers.add(
                Server(
                    country = fields.getOrNull(countryAt)?.trim()?.ifBlank { null } ?: "Unknown",
                    countryCode = fields.getOrNull(codeAt)?.trim()?.ifBlank { null } ?: "?",
                    host = fields.getOrNull(hostAt)?.trim().orEmpty(),
                    ip = ip,
                    score = fields.getOrNull(scoreAt)?.trim()?.toLongOrNull() ?: 0L,
                    ping = fields.getOrNull(pingAt)?.trim()?.toIntOrNull() ?: 0,
                    speed = fields.getOrNull(speedAt)?.trim()?.toLongOrNull() ?: 0L,
                    sessions = fields.getOrNull(sessionsAt)?.trim()?.toIntOrNull() ?: 0,
                    logType = fields.getOrNull(logAt)?.trim().orEmpty(),
                    operator = fields.getOrNull(operatorAt)?.trim().orEmpty(),
                    message = fields.getOrNull(messageAt)?.trim().orEmpty(),
                    ovpnBase64 = config,
                    sources = listOf(sourceLabel)
                )
            )
        }
        return servers
    }

    /**
     * Fold every source into one list.
     *
     * The same address published by both feeds is one row that names both feeds. Order is the
     * operator's score, then their ping - both are the operator's numbers, which is why the row
     * says so rather than pretending to rank by this device's latency.
     */
    fun merge(outcomes: List<Outcome>): List<Server> {
        val byIdentity = linkedMapOf<String, Server>()
        for (outcome in outcomes) {
            for (server in outcome.servers) {
                val existing = byIdentity[server.identity]
                byIdentity[server.identity] = if (existing == null) {
                    server
                } else {
                    val union = (existing.sources + server.sources.filter { it !in existing.sources })
                    // The first source to publish an address keeps its metadata; only the source
                    // list is widened, so a row cannot flicker between two feeds' wording.
                    existing.copy(sources = union)
                }
            }
        }
        return byIdentity.values
            .sortedWith(compareByDescending<Server> { it.score }.thenBy { it.ping }.thenBy { it.identity })
            .take(MAX_ROWS)
    }

    /** Case-insensitive search across everything the row actually knows. */
    fun matches(server: Server, query: String): Boolean {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return true
        return needle in server.country.lowercase() ||
            needle in server.countryCode.lowercase() ||
            needle in server.ip.lowercase() ||
            needle in server.host.lowercase() ||
            needle in server.operator.lowercase() ||
            needle in server.logType.lowercase() ||
            server.sources.any { needle in it.lowercase() }
    }

    /**
     * Decode a base64 profile.
     *
     * The feed wraps the config in newlines and the standard alphabet, but a mirror is free to
     * re-wrap it, so whitespace is dropped first and the URL-safe alphabet is tried second.
     */
    fun decodeProfile(base64: String?): String? {
        val compact = base64?.filter { !it.isWhitespace() }.orEmpty()
        if (compact.isEmpty()) return null
        val decoded = try {
            Base64.getDecoder().decode(compact)
        } catch (_: IllegalArgumentException) {
            try {
                Base64.getUrlDecoder().decode(compact)
            } catch (_: IllegalArgumentException) {
                return null
            }
        }
        return runCatching { String(decoded, Charsets.UTF_8) }.getOrNull()
    }

    /**
     * Whether a decoded text is an OpenVPN config Phormi can hand to an engine.
     *
     * A shifted column or a truncated cell decodes to base64-valid garbage; sending that to a
     * VPN engine is how a user ends up staring at an engine error they cannot act on. The check
     * ignores comment lines, because these profiles ship a long commented preamble.
     */
    fun isProfile(text: String?): Boolean {
        val directives = directives(text)
        if (directives.isEmpty()) return false
        val names = directives.map { it.first }
        val remote = directives.firstOrNull { it.first == "remote" }
        val remoteHasHost = (remote?.second?.isNotBlank() == true)
        val hasCa = "<ca>" in names || "ca" in names
        val hasTransport = "proto" in names || "dev" in names
        return remoteHasHost && hasCa && hasTransport
    }

    /** Decode and validate in one step: null when the cell is not a usable profile. */
    fun profileOrNull(base64: String?): String? = decodeProfile(base64)?.takeIf { isProfile(it) }

    /**
     * Directive lines of a profile as name/rest pairs, in file order, comments dropped.
     *
     * Inline blocks (`<ca>` … `</ca>`) are reported as a directive named `<ca>` so [isProfile]
     * can see them without walking the block.
     */
    fun directives(text: String?): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        for (raw in text.orEmpty().lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.startsWith("<") && line.endsWith(">")) {
                val tag = line.trim('<', '>')
                // A closing tag ends a block; only the opening tag names a directive.
                if (!tag.startsWith("/")) out.add("<$tag>" to "")
                continue
            }
            val parts = line.split(Regex("\\s+"), 2)
            out.add(parts[0].lowercase() to (parts.getOrNull(1)?.trim().orEmpty()))
        }
        return out
    }

    /** "tcp/443" for a profile that declares both, or null when it declares neither. */
    fun profileSummary(text: String?): String? {
        val directives = directives(text)
        val remote = directives.firstOrNull { it.first == "remote" }?.second.orEmpty()
        val port = remote.split(Regex("\\s+")).getOrNull(1)?.takeWhile { it.isDigit() }.orEmpty()
        val proto = directives.firstOrNull { it.first == "proto" }?.second.orEmpty()
            .substringBefore('-').lowercase()
        return when {
            proto.isNotEmpty() && port.isNotEmpty() -> "$proto/$port"
            proto.isNotEmpty() -> proto
            port.isNotEmpty() -> "port $port"
            else -> null
        }
    }

    /**
     * The operator's declared log retention, in words.
     *
     * The feed publishes values like `2weeks` and `nolog`. Anything unrecognisable is quoted
     * back rather than smoothed into a promise.
     */
    fun logRetention(logType: String?): String {
        val raw = logType?.trim().orEmpty()
        if (raw.isEmpty()) return "log policy not declared"
        val lowered = raw.lowercase()
        if (lowered in listOf("nolog", "no logs", "none", "no")) return "declares no logs"
        val match = Regex("""^(\d+)\s*(second|minute|hour|day|week|month|year)s?$""").find(lowered)
        if (match != null) {
            val amount = match.groupValues[1]
            val unit = match.groupValues[2]
            if (amount == "0") return "declares no log retention"
            return "keeps logs for $amount $unit${if (amount == "1") "" else "s"}"
        }
        return "log policy: $raw"
    }

    /** Row line 1: where the server is and what to dial. */
    fun title(server: Server): String =
        "${server.country} (${server.countryCode}) · ${server.ip.ifBlank { server.host }}"

    /** Row line 2: the transport, whose measurement the ping is, and which feeds said so. */
    fun meta(server: Server, summary: String?): String {
        val transport = summary?.takeIf { it.isNotBlank() } ?: "OpenVPN"
        val measured = "ping ${server.ping} ms as measured by the operator"
        val feeds = server.sources.joinToString(" + ")
        return "$transport · $measured · $feeds"
    }

    /** Row line 3: who runs the exit node and what they say about logs. */
    fun privacy(server: Server): String {
        val who = server.operator.ifBlank { "an unknown volunteer" }
        return "Run by $who · ${logRetention(server.logType)}"
    }

    /**
     * What one fetch attempt is worth in words.
     *
     * "All VPN sources empty or offline" was the only thing a failure ever produced, which tells
     * a user nothing about which source failed or why.
     */
    fun describeFailure(httpStatus: Int?, ioMessage: String?): String {
        if (httpStatus != null) return "returned HTTP $httpStatus"
        val message = ioMessage?.lowercase().orEmpty()
        return when {
            message.isEmpty() -> "unreachable"
            "timeout" in message || "timed out" in message -> "timed out"
            "unknownhost" in message || "unable to resolve" in message || "no address" in message ->
                "could not be resolved"
            "ssl" in message || "tls" in message || "certificate" in message || "handshake" in message ->
                "TLS failed"
            "econnrefused" in message || "connection refused" in message -> "refused the connection"
            "interrupted" in message -> "was cancelled"
            else -> "unreachable"
        }
    }

    /** One line per source: what it gave and what it cost, or why it gave nothing. */
    fun sourceReport(outcomes: List<Outcome>): String =
        outcomes.joinToString(" · ") { outcome ->
            if (outcome.ok) {
                val cost = if (outcome.bytes > 0L) " (${sizeWords(outcome.bytes)} read)" else ""
                "${outcome.source.label}: ${outcome.servers.size}$cost"
            } else {
                "${outcome.source.label}: ${outcome.error ?: "no servers"}"
            }
        }

    /** A downloaded size in words, because the list costs real data on a metered connection. */
    fun sizeWords(bytes: Long): String {
        val size = bytes.coerceAtLeast(0L)
        return when {
            size < 1_024L -> "$size B"
            size < 1_024L * 1_024L -> "${(size + 512L) / 1_024L} kB"
            else -> {
                val mb = size.toDouble() / (1_024.0 * 1_024.0)
                // Locale.US so a size is the same number everywhere and can be asserted on.
                "${String.format(java.util.Locale.US, "%.1f", mb)} MB"
            }
        }
    }

    /** The list line under the search box, including how stale a reused list is. */
    fun listReport(total: Int, shown: Int, countries: Int, cacheAgeMs: Long?): String {
        val counts = "Showing $shown of $total · $countries countries"
        if (cacheAgeMs == null) return counts
        return "$counts · list is ${ageWords(cacheAgeMs)} old"
    }

    /** A cached list may be published as-is only while it is younger than [CACHE_TTL_MS]. */
    fun cacheIsFresh(cacheAgeMs: Long?): Boolean = cacheAgeMs != null && cacheAgeMs < CACHE_TTL_MS

    /** Human words for a duration, shared with the state policy's wording. */
    fun ageWords(ageMs: Long): String = PhormiVpnStatePolicy.ageWords(ageMs)

    /**
     * Serialise a list for the on-disk cache.
     *
     * Deliberately not JSON: the cache is read on a background thread by this object alone, and
     * a line-per-server format with a unit separator cannot be confused by the free text the
     * feed publishes in the operator and message columns.
     */
    fun encodeCache(servers: List<Server>): String = buildString { writeCache(this, servers) }

    /** Stream rows to disk instead of constructing a second multi-megabyte cache in memory. */
    fun writeCache(output: Appendable, servers: List<Server>) {
        output.append(CACHE_HEADER).append('\n')
        for (server in servers.take(MAX_ROWS)) {
            val cells = listOf(
                server.country, server.countryCode, server.host, server.ip,
                server.score.toString(), server.ping.toString(), server.speed.toString(),
                server.sessions.toString(), server.logType, server.operator, server.message,
                server.ovpnBase64
            )
            cells.forEachIndexed { index, value ->
                if (index > 0) output.append(FIELD_SEPARATOR)
                output.append(cell(value))
            }
            output.append(FIELD_SEPARATOR)
                .append(server.sources.joinToString("|") { cell(it) }).append('\n')
        }
    }

    /** Bounds apply even to a truncated or damaged cache, not just our own writer. */
    const val MAX_CACHE_CHARS = 8 * 1024 * 1024
    private const val MAX_CACHE_LINE_CHARS = 256 * 1024

    fun decodeCache(text: String?): List<Server> =
        if (text == null) emptyList() else readCache(text.reader())

    /**
     * Decode one row at a time rather than loading and duplicating the entire cache. Profiles
     * must remain available for connection, but the input text and a second list of its lines
     * do not. A damaged cache exceeding either bound is rejected, not partially trusted.
     * The caller owns and closes [input].
     */
    fun readCache(input: java.io.Reader): List<Server> {
        val reader = if (input is java.io.BufferedReader) input else input.buffered()
        var total = 0
        fun nextLine(): String? {
            val line = StringBuilder()
            while (true) {
                val c = reader.read()
                if (c < 0) return if (line.isEmpty()) null else line.toString().trimEnd('\r')
                if (++total > MAX_CACHE_CHARS) throw IllegalArgumentException("cache is too large")
                if (c == '\n'.code) return line.toString().trimEnd('\r')
                if (line.length >= MAX_CACHE_LINE_CHARS) throw IllegalArgumentException("cache row is too large")
                line.append(c.toChar())
            }
        }
        return try {
            var line: String?
            do { line = nextLine() } while (line != null && line.isBlank())
            if (line != CACHE_HEADER) return emptyList()
            val servers = mutableListOf<Server>()
            while (servers.size < MAX_ROWS) {
                line = nextLine() ?: break
                if (line.isBlank()) continue
                val cells = line.split(FIELD_SEPARATOR)
                if (cells.size < 13) continue
                val config = cells[11]
                if (config.isBlank() || (cells[3].isBlank() && cells[2].isBlank())) continue
                servers.add(
                    Server(
                        country = cells[0], countryCode = cells[1], host = cells[2], ip = cells[3],
                        score = cells[4].toLongOrNull() ?: 0L, ping = cells[5].toIntOrNull() ?: 0,
                        speed = cells[6].toLongOrNull() ?: 0L, sessions = cells[7].toIntOrNull() ?: 0,
                        logType = cells[8], operator = cells[9], message = cells[10],
                        ovpnBase64 = config, sources = cells[12].split("|").filter { it.isNotBlank() }
                    )
                )
            }
            servers
        } catch (_: java.io.IOException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    /**
     * A cached cell cannot be allowed to carry the separators the format relies on. Applied to
     * each source label separately, so the `|` that joins them survives as a separator.
     */
    private fun cell(value: String): String =
        value.replace(FIELD_SEPARATOR, ' ').replace('\n', ' ').replace('\r', ' ').replace("|", "/")
}
