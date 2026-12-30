package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class PhormiVpnSourcePolicyTest {
    private val policy = PhormiVpnSourcePolicy

    private val profile = """
        # OpenVPN 2.0 Sample Configuration File
        # for PacketiX VPN / SoftEther VPN Server
        dev tun
        proto tcp
        remote 219.100.37.186 443
        ;http-proxy [proxy server] [proxy port]
        cipher AES-128-CBC
        auth SHA1
        client
        verb 3
        <ca>
        -----BEGIN CERTIFICATE-----
        MIIFazCCA1OgAwIBAgIRAIIQz7DSQONZRGPgu2OCiwAwDQYJKoZIhvcNAQELBQAw
        -----END CERTIFICATE-----
        </ca>
        <cert>
        -----BEGIN CERTIFICATE-----
        MIICxjCCAa4CAQAwDQYJKoZIhvcNAQEFBQAwKTEaMBgGA1UEAxMRVlBOR2F0ZUNs
        -----END CERTIFICATE-----
        </cert>
        <key>
        -----BEGIN RSA PRIVATE KEY-----
        MIIEpAIBAAKCAQEA5h2lgQQYUjwoKYJbzVZA5VcIGd5otPc/hP3FBcOvV7wX1SdU
        -----END RSA PRIVATE KEY-----
        </key>
    """.trimIndent()

    private val profileBase64 = Base64.getEncoder().encodeToString(profile.toByteArray(Charsets.UTF_8))

    /** How the feed actually publishes it: wrapped at 76 columns with CRLF, like the real file. */
    private val wrappedBase64 =
        Base64.getMimeEncoder(76, byteArrayOf('\r'.code.toByte(), '\n'.code.toByte()))
            .encodeToString(profile.toByteArray(Charsets.UTF_8))

    private val header = "*vpn_servers\n" +
        "#HostName,IP,Score,Ping,Speed,CountryLong,CountryShort,NumVpnSessions,Uptime,TotalUsers," +
        "TotalTraffic,LogType,Operator,Message,OpenVPN_ConfigData_Base64\n"

    private fun dataRow(
        host: String = "public-vpn-242",
        ip: String = "219.100.37.186",
        score: String = "2877843",
        ping: String = "17",
        speed: String = "191783985",
        country: String = "Japan",
        code: String = "JP",
        sessions: String = "128",
        logType: String = "2weeks",
        operator: String = "Daiyuu Nobori_ Japan. Academic Use Only.",
        message: String = "",
        config: String = profileBase64
    ): String = listOf(
        host, ip, score, ping, speed, country, code, sessions,
        "3753969306", "2776985", "173877834723225", logType, operator, message, config
    ).joinToString(",")

    private fun server(
        ip: String = "1.2.3.4",
        score: Long = 100L,
        ping: Int = 20,
        country: String = "Japan",
        code: String = "JP",
        source: String = "VPN Gate",
        operator: String = "Someone",
        logType: String = "2weeks"
    ) = PhormiVpnSourcePolicy.Server(
        country = country,
        countryCode = code,
        host = "public-vpn-1",
        ip = ip,
        score = score,
        ping = ping,
        speed = 1L,
        sessions = 4,
        logType = logType,
        operator = operator,
        message = "",
        ovpnBase64 = profileBase64,
        sources = listOf(source)
    )

    @Test fun `the published feed parses into every column it carries`() {
        val parsed = policy.parseCsv(header + dataRow() + "\n", "VPN Gate")
        assertEquals("one row in, one row out", 1, parsed.size)
        val row = parsed.single()
        assertEquals("Japan", row.country)
        assertEquals("JP", row.countryCode)
        assertEquals("219.100.37.186", row.ip)
        assertEquals("public-vpn-242", row.host)
        assertEquals(2877843L, row.score)
        assertEquals(17, row.ping)
        assertEquals(191783985L, row.speed)
        assertEquals(128, row.sessions)
        assertEquals("2weeks", row.logType)
        assertEquals(
            "who runs the exit node is kept, not dropped",
            "Daiyuu Nobori_ Japan. Academic Use Only.",
            row.operator
        )
        assertEquals(profileBase64, row.ovpnBase64)
        assertEquals(listOf("VPN Gate"), row.sources)
    }

    @Test fun `columns are found by name, so a reordered header still parses`() {
        val reordered = "#OpenVPN_ConfigData_Base64,IP,CountryShort,CountryLong,Ping,Score,LogType,Operator\n" +
            "$profileBase64,103.152.178.63,DE,Germany,42,900,1week,A volunteer\n"
        val parsed = policy.parseCsv(reordered, "Community mirror")
        assertEquals(1, parsed.size)
        val row = parsed.single()
        assertEquals("103.152.178.63", row.ip)
        assertEquals("Germany", row.country)
        assertEquals("DE", row.countryCode)
        assertEquals(42, row.ping)
        assertEquals(900L, row.score)
        assertEquals("1week", row.logType)
        assertEquals("A volunteer", row.operator)
        assertEquals(
            "the profile came from the column the header named",
            profileBase64,
            row.ovpnBase64
        )
    }

    @Test fun `a header that names nothing usable falls back to the documented order`() {
        val parsed = policy.parseCsv("#nonsense,columns\n" + dataRow() + "\n", "VPN Gate")
        assertEquals("the fixed order is the documented VPN Gate order", 1, parsed.size)
        assertEquals("219.100.37.186", parsed.single().ip)
        assertEquals(profileBase64, parsed.single().ovpnBase64)
    }

    @Test fun `a quoted message with a comma cannot shift the profile column`() {
        // This is the row shape the live feed already publishes: free text, from a volunteer,
        // inside the row. A naive split moves every later column and the base64 lands elsewhere.
        val line = "public-vpn-2i6,103.152.178.63,1084616,20,30248942,Japan,JP,135,347587126,5555927," +
            "539428304580960,2weeks,DNC,\"We recommend connecting using \"\"vpngate.dnc.ne.jp\"\", port 995\"," +
            profileBase64
        val parsed = policy.parseCsv(header + line + "\n", "VPN Gate")
        assertEquals(1, parsed.size)
        val row = parsed.single()
        assertEquals("DNC", row.operator)
        assertEquals(
            "the quoted cell keeps its comma and its inner quotes",
            "We recommend connecting using \"vpngate.dnc.ne.jp\", port 995",
            row.message
        )
        assertEquals(
            "the profile is still in the profile column",
            profileBase64,
            row.ovpnBase64
        )
        assertEquals("quoted parsing keeps the row at fifteen cells", 15, policy.splitCsvLine(line).size)
        assertTrue(
            "a plain comma split of the same row would not",
            line.split(",").size > 15
        )
    }

    @Test fun `rows that cannot be used are skipped, not half-parsed`() {
        val csv = header +
            dataRow() + "\n" +
            dataRow(ip = "5.6.7.8", config = "") + "\n" +
            dataRow(ip = "", host = "public-vpn-9") + "\n" +
            dataRow(ip = "9.9.9.9", score = "not-a-number", ping = "not-a-number") + "\n" +
            "\n" +
            "# a comment line in the middle\n" +
            "*another marker\n"
        val parsed = policy.parseCsv(csv, "VPN Gate")
        assertEquals(
            "the blank profile, the blank address and the blank line are gone",
            2,
            parsed.size
        )
        assertEquals("219.100.37.186", parsed[0].ip)
        assertEquals(
            "a row whose numbers are not numbers is still a server",
            "9.9.9.9",
            parsed[1].ip
        )
        assertEquals(0L, parsed[1].score)
        assertEquals(0, parsed[1].ping)
    }

    @Test fun `one list is merged from every source without losing who said what`() {
        val gate = PhormiVpnSourcePolicy.Outcome(
            policy.sources[0],
            listOf(server(ip = "1.1.1.1", score = 500L, ping = 30), server(ip = "2.2.2.2", score = 900L, ping = 90)),
            null
        )
        val mirror = PhormiVpnSourcePolicy.Outcome(
            policy.sources[1],
            listOf(server(ip = "1.1.1.1", score = 500L, ping = 30, source = "Community mirror"), server(ip = "3.3.3.3", score = 10L, ping = 5)),
            null
        )
        val merged = policy.merge(listOf(gate, mirror))
        assertEquals("a shared address is one row", 3, merged.size)
        assertEquals(
            "the operator's score orders the list",
            listOf("2.2.2.2", "1.1.1.1", "3.3.3.3"),
            merged.map { it.ip }
        )
        assertEquals(
            "the row found twice names both feeds",
            listOf("VPN Gate", "Community mirror"),
            merged.first { it.ip == "1.1.1.1" }.sources
        )
        assertEquals(
            "the first feed to publish an address keeps its metadata",
            "Someone",
            merged.first { it.ip == "1.1.1.1" }.operator
        )
    }

    @Test fun `an equal score falls back to the operator ping, then to a stable order`() {
        val merged = policy.merge(
            listOf(
                PhormiVpnSourcePolicy.Outcome(
                    policy.sources[0],
                    listOf(server(ip = "9.9.9.9", score = 10L, ping = 90), server(ip = "8.8.8.8", score = 10L, ping = 5)),
                    null
                )
            )
        )
        assertEquals(listOf("8.8.8.8", "9.9.9.9"), merged.map { it.ip })
    }

    @Test fun `search covers everything the row knows`() {
        val row = server(ip = "219.100.37.186", country = "Japan", code = "JP", operator = "Daiyuu Nobori")
        assertTrue(policy.matches(row, "japan"))
        assertTrue(policy.matches(row, "JP"))
        assertTrue(policy.matches(row, "219.100"))
        assertTrue(policy.matches(row, "public-vpn"))
        assertTrue("who runs it is searchable too", policy.matches(row, "nobori"))
        assertTrue("so is the feed that published it", policy.matches(row, "vpn gate"))
        assertTrue("an empty search keeps everything", policy.matches(row, "   "))
        assertFalse(policy.matches(row, "germany"))
    }

    @Test fun `a profile is decoded however the feed wrapped it`() {
        assertEquals(profile, policy.decodeProfile(profileBase64))
        assertEquals(
            "the live feed wraps at 76 columns with CRLF",
            profile,
            policy.decodeProfile(wrappedBase64)
        )
        assertEquals(
            "padding is optional",
            profile,
            policy.decodeProfile(profileBase64.trimEnd('='))
        )
        assertNull("not base64 at all", policy.decodeProfile("this is not a profile!!!!"))
        assertNull("nothing to decode", policy.decodeProfile(""))
        assertNull("nothing supplied", policy.decodeProfile(null))
    }

    @Test fun `a decoded profile is checked before Phormi offers to use it`() {
        assertEquals(profile, policy.profileOrNull(profileBase64))
        assertEquals(profile, policy.profileOrNull(wrappedBase64))
        assertTrue(policy.isProfile(profile))

        // Base64-valid garbage: exactly what a shifted column produces.
        val garbage = Base64.getEncoder().encodeToString("hello,world\nnot a config".toByteArray())
        assertNotNull("it decodes", policy.decodeProfile(garbage))
        assertFalse("but it is not a profile", policy.isProfile(policy.decodeProfile(garbage)))
        assertNull("so it is not offered", policy.profileOrNull(garbage))

        assertFalse("a certificate block alone is not a profile", policy.isProfile("<ca>\nAAAA\n</ca>"))
        assertFalse(
            "a remote with no server is not a profile",
            policy.isProfile("dev tun\nproto tcp\nremote\n<ca>\nx\n</ca>")
        )
        assertFalse(
            "no certificate authority means nothing can be verified",
            policy.isProfile("dev tun\nproto tcp\nremote 1.2.3.4 443")
        )
        assertTrue(
            "an external ca file counts as well as an inline block",
            policy.isProfile("dev tun\nproto udp\nremote 1.2.3.4 1194\nca /sdcard/ca.crt")
        )
        assertFalse("nothing at all", policy.isProfile(null))
        assertFalse("comments are not directives", policy.isProfile("# remote 1.2.3.4 443\n; <ca>"))
    }

    @Test fun `the transport is summarised from the profile itself`() {
        assertEquals("tcp/443", policy.profileSummary(profile))
        assertEquals(
            "the client variant of a protocol name is the one worth showing",
            "udp/1194",
            policy.profileSummary("dev tun\nproto udp-client\nremote 1.2.3.4 1194\n<ca>\nx\n</ca>")
        )
        assertEquals("tcp", policy.profileSummary("dev tun\nproto tcp\n<ca>\nx\n</ca>"))
        assertEquals("port 443", policy.profileSummary("dev tun\nremote 1.2.3.4 443\n<ca>\nx\n</ca>"))
        assertNull("nothing declared", policy.profileSummary("dev tun\n<ca>\nx\n</ca>"))
        assertNull(policy.profileSummary(null))
    }

    @Test fun `the operator's log policy is stated, not smoothed over`() {
        assertEquals("keeps logs for 2 weeks", policy.logRetention("2weeks"))
        assertEquals("keeps logs for 1 week", policy.logRetention("1week"))
        assertEquals("keeps logs for 3 days", policy.logRetention("3days"))
        assertEquals("declares no logs", policy.logRetention("nolog"))
        assertEquals("declares no log retention", policy.logRetention("0weeks"))
        assertEquals("log policy not declared", policy.logRetention(""))
        assertEquals("log policy not declared", policy.logRetention(null))
        assertEquals(
            "an unrecognisable value is quoted back",
            "log policy: until the operator restarts",
            policy.logRetention("until the operator restarts")
        )
    }

    @Test fun `a row says whose numbers they are and who runs the exit`() {
        val row = server(ip = "219.100.37.186", ping = 17, operator = "Daiyuu Nobori", logType = "2weeks")
        assertEquals("Japan (JP) · 219.100.37.186", policy.title(row))
        val meta = policy.meta(row, "tcp/443")
        assertTrue("the transport leads", meta.startsWith("tcp/443"))
        assertTrue(
            "the ping is attributed, never presented as a local measurement",
            meta.contains("ping 17 ms as measured by the operator")
        )
        assertTrue("the feed is named", meta.contains("VPN Gate"))
        assertEquals(
            "no transport summary still leaves an honest line",
            "OpenVPN · ping 17 ms as measured by the operator · VPN Gate",
            policy.meta(row, null)
        )
        val both = policy.meta(row.copy(sources = listOf("VPN Gate", "Community mirror")), "tcp/443")
        assertTrue("a row published twice names both", both.contains("VPN Gate + Community mirror"))
        assertEquals(
            "Run by Daiyuu Nobori · keeps logs for 2 weeks",
            policy.privacy(row)
        )
        assertEquals(
            "an unnamed operator is still an unknown volunteer, not a blank",
            "Run by an unknown volunteer · keeps logs for 2 weeks",
            policy.privacy(row.copy(operator = ""))
        )
    }

    @Test fun `a failed source says why it failed`() {
        assertEquals("returned HTTP 403", policy.describeFailure(403, null))
        assertEquals("returned HTTP 500", policy.describeFailure(500, "Internal Server Error"))
        assertEquals("timed out", policy.describeFailure(null, "java.net.SocketTimeoutException: timeout"))
        assertEquals(
            "could not be resolved",
            policy.describeFailure(null, "Unable to resolve host \"www.vpngate.net\"")
        )
        assertEquals(
            "TLS failed",
            policy.describeFailure(null, "javax.net.ssl.SSLHandshakeException: handshake failed")
        )
        assertEquals(
            "refused the connection",
            policy.describeFailure(null, "connect failed: ECONNREFUSED")
        )
        assertEquals("was cancelled", policy.describeFailure(null, "Interrupted IOException"))
        assertEquals("unreachable", policy.describeFailure(null, "something nobody predicted"))
        assertEquals("unreachable", policy.describeFailure(null, null))
    }

    @Test fun `the report under the search box tells the truth about the list`() {
        val gate = PhormiVpnSourcePolicy.Outcome(policy.sources[0], listOf(server(ip = "1.1.1.1")), null)
        val mirror = PhormiVpnSourcePolicy.Outcome(policy.sources[1], emptyList(), "timed out")
        val report = policy.sourceReport(listOf(gate, mirror))
        assertEquals("VPN Gate: 1 · Community mirror: timed out", report)

        val allFailed = policy.sourceReport(
            listOf(
                PhormiVpnSourcePolicy.Outcome(policy.sources[0], emptyList(), "could not be resolved"),
                PhormiVpnSourcePolicy.Outcome(policy.sources[1], emptyList(), "returned HTTP 403")
            )
        )
        assertTrue(
            "each source is blamed separately",
            allFailed.contains("VPN Gate: could not be resolved") && allFailed.contains("Community mirror: returned HTTP 403")
        )

        assertEquals("Showing 99 of 99 · 12 countries", policy.listReport(99, 99, 12, null))
        assertEquals(
            "Showing 4 of 99 · 3 countries · list is 2 minutes old",
            policy.listReport(99, 4, 3, 120_000L)
        )
        assertTrue(
            "a fresh cache may be reused",
            policy.cacheIsFresh(policy.CACHE_TTL_MS - 1L)
        )
        assertFalse(
            "a stale one may not",
            policy.cacheIsFresh(policy.CACHE_TTL_MS)
        )
        assertFalse("no cache at all", policy.cacheIsFresh(null))
    }

    @Test fun `the cache survives a round trip including awkward cells`() {
        val awkward = server(ip = "4.4.4.4", operator = "A, volunteer\nwith a new line")
            .copy(message = "says \"hello\" | and pipes", sources = listOf("VPN Gate", "Community mirror"))
        val rows = listOf(server(ip = "1.1.1.1"), awkward)
        val streamed = StringBuilder()
        policy.writeCache(streamed, rows)
        assertEquals(policy.encodeCache(rows), streamed.toString())
        val decoded = policy.decodeCache(streamed.toString())
        assertEquals(2, decoded.size)
        assertEquals(rows[0].copy(), decoded[0])
        assertEquals("4.4.4.4", decoded[1].ip)
        assertEquals(
            "a separator inside a cell cannot break the row",
            listOf("VPN Gate", "Community mirror"),
            decoded[1].sources
        )
        assertTrue(
            "the profile still decodes after the round trip",
            policy.isProfile(policy.decodeProfile(decoded[1].ovpnBase64))
        )
        assertEquals(
            "the operator's words are kept, minus the characters the format needs",
            "A, volunteer with a new line",
            decoded[1].operator
        )
    }

    @Test fun `cache is read incrementally and is bounded`() {
        val rows = List(policy.MAX_ROWS) { server(ip = "1.1.1.${it % 255}") }
        val encoded = policy.encodeCache(rows)
        assertEquals(rows, policy.readCache(encoded.reader()))
        assertEquals(policy.MAX_ROWS, policy.decodeCache(encoded + encoded.substringAfter('\n')).size)
        val longRow = "phormi-vpn-cache-v1\n" + "x".repeat(256 * 1024 + 1)
        assertTrue(policy.readCache(longRow.reader()).isEmpty())
        val broken = object : java.io.Reader() {
            override fun read(chars: CharArray, offset: Int, length: Int): Int = throw java.io.IOException("failed")
            override fun close() = Unit
        }
        assertTrue(policy.readCache(broken).isEmpty())
    }

    @Test fun `a cache that is not ours is ignored`() {
        assertEquals(emptyList<PhormiVpnSourcePolicy.Server>(), policy.decodeCache(null))
        assertEquals(emptyList<PhormiVpnSourcePolicy.Server>(), policy.decodeCache(""))
        assertEquals(
            emptyList<PhormiVpnSourcePolicy.Server>(),
            policy.decodeCache("some-other-format\n1.1.1.1,Japan")
        )
        assertEquals(
            "a truncated row is dropped rather than half-read",
            emptyList<PhormiVpnSourcePolicy.Server>(),
            policy.decodeCache("phormi-vpn-cache-v1\nJapan\u0001JP\u0001host")
        )
    }

    @Test fun `what a feed cost is said, because the list is not free`() {
        assertEquals("0 B", policy.sizeWords(0L))
        assertEquals("512 B", policy.sizeWords(512L))
        assertEquals("2 kB", policy.sizeWords(1_536L))
        assertEquals("1.3 MB", policy.sizeWords(1_333_888L))
        assertEquals("a size cannot be negative", "0 B", policy.sizeWords(-40L))

        val costed = policy.sourceReport(
            listOf(PhormiVpnSourcePolicy.Outcome(policy.sources[0], listOf(server(ip = "1.1.1.1")), null, 1_333_888L))
        )
        assertEquals("VPN Gate: 1 (1.3 MB read)", costed)
        assertEquals(
            "a source that failed reports no cost",
            "Community mirror: timed out",
            policy.sourceReport(listOf(PhormiVpnSourcePolicy.Outcome(policy.sources[1], emptyList(), "timed out")))
        )
    }

    @Test fun `the declared sources are HTTPS and are the ones fetched`() {
        assertEquals(2, policy.sources.size)
        for (source in policy.sources) {
            assertTrue(
                "${source.label} must be fetched over HTTPS",
                source.url.startsWith("https://")
            )
        }
        assertEquals("VPN Gate", policy.sources[0].label)
        assertEquals("Community mirror", policy.sources[1].label)
    }
}
