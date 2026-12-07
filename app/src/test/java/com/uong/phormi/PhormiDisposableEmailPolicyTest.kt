package com.uong.phormi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * The disposable-email policy, against the shapes the services really send.
 *
 * Every payload here was taken from published clients of the API rather than from its prose
 * documentation, which disagrees with the implementation in at least one place. The point of the
 * suite is the failures that are invisible in a screenshot: a sender that arrives as an object and
 * is read as a string, a body under a key nobody looks for, a collection wrapped in JSON-LD. Each
 * of those produces a screen that says "no messages" or shows a blank sender while every request
 * succeeded - which is exactly how the previous build downloaded a verification code and then
 * displayed nothing.
 */
class PhormiDisposableEmailPolicyTest {

    private val policy = PhormiDisposableEmailPolicy

    // --- the real payloads ------------------------------------------------------------------------

    /** `GET /domains`, as Mail.tm answers it: JSON-LD, with retired and private domains mixed in. */
    private val domainsPayload = """
        {
          "@context": "/contexts/Domain",
          "@id": "/domains",
          "@type": "hydra:Collection",
          "hydra:totalItems": 4,
          "hydra:member": [
            {"id":"/domains/1","domain":"indigo.com","isActive":true,"isPrivate":false,
             "createdAt":"2026-01-02T10:00:00+00:00","updatedAt":"2026-01-02T10:00:00+00:00"},
            {"id":"/domains/2","domain":"punkproof.com","isActive":true,"isPrivate":false,
             "createdAt":"2026-01-02T10:00:00+00:00","updatedAt":"2026-01-02T10:00:00+00:00"},
            {"id":"/domains/3","domain":"retired.com","isActive":false,"isPrivate":false,
             "createdAt":"2026-01-02T10:00:00+00:00","updatedAt":"2026-01-02T10:00:00+00:00"},
            {"id":"/domains/4","domain":"staff-only.com","isActive":true,"isPrivate":true,
             "createdAt":"2026-01-02T10:00:00+00:00","updatedAt":"2026-01-02T10:00:00+00:00"}
          ]
        }
    """.trimIndent()

    /** `GET /messages?page=1`: summaries only, sender as an object, no body anywhere. */
    private val messagesPayload = """
        {
          "@type": "hydra:Collection",
          "hydra:totalItems": 2,
          "hydra:view": {"@id":"/messages?page=1","hydra:first":"/messages?page=1","hydra:last":"/messages?page=1"},
          "hydra:member": [
            {"id":"msg-1","accountId":"acc-1","msgid":"<a@mail>","seen":false,
             "from":{"address":"noreply@github.com","name":"GitHub"},
             "to":[{"address":"phormiabc@indigo.com","name":""}],
             "subject":"Verify your email address","intro":"Thanks for signing up…",
             "isDeleted":false,"hasAttachments":false,"size":4210,
             "downloadUrl":"/messages/msg-1/download",
             "createdAt":"2026-06-04T08:01:00+00:00","updatedAt":"2026-06-04T08:01:00+00:00"},
            {"id":"msg-2","msgid":"<b@mail>","seen":true,
             "from":{"address":"hello@shop.example","name":""},
             "to":[{"address":"phormiabc@indigo.com","name":""}],
             "subject":"Your order #9931 confirmation","intro":"We received your order",
             "hasAttachments":true,"size":900,
             "createdAt":"2026-06-03T07:00:00+00:00","updatedAt":"2026-06-03T07:00:00+00:00"}
          ]
        }
    """.trimIndent()

    /** `GET /messages/{id}`: the body, with `html` as an array of fragments. */
    private val detailPayload = """
        {
          "id":"msg-1","msgid":"<a@mail>",
          "from":{"address":"noreply@github.com","name":"GitHub"},
          "to":[{"address":"phormiabc@indigo.com","name":""}],
          "subject":"Verify your email address",
          "text":"Thanks for signing up.\n\nYour verification code is 483920.\n\nIt expires in 10 minutes.",
          "html":["<html><body><p>Thanks for signing up.</p><p>Your verification code is <b>483920</b>.</p></body></html>"],
          "seen":false,"isDeleted":false,"retention":true,"retentionDate":"2026-06-11T08:01:00+00:00",
          "hasAttachments":true,
          "attachments":[{"id":"att-1","filename":"receipt.pdf","contentType":"application/pdf",
                          "disposition":"attachment","transferEncoding":"base64","related":false,"size":20480}],
          "size":4210,"createdAt":"2026-06-04T08:01:00+00:00","updatedAt":"2026-06-04T08:01:00+00:00"
        }
    """.trimIndent()

    /** What the self-hosted MailTub server sends instead: an `emails` envelope and different keys. */
    private val mailTubPayload = """
        {"emails":[{"id":"e1","from":"noreply@example.com","to":"phormi-x@mail.local",
                     "subject":"Confirm","bodyText":"Your code is 771204.","bodyHtml":"<p>771204</p>",
                     "isRead":false,"receivedAt":"2026-06-04T08:01:00Z","size":310}],
         "total":1,"limit":50,"offset":0}
    """.trimIndent()

    // --- collections ------------------------------------------------------------------------------

    @Test fun `a JSON-LD collection is unwrapped, because that is what the service sends`() {
        val members = policy.members(domainsPayload)
        assertEquals("the hydra:member array is the collection", 4, members.length())
    }

    @Test fun `a bare array is accepted too, because not every client agrees on the envelope`() {
        val bare = """[{"domain":"a.com"},{"domain":"b.com"}]"""
        assertEquals("a top-level array is still a collection", 2, policy.members(bare).length())
    }

    @Test fun `the self-hosted server's own envelope key is honoured`() {
        val members = policy.members(mailTubPayload)
        assertEquals("the emails key holds the collection", 1, members.length())
    }

    @Test fun `a collection that is not there yields nothing rather than a crash`() {
        assertEquals("an unrelated object has no members", 0, policy.members("""{"status":"ok"}""").length())
        assertEquals("garbage has no members", 0, policy.members("not json at all").length())
        assertEquals("an empty body has no members", 0, policy.members("").length())
        assertEquals("an explicit null member list has no members", 0, policy.members("""{"hydra:member":null}""").length())
    }

    @Test fun `the published total is reported, and the returned count is the fallback`() {
        assertEquals("hydra:totalItems is the service's own count", 2, policy.totalItems(messagesPayload, 99))
        assertEquals("without a total, the count actually returned is used", 99, policy.totalItems("""{"a":1}""", 99))
    }

    @Test fun `a next page link is surfaced when the service offers one`() {
        val paged = """{"hydra:view":{"hydra:next":"/messages?page=2"}}"""
        assertEquals("the next page is readable", "/messages?page=2", policy.nextPage(paged))
        assertNull("no view means no next page", policy.nextPage(messagesPayload.replace("\"hydra:first\":\"/messages?page=1\",", "")))
    }

    // --- domains and addresses ---------------------------------------------------------------------

    @Test fun `retired and private domains are filtered out before an address is invented`() {
        val usable = policy.usableDomains(domainsPayload)
        assertEquals("only signup-able domains survive", listOf("indigo.com", "punkproof.com"), usable)
        assertFalse("a retired domain must not be offered", usable.contains("retired.com"))
        assertFalse("a private domain must not be offered", usable.contains("staff-only.com"))
    }

    @Test fun `a service with no usable domain is a report, not a guess`() {
        val none = """{"hydra:member":[{"domain":"retired.com","isActive":false,"isPrivate":false}]}"""
        assertTrue("no domain is usable", policy.usableDomains(none).isEmpty())
        assertNull("no address can be invented", policy.addressFor("phormi1", emptyList(), 0))
    }

    @Test fun `an address is built from a usable domain and stays inside it`() {
        val usable = listOf("indigo.com", "punkproof.com")
        assertEquals("the pick selects a domain deterministically", "phormiab@indigo.com", policy.addressFor("phormiab", usable, 0))
        assertEquals("the next pick rotates", "phormiab@punkproof.com", policy.addressFor("phormiab", usable, 1))
        assertEquals("a negative pick still lands on a real domain", "phormiab@punkproof.com", policy.addressFor("phormiab", usable, -1))
        assertEquals("an out-of-range pick wraps", "phormiab@indigo.com", policy.addressFor("phormiab", usable, 2))
    }

    @Test fun `a generated local part and password satisfy the service's rules`() {
        val random = Random(20260604)
        val local = policy.newLocalPart(random)
        assertTrue("the local part is prefixed so it is recognisable as Phormi's", local.startsWith("phormi"))
        assertTrue("the local part is long enough to be unguessable", local.length >= 12)
        assertTrue(
            "the local part uses only characters every mail server accepts",
            local.matches(Regex("[a-z0-9]+"))
        )
        val password = policy.newPassword(random)
        assertTrue("the password is long enough to protect the code inside", password.length >= 16)
        assertFalse("the password is not blank", password.isBlank())
        val seen = (1..40).map { policy.newPassword(Random(it)) }.toSet()
        assertTrue("passwords are not repeating", seen.size > 35)
    }

    // --- accounts ----------------------------------------------------------------------------------

    @Test fun `an account response is read into something the screen can act on`() {
        val raw = """{"id":"acc-1","address":"phormiabc@indigo.com","quota":40,"used":2,
                      "isDisabled":false,"isDeleted":false,
                      "createdAt":"2026-06-04T08:00:00+00:00","updatedAt":"2026-06-04T08:00:00+00:00"}"""
        val account = policy.account(raw)
        assertNotNull("a created account is parsed", account)
        assertEquals("the address the service issued is the one used", "phormiabc@indigo.com", account!!.address)
        assertEquals("the id is needed to delete it later", "acc-1", account.id)
        assertEquals("the quota is the service's, not Phormi's", 40, account.quota)
        assertEquals("the used count is the service's", 2, account.used)
        assertFalse("a fresh account is not disabled", account.disabled)
    }

    @Test fun `an account response with no address is refused rather than half-built`() {
        assertNull("no address means no account", policy.account("""{"id":"x"}"""))
        assertNull("garbage means no account", policy.account("nope"))
    }

    @Test fun `a token is read out of the token response`() {
        assertEquals("the bearer token is available", "jwt-value", policy.token("""{"id":"acc","token":"jwt-value"}"""))
        assertNull("an empty token is not a token", policy.token("""{"token":""}"""))
        assertNull("a token response with no token is not one", policy.token("""{"id":"acc"}"""))
    }

    @Test fun `the quota is reported in the service's own numbers, or not at all`() {
        val account = policy.account("""{"address":"a@b.c","quota":40,"used":3}""")!!
        assertEquals("both numbers are the service's", "3 of 40 messages used", policy.quotaWords(account))
        val empty = policy.account("""{"address":"a@b.c","quota":40,"used":0}""")!!
        assertEquals("zero used is said plainly", "no messages of 40 used", policy.quotaWords(empty))
        val unknown = policy.account("""{"address":"a@b.c"}""")!!
        assertEquals("an unreported quota is not invented", "", policy.quotaWords(unknown))
    }

    // --- messages: the fields that were being dropped -----------------------------------------------

    @Test fun `a sender that arrives as an object is read, not blanked`() {
        val summaries = policy.summaries(messagesPayload)
        assertEquals("both messages are parsed", 2, summaries.size)
        // optString("from") on an object returns its raw JSON text, which is what the previous
        // build would have printed here.
        assertEquals("the sender's address survives an object payload", "noreply@github.com", summaries[0].fromAddress)
        assertEquals("the sender's name survives too", "GitHub", summaries[0].fromName)
        assertEquals("a named sender is printed with its address", "GitHub <noreply@github.com>", summaries[0].sender)
    }

    @Test fun `a sender with no name is still an address, and never a blank line`() {
        val summaries = policy.summaries(messagesPayload)
        assertEquals("a nameless sender falls back to the address", "hello@shop.example", summaries[1].sender)
    }

    @Test fun `a sender that arrives as a plain string is read as well`() {
        val summaries = policy.summaries(mailTubPayload)
        assertEquals("the self-hosted server's string sender is honoured", "noreply@example.com", summaries[0].sender)
    }

    @Test fun `a sender that is missing entirely is said to be missing`() {
        val summaries = policy.summaries("""{"hydra:member":[{"id":"m","subject":"hi"}]}""")
        assertEquals("an absent sender is labelled, not silently empty", policy.UNKNOWN_SENDER, summaries[0].sender)
    }

    @Test fun `an explicit JSON null sender does not reach the screen as the word null`() {
        val summaries = policy.summaries("""{"hydra:member":[{"id":"m","subject":"hi","from":null}]}""")
        assertEquals("a null sender is labelled like an absent one", policy.UNKNOWN_SENDER, summaries[0].sender)
        assertFalse("the literal text null is never displayed", summaries[0].sender.contains("null"))
    }

    @Test fun `recipients are read out of an array of objects`() {
        val summaries = policy.summaries(messagesPayload)
        assertEquals("the recipient list is unwrapped", listOf("phormiabc@indigo.com"), summaries[0].to)
    }

    @Test fun `the list carries an intro and no body, and that is what is reported`() {
        val summaries = policy.summaries(messagesPayload)
        assertEquals("the intro is the only preview the list gives", "Thanks for signing up…", summaries[0].intro)
        assertTrue("the intro counts as something to show", summaries[0].hasBody)
        assertFalse("an unread flag is read correctly", summaries[0].seen)
        assertTrue("a read flag is read correctly", summaries[1].seen)
        assertEquals("the size is the service's", 4210L, summaries[0].size)
        assertEquals("the timestamp key is the service's", "2026-06-04T08:01:00+00:00", summaries[0].createdAt)
    }

    @Test fun `a message with no id is skipped rather than stored as an empty row`() {
        val summaries = policy.summaries("""{"hydra:member":[{"subject":"no id"},{"id":"m2","subject":"ok"}]}""")
        assertEquals("only the addressable message is kept", 1, summaries.size)
        assertEquals("the kept one is the one with an id", "m2", summaries[0].id)
    }

    @Test fun `the self-hosted server's different timestamp key is honoured`() {
        val summaries = policy.summaries(mailTubPayload)
        assertEquals("receivedAt is read where createdAt does not exist", "2026-06-04T08:01:00Z", summaries[0].createdAt)
    }

    // --- bodies ------------------------------------------------------------------------------------

    @Test fun `the body is read from the key the service actually uses`() {
        val body = policy.body(detailPayload)
        assertTrue("the plain text body is found", body.text.contains("483920"))
        // The previous build looked for "text" then "body" on the *list*, where neither exists.
        assertTrue("the code is in the display text", body.display.contains("483920"))
    }

    @Test fun `an HTML body that arrives as an array is joined, not dropped`() {
        val body = policy.body(detailPayload)
        assertEquals("the array of fragments is read", 1, body.htmlParts.size)
        assertTrue("the fragment carries the code", body.htmlParts[0].contains("483920"))
    }

    @Test fun `an HTML body that arrives as a single string is read too`() {
        val body = policy.body("""{"id":"m","html":"<p>code 123456</p>"}""")
        assertEquals("a string html is wrapped into one part", 1, body.htmlParts.size)
        assertTrue("the string body is available", body.display.contains("123456"))
    }

    @Test fun `a message with only markup still shows readable text`() {
        val body = policy.body(
            """{"id":"m","html":["<html><body><p>Your code is <b>204816</b>.</p>",
               "<p>It expires soon.</p></body></html>"]}"""
        )
        assertEquals("no plain text was sent", "", body.text)
        assertTrue("the markup was reduced to text", body.display.contains("204816"))
        assertTrue("the second fragment is kept", body.display.contains("expires soon"))
        assertFalse("no tags survive", body.display.contains("<b>"))
    }

    @Test fun `attachments are listed with their names, and never silently ignored`() {
        val body = policy.body(detailPayload)
        assertEquals("one attachment is reported", 1, body.attachments.size)
        assertEquals("the filename is readable", "receipt.pdf", body.attachments[0].filename)
        assertEquals("the type is readable", "application/pdf", body.attachments[0].contentType)
        assertEquals("the size is the service's", 20480L, body.attachments[0].size)
    }

    @Test fun `an empty message is called empty rather than rendered as blank space`() {
        val body = policy.body("""{"id":"m"}""")
        assertTrue("nothing to show is reported as nothing", body.isEmpty)
        assertEquals("the display is empty", "", body.display)
    }

    @Test fun `an over-long body is truncated instead of freezing the screen`() {
        val long = "x".repeat(policy.MAX_BODY_CHARS * 3)
        val body = policy.body("""{"id":"m","text":"$long"}""")
        assertTrue("the display is capped", body.display.length <= policy.MAX_BODY_CHARS)
    }

    @Test fun `markup reduction removes scripts and styles rather than printing them`() {
        val stripped = policy.stripHtml("<style>a{}</style><script>alert(1)</script><p>Safe &amp; sound</p>")
        assertFalse("no script text is printed", stripped.contains("alert"))
        assertFalse("no style text is printed", stripped.contains("a{}"))
        assertTrue("the real text survives", stripped.contains("Safe & sound"))
    }

    // --- the code, which is the whole reason the screen exists ----------------------------------------

    @Test fun `a labelled verification code is found`() {
        val body = policy.body(detailPayload)
        assertEquals("the code is offered first", "483920", policy.verificationCode(body.display))
    }

    @Test fun `the self-hosted body's code is found by the same reader`() {
        assertEquals("one reader serves both services", "771204", policy.verificationCode("Your code is 771204."))
    }

    @Test fun `a bare six-digit line is offered when nothing was labelled`() {
        assertEquals("a lone code line is a reasonable guess", "319455", policy.verificationCode("319455"))
    }

    @Test fun `numbers that are not codes are not offered as one`() {
        assertNull("an order number is not a code", policy.verificationCode("Your order #9931 confirmation"))
        assertNull("an invoice total is not a code", policy.verificationCode("Invoice total 482913 due soon"))
        assertNull("a phone number is not a code", policy.verificationCode("Call us on 0800 483920 anytime"))
        assertNull("a year is not a code", policy.verificationCode("Copyright 2026"))
        assertNull("prose with no digits has no code", policy.verificationCode("Thanks for signing up today"))
        assertNull("an empty body has no code", policy.verificationCode(""))
    }

    @Test fun `a code inside a link is still found, but the link is not mistaken for one`() {
        val text = "Confirm at https://example.com/v?t=993812 or use code 582013."
        assertEquals("the labelled code wins over digits inside a URL", "582013", policy.verificationCode(text))
    }

    @Test fun `a longer digit run is not chopped into a plausible-looking code`() {
        assertNull("a 12-digit number is not a code", policy.verificationCode("Reference 123456789012 here"))
    }

    @Test fun `four and eight digit codes are accepted, because services differ`() {
        assertEquals("a four digit pin is a code", "8392", policy.verificationCode("Your PIN is 8392"))
        assertEquals("an eight digit code is a code", "83920471", policy.verificationCode("Verification code: 83920471"))
    }

    // --- failures -----------------------------------------------------------------------------------

    @Test fun `each refusal is classified, because each needs a different next move`() {
        val expired = policy.failure(401, """{"detail":"expired"}""", "Mail.tm", "a@b.c")
        assertTrue("an expired session says so", expired is PhormiDisposableEmailPolicy.Failure.SessionExpired)
        assertTrue("an expired session is fixed by re-authenticating", expired.reauthenticate)
        assertFalse("an expired session is not the mailbox being gone", expired.mailboxGone)

        val gone = policy.failure(404, null, "Mail.tm", "a@b.c")
        assertTrue("a 404 on a known address means the mailbox is gone", gone is PhormiDisposableEmailPolicy.Failure.MailboxGone)
        assertTrue("a gone mailbox must be reported as gone", gone.mailboxGone)

        val taken = policy.failure(422, """{"hydra:description":"address already used"}""", "Mail.tm", "a@b.c")
        assertTrue("a rejected address is worth another guess", taken is PhormiDisposableEmailPolicy.Failure.AddressTaken)
        assertTrue("a taken address asks for a new one", taken.retryWithNewAddress)

        val limited = policy.failure(429, null, "Mail.tm")
        assertTrue("a rate limit is its own case", limited is PhormiDisposableEmailPolicy.Failure.RateLimited)
        assertTrue("a rate limit means wait", limited.retryLater)

        val down = policy.failure(503, null, "Mail.tm")
        assertTrue("a server error is its own case", down is PhormiDisposableEmailPolicy.Failure.ServerError)
        assertTrue("a server error means try the other service", down.tryNextProvider)

        val offline = policy.failure(0, null, "Mail.gw")
        assertTrue("no reply at all is unreachable", offline is PhormiDisposableEmailPolicy.Failure.Unreachable)
        assertTrue("unreachable means try the other service", offline.tryNextProvider)
    }

    @Test fun `the service's own explanation reaches the user instead of a bare status code`() {
        val failure = policy.failure(422, """{"hydra:description":"address already used"}""", "Mail.tm", "a@b.c")
        assertEquals("the refusal names the address", "Mail.tm already has a@b.c; a different one will be tried", failure.message)

        val violations = """{"violations":[{"propertyPath":"address","message":"too short"}]}"""
        assertEquals(
            "a violations array is read for its message",
            "too short",
            policy.errorDetail(violations)
        )
        assertEquals("a plain detail field is used", "rate limited", policy.errorDetail("""{"detail":"rate limited"}"""))
        assertEquals("non-JSON text is still shown", "Bad Gateway", policy.errorDetail("Bad Gateway"))
        assertEquals("an empty body produces no invented explanation", "", policy.errorDetail(""))
        assertEquals("a null body produces no invented explanation", "", policy.errorDetail(null))
    }

    @Test fun `a failure message always names the service that produced it`() {
        val failures = listOf(
            policy.failure(0, null, "Mail.tm"),
            policy.failure(503, null, "Mail.gw"),
            policy.failure(429, null, "Mail.tm")
        )
        assertTrue("every message says who refused", failures.all { it.message.contains("Mail.") })
        assertFalse("no message is a bare status code", failures.any { it.message.matches(Regex("HTTP \\d+")) })
    }

    @Test fun `providers are tried in order and the ones that failed are skipped`() {
        val providers = policy.providers("")
        assertEquals("both public services are offered", 2, providers.size)
        assertEquals("Mail.tm is tried first", "mail.tm", providers[0].id)
        assertEquals("Mail.gw is the fallback", "mail.gw", providers[1].id)
        assertTrue("both public providers are HTTPS", providers.all { it.apiBase.startsWith("https://") })
        assertTrue("neither public provider needs the user to run anything", providers.none { it.selfHosted })

        assertEquals("after Mail.tm fails, Mail.gw is next", "mail.gw", policy.nextProvider(listOf("mail.tm"), "")?.id)
        assertNull("once every provider has failed there is nothing left", policy.nextProvider(listOf("mail.tm", "mail.gw"), ""))
    }

    @Test fun `a saved self-hosted server joins the list, and only then`() {
        assertEquals("with no server saved, only the public ones are offered", 2, policy.providers("").size)
        val withServer = policy.providers("https://mail.example.com/")
        assertEquals("a configured server is offered too", 3, withServer.size)
        assertTrue("the configured one is marked self-hosted", withServer.last().selfHosted)
        assertEquals("a trailing slash is trimmed", "https://mail.example.com", withServer.last().apiBase)
    }

    // --- the server URL: a credential must not go somewhere it can be read ---------------------------

    @Test fun `only HTTPS or a local address may carry a mailbox password`() {
        assertTrue("HTTPS is fine", policy.isAcceptableServer("https://mail.example.com"))
        assertTrue("loopback is fine", policy.isAcceptableServer("http://localhost:8080"))
        assertTrue("127.0.0.1 is fine", policy.isAcceptableServer("http://127.0.0.1:8080"))
        assertTrue("a .local name is fine", policy.isAcceptableServer("http://mail.local"))
        assertTrue("a private LAN range is fine", policy.isAcceptableServer("http://192.168.1.20:8080"))
        assertTrue("the 10.x range is fine", policy.isAcceptableServer("http://10.0.0.5"))
        assertTrue("the 172.16-31 range is fine", policy.isAcceptableServer("http://172.20.0.9"))
        assertFalse("a public plain-HTTP host would leak the password", policy.isAcceptableServer("http://mail.example.com"))
        assertFalse("172.32 is not private", policy.isAcceptableServer("http://172.32.0.9"))
        assertFalse("a non-URL is not acceptable", policy.isAcceptableServer("mail.example.com"))
        assertFalse("blank is not acceptable", policy.isAcceptableServer("   "))
    }

    @Test fun `a refused server says why, in words the user can act on`() {
        val problem = policy.serverProblem("http://mail.example.com")
        assertNotNull("a public http server is refused", problem)
        assertTrue("the reason mentions the password", problem!!.contains("password"))
        assertTrue("the fix is stated", problem.contains("https://"))
        assertNull("a good server has no problem to report", policy.serverProblem("https://mail.example.com"))
        assertNotNull("a blank server is explained", policy.serverProblem(""))
        assertTrue(
            "a blank server points at the thing that needs no setup",
            policy.serverProblem("")!!.contains("Mail.tm")
        )
    }

    // --- wording ------------------------------------------------------------------------------------

    @Test fun `sizes are said in words a person can compare`() {
        assertEquals("zero is zero", "0 B", policy.sizeWords(0))
        assertEquals("bytes stay bytes", "512 B", policy.sizeWords(512))
        assertEquals("kilobytes are one decimal", "1.5 KB", policy.sizeWords(1536))
        assertEquals("megabytes are one decimal", "1.3 MB", policy.sizeWords(1_363_148))
    }

    @Test fun `ages are rounded, so a wait never reads as zero`() {
        // The VPN screen shipped this bug: integer division made 90 seconds read as "0 seconds".
        assertEquals("a moment ago is a moment", "just now", policy.ageWords(0))
        assertEquals("the first few seconds are not counted out loud", "just now", policy.ageWords(1_000))
        assertEquals("five seconds is counted", "5 seconds", policy.ageWords(5_000))
        // Rounding, not truncation: the VPN screen shipped this as integer division, which made a
        // 90-second timeout read as "0 seconds". Above the floor, a fraction still rounds up.
        assertEquals("6.6 seconds rounds up to 7", "7 seconds", policy.ageWords(6_600))
        assertEquals("5.4 seconds rounds down to 5", "5 seconds", policy.ageWords(5_400))
        assertEquals("a minute and a half stays in seconds", "90 seconds", policy.ageWords(90_000))
        assertEquals("two minutes becomes minutes", "2 minutes", policy.ageWords(120_000))
        assertEquals("an hour and a half rounds", "2 hours", policy.ageWords(5_400_000))
        assertEquals("a day and a half rounds", "2 days", policy.ageWords(129_600_000))
        assertEquals("a negative age is not nonsense", "just now", policy.ageWords(-5_000))
    }

    @Test fun `an ISO timestamp becomes an age, and a bad one becomes nothing`() {
        val now = 1_800_000_000_000L
        val recent = java.time.Instant.ofEpochMilli(now - 60_000).toString()
        assertEquals("a real timestamp is aged, and a minute stays in seconds", "60 seconds", policy.ageOf(recent, now))
        assertEquals(
            "two minutes and a half is rounded to minutes",
            "3 minutes",
            policy.ageOf(java.time.Instant.ofEpochMilli(now - 150_000).toString(), now)
        )
        assertEquals("an absent timestamp says nothing", "", policy.ageOf("", now))
        assertEquals("an unparseable timestamp says nothing rather than guessing", "", policy.ageOf("yesterday", now))
        assertEquals("a Z-suffixed timestamp is parsed", "60 seconds", policy.ageOf(recent.replace("+00:00", "Z"), now))
    }

    @Test fun `the inbox line counts what was returned and says who it came from`() {
        val summaries = policy.summaries(messagesPayload)
        assertEquals(
            "two messages, one unread, one service",
            "2 messages, 1 unread from Mail.tm.",
            policy.inboxLine(summaries, "Mail.tm")
        )
        assertEquals(
            "an empty inbox is a sentence, not a blank",
            "Nothing has arrived at this Mail.gw inbox yet.",
            policy.inboxLine(emptyList(), "Mail.gw")
        )
        assertEquals(
            "one message is singular",
            "1 message from Mail.tm.",
            policy.inboxLine(summaries.take(1).map { it.copy(seen = true) }, "Mail.tm")
        )
    }

    @Test fun `the mailbox line never claims a connection it cannot verify`() {
        val now = 1_800_000_000_000L
        val line = policy.mailboxLine("a@indigo.com", "Mail.tm", "", now, false)
        assertEquals("the address and the service are both named", "a@indigo.com on Mail.tm.", line)
        assertFalse("nothing here is called connected", line.contains("connected", ignoreCase = true))
        assertFalse("nothing here is called active", line.contains("active", ignoreCase = true))
        val aged = policy.mailboxLine("a@indigo.com", "Mail.tm", java.time.Instant.ofEpochMilli(now - 300_000).toString(), now, false)
        assertTrue("an age is given when the service supplied one", aged.contains("created 5 minutes ago"))
        assertTrue("a deleted mailbox is said to be deleted", policy.mailboxLine("a@b.c", "Mail.tm", "", now, true).contains("deleted"))
    }

    @Test fun `a mailbox left sitting is called stale rather than trusted`() {
        val now = 1_800_000_000_000L
        assertFalse("a fresh mailbox is not stale", policy.isStale(now - 60_000, now))
        assertTrue("an hour-old mailbox is stale", policy.isStale(now - policy.STALE_AFTER_MS - 1, now))
        assertFalse("a mailbox with no creation time is not called stale", policy.isStale(0, now))
    }
}
