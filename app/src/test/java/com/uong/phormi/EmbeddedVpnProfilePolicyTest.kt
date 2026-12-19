package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class EmbeddedVpnProfilePolicyTest {
    @Test fun allowsInlineVpnGateProfiles() {
        assertNull(EmbeddedVpnProfilePolicy.rejection("dev tun\nremote 1.2.3.4 443\n<ca>\nCERT\n</ca>\n<key>\nKEY\n</key>"))
        assertNull(EmbeddedVpnProfilePolicy.rejection("tls-auth [inline] 1\n<tls-auth>\nKEY\n</tls-auth>"))
    }
    @Test fun rejectsScriptsAndLocalFiles() {
        listOf("up /tmp/a", "--plugin /tmp/x", "SCRIPT-SECURITY 2", "config another.conf", "ca /data/secret", "tls-auth /data/key 1", "tls-export-cert /data/local/tmp", "route-up /tmp/script", "route-nopull")
            .forEach { assertNotNull(it, EmbeddedVpnProfilePolicy.rejection(it)) }
    }
    @Test fun acceptsDirectivesSeenInPublicVpnGateProfiles() {
        val config = """client
            |dev tun
            |proto tcp
            |remote vpn.example 443
            |cipher AES-128-CBC
            |data-ciphers AES-128-CBC
            |auth SHA1
            |resolv-retry infinite
            |nobind
            |persist-key
            |persist-tun
            |verb 3
            |<ca>
            |CERT
            |</ca>
            |<cert>
            |CERT
            |</cert>
            |<key>
            |KEY
            |</key>
        """.trimMargin()
        assertNull(EmbeddedVpnProfilePolicy.rejection(config))
    }
    @Test fun inlineBodiesCannotInjectDirectivesAndMustBeClosed() {
        assertNull(EmbeddedVpnProfilePolicy.rejection("<ca>\nup not-a-directive\n</ca>"))
        assertNotNull(EmbeddedVpnProfilePolicy.rejection("<ca>\nabc"))
        assertNotNull(EmbeddedVpnProfilePolicy.rejection("</ca>"))
        assertNotNull(EmbeddedVpnProfilePolicy.rejection("<ca>\nabc\n</CA>"))
        assertNotNull(EmbeddedVpnProfilePolicy.rejection("<connection>\nup /tmp/script\n</connection>"))
        assertNotNull(EmbeddedVpnProfilePolicy.rejection("<unknown>\nanything\n</unknown>"))
        assertNotNull(EmbeddedVpnProfilePolicy.rejection("\"up\" /tmp/script"))
        assertNotNull(EmbeddedVpnProfilePolicy.rejection("\uFEFFup /tmp/script"))
    }
}
