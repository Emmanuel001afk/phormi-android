package com.uong.phormi

import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime
import kotlin.random.Random

/**
 * Pure parsing, wording and decision-making for the disposable-email lab.
 *
 * The point of a disposable inbox is narrow: hand a stranger an address, wait for one message,
 * read one short number out of it, and throw the address away. Everything here is aimed at that
 * actually happening, which means three commitments:
 *
 * - **Parse what the service sends, not what one client's README claims.** Mail.tm answers
 *   collections in JSON-LD, so the array is under `hydra:member`; a sender is an object with
 *   `name` and `address`, not a string; the HTML body is an *array* of fragments; and the message
 *   list carries only an `intro`, never the body. The self-hosted server this screen used to talk
 *   to uses none of those shapes - it puts the body in `bodyText` and the timestamp in
 *   `receivedAt`. One tolerant reader serves both, because a wrong field name is how an app
 *   downloads a verification code and then displays nothing.
 * - **Say which service answered, and why it refused.** "Could not create mailbox" is not a
 *   report. An exhausted domain pool, a rate limit, an expired session and a service that is down
 *   each need different words and different next moves, and two public providers are tried in
 *   order so one having a bad day is not the user's problem.
 * - **Never invent a credential's importance.** A throwaway mailbox password can read one
 *   throwaway inbox. It is stored app-privately and never logged, echoed into an error, or put in
 *   a notification - but it is not treated as though losing it cost the user anything real.
 */
object PhormiDisposableEmailPolicy {

    /** A service that can hand out a throwaway mailbox. */
    data class Provider(
        val id: String,
        val label: String,
        val apiBase: String,
        val webInbox: String,
        /** True when the user has to run the server themselves before any of this works. */
        val selfHosted: Boolean
    )

    /**
     * The public providers, in failover order.
     *
     * Mail.tm and Mail.gw are the same API served over two different domain pools. That is what
     * makes the pair worth having: when one is refusing signups or has run out of free domains,
     * the other usually has not, and the user is not asked to know or care which answered.
     * Both are HTTPS-only and neither needs an API key.
     */
    val PUBLIC_PROVIDERS = listOf(
        Provider("mail.tm", "Mail.tm", "https://api.mail.tm", "https://mail.tm", false),
        Provider("mail.gw", "Mail.gw", "https://api.mail.gw", "https://mail.gw", false)
    )

    /**
     * The self-hosted option. It has no base URL until the user supplies one, because a URL
     * Phormi guessed at would be a URL that silently points at nothing - the failure the previous
     * build shipped with, pre-filled with `http://localhost:8080` on a phone that has no server.
     */
    const val SELF_HOSTED_ID = "self-hosted"

    fun selfHosted(server: String) = Provider(
        SELF_HOSTED_ID,
        "Your own server",
        server.trim().trimEnd('/'),
        server.trim().trimEnd('/'),
        true
    )

    /** Every provider the screen offers, public ones first because they need no setup. */
    fun providers(selfHostedServer: String): List<Provider> =
        PUBLIC_PROVIDERS + if (selfHostedServer.isBlank()) emptyList() else listOf(selfHosted(selfHostedServer))

    // --- budgets -------------------------------------------------------------------------------

    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 20_000

    /** Inbox pages to read per refresh. One page is 30 messages, which is plenty for a code. */
    const val MAX_PAGES = 2

    /**
     * Bodies to fetch per refresh. The list endpoint carries no body, so each message costs a
     * second request; this caps how much a single refresh can download.
     */
    const val MAX_BODIES = 5

    /** Longest body rendered, so one enormous message cannot freeze the screen. */
    const val MAX_BODY_CHARS = 20_000

    /** How long a generated address may sit unused before the screen calls it stale. */
    const val STALE_AFTER_MS = 60 * 60_000L

    private val COLLECTION_KEYS =
        listOf("hydra:member", "member", "members", "emails", "messages", "data", "items")

    // --- collections ---------------------------------------------------------------------------

    /**
     * The members of a collection response, from either shape the wild produces.
     *
     * Mail.tm wraps collections in JSON-LD (`hydra:member`, beside `hydra:totalItems` and a
     * `hydra:view` of page links). Some clients of the same API treat the response as a bare
     * array. Rather than bet on one reading of a service Phormi does not control, both are
     * accepted, along with the envelope keys the self-hosted server uses.
     */
    fun members(raw: String): JSONArray {
        val text = raw.trim()
        if (text.startsWith("[")) return runCatching { JSONArray(text) }.getOrDefault(JSONArray())
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return JSONArray()
        for (key in COLLECTION_KEYS) {
            val found = root.optJSONArray(key)
            if (found != null) return found
        }
        // A collection nested one level down ({"result": {"hydra:member": [...]}}) still answers.
        val names = root.names() ?: return JSONArray()
        for (i in 0 until names.length()) {
            val child = root.opt(names.optString(i))
            if (child is JSONObject) {
                for (key in COLLECTION_KEYS) child.optJSONArray(key)?.let { return it }
            }
        }
        return JSONArray()
    }

    /** `hydra:totalItems` when the service publishes it, otherwise the count actually returned. */
    fun totalItems(raw: String, fallback: Int): Int {
        val root = runCatching { JSONObject(raw.trim()) }.getOrNull() ?: return fallback
        val total = root.optInt("hydra:totalItems", -1)
        return if (total >= 0) total else fallback
    }

    /** The next page link, if the service offers one. */
    fun nextPage(raw: String): String? {
        val root = runCatching { JSONObject(raw.trim()) }.getOrNull() ?: return null
        val view = root.optJSONObject("hydra:view") ?: root
        return view.optString("hydra:next").takeIf { it.isNotBlank() }
    }

    // --- domains and addresses ------------------------------------------------------------------

    data class Domain(val name: String, val active: Boolean, val isPrivate: Boolean)

    fun domains(raw: String): List<Domain> = buildList {
        val array = members(raw)
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val name = o.optString("domain").trim().lowercase()
            if (name.isBlank()) continue
            add(Domain(name, o.optBoolean("isActive", true), o.optBoolean("isPrivate", false)))
        }
    }

    /**
     * Domains a new address may actually be created on.
     *
     * The service lists domains it has retired (`isActive` false) and domains reserved for its own
     * accounts (`isPrivate` true). Signing up on either is refused, so they are filtered out here
     * rather than discovered by a failed request.
     */
    fun usableDomains(raw: String): List<String> =
        domains(raw).filter { it.active && !it.isPrivate }.map { it.name }

    /**
     * An address to ask for. Returns null when the service is offering no usable domain, which is
     * a real state - free domain pools do run dry - and must be reported, not guessed around.
     */
    fun addressFor(localPart: String, usable: List<String>, pick: Int): String? {
        if (usable.isEmpty()) return null
        val index = ((pick % usable.size) + usable.size) % usable.size
        return "$localPart@${usable[index]}"
    }

    fun newLocalPart(random: Random = Random.Default): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        val body = (1..12).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        return "phormi$body"
    }

    /**
     * A password for the throwaway mailbox.
     *
     * Strong enough that nobody guesses their way into the inbox while it holds a verification
     * code, and worth no more than that inbox once the code has been read.
     */
    fun newPassword(random: Random = Random.Default): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!#*+-"
        return (1..18).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
    }

    // --- accounts -------------------------------------------------------------------------------

    data class Account(
        val id: String,
        val address: String,
        val quota: Int,
        val used: Int,
        val disabled: Boolean,
        val deleted: Boolean,
        val createdAt: String
    )

    fun account(raw: String): Account? {
        val o = runCatching { JSONObject(raw.trim()) }.getOrNull() ?: return null
        val address = o.optString("address").trim()
        if (address.isBlank()) return null
        return Account(
            id = o.optString("id").trim(),
            address = address,
            quota = o.optInt("quota", 0),
            used = o.optInt("used", 0),
            disabled = o.optBoolean("isDisabled", false),
            deleted = o.optBoolean("isDeleted", false),
            createdAt = o.optString("createdAt")
        )
    }

    /** The bearer token from a token response, or null when the service refused the credentials. */
    fun token(raw: String): String? {
        val o = runCatching { JSONObject(raw.trim()) }.getOrNull() ?: return null
        return o.optString("token").takeIf { it.isNotBlank() }
    }

    // --- messages -------------------------------------------------------------------------------

    data class Summary(
        val id: String,
        val fromAddress: String,
        val fromName: String,
        val to: List<String>,
        val subject: String,
        val intro: String,
        val seen: Boolean,
        val hasAttachments: Boolean,
        val size: Long,
        val createdAt: String
    ) {
        /** Who to print. A name is used when the sender bothered to give one. */
        val sender: String
            get() = when {
                fromName.isNotBlank() && fromAddress.isNotBlank() -> "$fromName <$fromAddress>"
                fromAddress.isNotBlank() -> fromAddress
                fromName.isNotBlank() -> fromName
                else -> UNKNOWN_SENDER
            }

        val hasBody: Boolean get() = intro.isNotBlank()
    }

    const val UNKNOWN_SENDER = "(sender not given)"

    fun summaries(raw: String): List<Summary> = buildList {
        val array = members(raw)
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            if (id.isBlank()) continue
            add(
                Summary(
                    id = id,
                    fromAddress = senderAddress(o.opt("from")),
                    fromName = senderName(o.opt("from")),
                    to = recipients(o.opt("to")),
                    subject = o.optString("subject").ifBlank { "(no subject)" },
                    intro = firstText(o, "intro", "snippet", "text", "bodyText", "body"),
                    seen = o.optBoolean("seen", false),
                    hasAttachments = o.optBoolean("hasAttachments", false),
                    size = o.optLong("size", 0L),
                    createdAt = firstText(o, "createdAt", "receivedAt", "date")
                )
            )
        }
    }

    /**
     * A sender, from whatever shape arrived.
     *
     * Mail.tm sends `{"name": ..., "address": ...}`. The self-hosted server sends a plain string.
     * `optString` on an object does not return "" - it returns the object's own JSON text, so a
     * message from Mail.tm would have printed `From: {"address":"noreply@…","name":"GitHub"}`
     * verbatim. An explicit JSON null is worse again, arriving as the four characters "null".
     * Both are handled here rather than discovered on screen.
     */
    fun senderAddress(value: Any?): String = when (value) {
        is JSONObject -> value.optString("address").ifBlank { value.optString("email") }.trim()
        is String -> value.trim()
        is JSONArray -> (value.optJSONObject(0)?.let { senderAddress(it) }).orEmpty()
        else -> ""
    }

    fun senderName(value: Any?): String = when (value) {
        is JSONObject -> value.optString("name").trim()
        is JSONArray -> (value.optJSONObject(0)?.let { senderName(it) }).orEmpty()
        else -> ""
    }

    fun recipients(value: Any?): List<String> = when (value) {
        is JSONArray -> (0 until value.length()).mapNotNull { i ->
            senderAddress(value.opt(i)).takeIf { it.isNotBlank() }
        }
        is JSONObject -> listOfNotNull(senderAddress(value).takeIf { it.isNotBlank() })
        is String -> listOf(value.trim()).filter { it.isNotBlank() }
        else -> emptyList()
    }

    data class Attachment(val filename: String, val contentType: String, val size: Long)

    data class Body(
        val text: String,
        val htmlParts: List<String>,
        val attachments: List<Attachment>
    ) {
        /** What to put on screen: the plain text when there is any, else the HTML stripped down. */
        val display: String
            get() = text.ifBlank { htmlParts.joinToString("\n").let { stripHtml(it) } }
                .trim().take(MAX_BODY_CHARS)

        val isEmpty: Boolean get() = display.isBlank() && attachments.isEmpty()
    }

    /**
     * A full message, from the detail endpoint.
     *
     * `html` arrives as an **array** of fragments on Mail.tm and as a single string on the
     * self-hosted server; both are handled, because reading only one shape is how a body goes
     * missing while the request that carried it succeeded.
     */
    fun body(raw: String): Body {
        val o = runCatching { JSONObject(raw.trim()) }.getOrNull() ?: return Body("", emptyList(), emptyList())
        val html = mutableListOf<String>()
        when (val value = o.opt("html").takeUnless { it == JSONObject.NULL } ?: o.opt("bodyHtml") ?: o.opt("bodyHTML")) {
            is JSONArray -> for (i in 0 until value.length()) value.optString(i).takeIf { it.isNotBlank() }?.let(html::add)
            is String -> if (value.isNotBlank()) html.add(value)
            else -> Unit
        }
        val attachments = buildList {
            val array = o.optJSONArray("attachments") ?: return@buildList
            for (i in 0 until array.length()) {
                val a = array.optJSONObject(i) ?: continue
                add(
                    Attachment(
                        filename = a.optString("filename").ifBlank { "(unnamed)" },
                        contentType = a.optString("contentType").ifBlank { a.optString("type") },
                        size = a.optLong("size", 0L)
                    )
                )
            }
        }
        return Body(
            text = firstText(o, "text", "bodyText", "body"),
            htmlParts = html,
            attachments = attachments
        )
    }

    /** The first of [keys] that holds non-blank text, so both APIs' field names are honoured. */
    private fun firstText(o: JSONObject, vararg keys: String): String {
        for (key in keys) {
            val value = o.opt(key)
            if (value is String && value.isNotBlank()) return value
        }
        return ""
    }

    private val TAG_PATTERN = Regex("<[^>]+>")
    private val ENTITY_PATTERN = Regex("&(nbsp|amp|lt|gt|quot|apos|#39);")
    private val SCRIPT_PATTERN = Regex("(?is)<(script|style)[^>]*>.*?</\\1>")
    private val BREAK_PATTERN = Regex("(?i)<br\\s*/?>")
    private val BLOCK_END_PATTERN = Regex("(?i)</(p|div|tr|li|h[1-6])>")
    private val SPACES_PATTERN = Regex("[ \\t]+")
    private val BLANK_LINES_PATTERN = Regex("\\n{3,}")

    private fun entity(name: String): String = when (name) {
        "nbsp" -> " "
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        else -> "'"
    }

    /**
     * Enough HTML removal to read a message that only arrived as markup. Not a renderer, and not a
     * sanitizer for display in a WebView - the output goes into a plain TextView, which cannot run
     * anything. Scripts and styles are dropped whole so their source is not mistaken for prose.
     */
    fun stripHtml(html: String): String {
        var text = SCRIPT_PATTERN.replace(html, " ")
        text = BREAK_PATTERN.replace(text, "\n")
        text = BLOCK_END_PATTERN.replace(text, "\n")
        text = TAG_PATTERN.replace(text, " ")
        text = ENTITY_PATTERN.replace(text) { match -> entity(match.groupValues[1]) }
        text = SPACES_PATTERN.replace(text, " ")
        text = BLANK_LINES_PATTERN.replace(text, "\n\n")
        return text.trim()
    }

    // --- the reason anyone opened this screen ----------------------------------------------------

    private val CODE_KEYWORD = Regex(
        "(?i)\\b(code|otp|passcode|pass code|pin|verification|one[- ]time|security number|" +
            "activation)\\b"
    )
    /**
     * A run of 4-8 digits that is not part of a longer number.
     *
     * A dot or slash immediately after only disqualifies the run when another digit follows it, so
     * "code is 483920." is found while "1.483920" and "123456789012" are not. Excluding every
     * trailing dot - the obvious first attempt - silently rejected most real codes, because
     * services put a full stop after them.
     */
    private val CODE_CANDIDATE = Regex("(?<![\\d.,/])(\\d{4,8})(?![\\d/,])(?!\\.\\d)")
    private val NOISE_CONTEXT = Regex("(?i)\\b(year|invoice|order|amount|price|total|phone|fax|" +
        "street|address|zip|postal|suite|floor|version|build)\\b")
    private val URL_PATTERN = Regex("(?i)\\bhttps?://\\S+")

    /**
     * The number a verification mail is carrying, when there is one worth offering.
     *
     * This is the entire reason a disposable inbox gets opened, so the screen leads with it
     * instead of making the user read a marketing email to find six digits. It is deliberately
     * conservative: a candidate only counts when a code word appears near it, or when it stands
     * alone as a 4-8 digit line - and anything sitting next to invoice, order, phone or address
     * wording is rejected. Guessing a wrong number is worse than showing the message, because the
     * user pastes it into a form and blames the code rather than the guess. Null means "read the
     * message", which the screen says plainly.
     */
    fun verificationCode(source: String): String? {
        if (source.isBlank()) return null
        val text = URL_PATTERN.replace(source, " ")
        var fallback: String? = null
        for (match in CODE_CANDIDATE.findAll(text)) {
            val candidate = match.groupValues[1]
            val from = (match.range.first - 60).coerceAtLeast(0)
            val to = (match.range.last + 60).coerceAtMost(text.length)
            val window = text.substring(from, to)
            // A word that announces a code outranks an invoice-ish word that happens to be
            // nearby, but not the other way round: "order #9931 confirmation" is an order number.
            if (CODE_KEYWORD.containsMatchIn(window)) return candidate
            if (NOISE_CONTEXT.containsMatchIn(window)) continue
            // A bare 6-digit line is the most common layout, but it is a guess, so it only wins
            // when nothing was actually labelled.
            if (fallback == null && candidate.length == 6 && isOwnLine(text, match.range)) {
                fallback = candidate
            }
        }
        return fallback
    }

    private fun isOwnLine(text: String, range: IntRange): Boolean {
        val before = text.lastIndexOf('\n', range.first).let { if (it < 0) 0 else it + 1 }
        val after = text.indexOf('\n', range.last).let { if (it < 0) text.length else it }
        return text.substring(before, after).trim() == text.substring(range)
    }

    // --- failures --------------------------------------------------------------------------------

    /**
     * What went wrong, in words, with the next move attached.
     *
     * Each case carries its own instruction because they genuinely differ: an exhausted domain
     * pool wants a different provider, a taken address wants a new address, a rate limit wants
     * patience, and an expired session just wants re-authenticating. Collapsing them into one
     * "failed" is what made the previous build impossible to act on.
     */
    sealed class Failure {
        abstract val message: String
        open val retryWithNewAddress: Boolean get() = false
        open val tryNextProvider: Boolean get() = false
        open val retryLater: Boolean get() = false
        open val reauthenticate: Boolean get() = false
        /** True when the mailbox Phormi has stored no longer exists server-side. */
        open val mailboxGone: Boolean get() = false

        data class Unreachable(val provider: String, val reason: String) : Failure() {
            override val message = "$provider could not be reached: $reason"
            override val tryNextProvider = true
        }

        data class NoDomains(val provider: String) : Failure() {
            override val message = "$provider is offering no usable domains right now"
            override val tryNextProvider = true
        }

        data class AddressTaken(val provider: String, val address: String) : Failure() {
            override val message = "$provider already has $address; a different one will be tried"
            override val retryWithNewAddress = true
        }

        data class Refused(val provider: String, val detail: String) : Failure() {
            override val message = "$provider refused the request: $detail"
        }

        data class RateLimited(val provider: String) : Failure() {
            override val message = "$provider is rate-limiting new mailboxes. Wait a minute and try again."
            override val retryLater = true
        }

        data class SessionExpired(val provider: String) : Failure() {
            override val message = "The session for that mailbox expired"
            override val reauthenticate = true
        }

        data class MailboxGone(val provider: String, val address: String) : Failure() {
            override val message = "$address no longer exists on $provider"
            override val mailboxGone = true
        }

        data class ServerError(val provider: String, val status: Int) : Failure() {
            override val message = "$provider returned HTTP $status"
            override val tryNextProvider = true
        }

        data class Malformed(val provider: String, val detail: String) : Failure() {
            override val message = "$provider sent something Phormi could not read: $detail"
        }

        data class Blocked(val detail: String) : Failure() {
            override val message = detail
        }
    }

    /**
     * Classify an HTTP reply.
     *
     * [status] 0 means no reply arrived at all. The service's own error text is used when it
     * offers any, so "422: address already used" reaches the user instead of "HTTP 422".
     */
    fun failure(status: Int, body: String?, provider: String, address: String? = null): Failure {
        val detail = errorDetail(body)
        return when {
            status == 0 -> Failure.Unreachable(provider, detail.ifBlank { "no response" })
            status == 401 || status == 403 -> Failure.SessionExpired(provider)
            status == 404 -> if (address != null) Failure.MailboxGone(provider, address)
            else Failure.Refused(provider, detail.ifBlank { "HTTP 404" })
            status == 422 -> if (address != null) Failure.AddressTaken(provider, address)
            else Failure.Refused(provider, detail.ifBlank { "the address was rejected" })
            status == 429 -> Failure.RateLimited(provider)
            status in 500..599 -> Failure.ServerError(provider, status)
            status in 200..299 -> Failure.Malformed(provider, detail.ifBlank { "HTTP $status" })
            else -> Failure.Refused(provider, detail.ifBlank { "HTTP $status" })
        }
    }

    /** The service's own explanation, when it published one, trimmed to something printable. */
    fun errorDetail(body: String?): String {
        val text = body?.trim().orEmpty()
        if (text.isEmpty()) return ""
        val root = runCatching { JSONObject(text) }.getOrNull()
        if (root != null) {
            for (key in listOf("hydra:description", "detail", "message", "error", "title", "violations")) {
                val value = root.opt(key)
                if (value is String && value.isNotBlank()) return value.take(200)
                if (value is JSONArray && value.length() > 0) {
                    val first = value.optJSONObject(0)
                    val message = first?.optString("message").orEmpty()
                    if (message.isNotBlank()) return message.take(200)
                }
            }
            return text.take(200)
        }
        return text.take(200)
    }

    /** The provider to try next, skipping the ones that already failed. Null means out of options. */
    fun nextProvider(tried: List<String>, selfHostedServer: String = ""): Provider? =
        providers(selfHostedServer).firstOrNull { it.id !in tried }

    // --- wording ---------------------------------------------------------------------------------

    fun sizeWords(bytes: Long): String = when {
        bytes <= 0 -> "0 B"
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    /** How long ago something happened, rounded - a wait must never read as "0 minutes". */
    fun ageWords(ms: Long): String {
        if (ms < 0) return "just now"
        // Math.round on a Double already returns a Long; rounding rather than dividing is what
        // keeps a short wait from reading as zero.
        val seconds = Math.round(ms / 1000.0)
        return when {
            seconds < 5 -> "just now"
            seconds < 120 -> "$seconds seconds"
            seconds < 90 * 60 -> "${Math.round(seconds / 60.0)} minutes"
            seconds < 36 * 60 * 60 -> "${Math.round(seconds / 3600.0)} hours"
            else -> "${Math.round(seconds / 86400.0)} days"
        }
    }

    /** An ISO-8601 timestamp as an age, or "" when the service did not send one. */
    fun ageOf(iso: String, now: Long): String {
        if (iso.isBlank()) return ""
        val at = runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull() ?: return ""
        return ageWords(now - at)
    }

    /** The account's own quota, when the service reports one. Never a claim Phormi made up. */
    fun quotaWords(account: Account): String = when {
        account.quota <= 0 -> ""
        account.used <= 0 -> "no messages of ${account.quota} used"
        else -> "${account.used} of ${account.quota} messages used"
    }

    fun inboxLine(summaries: List<Summary>, provider: String): String {
        if (summaries.isEmpty()) return "Nothing has arrived at this $provider inbox yet."
        val unread = summaries.count { !it.seen }
        val counted = if (unread == 0) "" else ", $unread unread"
        val noun = if (summaries.size == 1) "message" else "messages"
        return "${summaries.size} $noun$counted from $provider."
    }

    /**
     * The status line for a mailbox.
     *
     * Deliberately built from what is known: which service issued it, how old it is, and whether
     * it is still alive server-side. It never says "connected" or "active", because a mailbox is
     * not a connection and nothing here proves the service is still honouring it.
     */
    fun mailboxLine(address: String, provider: String, createdIso: String, now: Long, deleted: Boolean): String =
        when {
            deleted -> "$address was deleted."
            createdIso.isBlank() -> "$address on $provider."
            else -> "$address on $provider, created ${ageOf(createdIso, now)} ago."
        }

    /** Whether a stored mailbox is old enough that the screen should say so rather than trust it. */
    fun isStale(createdAt: Long, now: Long): Boolean =
        createdAt > 0 && now - createdAt > STALE_AFTER_MS

    /**
     * Whether a saved server URL may be used at all.
     *
     * Only loopback and private-LAN hosts may be plain HTTP, matching the rule the rest of the
     * browser already applies. A public `http://` server would carry the mailbox password in
     * cleartext, and the previous build pre-filled exactly that.
     */
    fun isAcceptableServer(url: String): Boolean {
        val text = url.trim()
        if (text.isBlank()) return false
        val lower = text.lowercase()
        if (lower.startsWith("https://")) return true
        if (!lower.startsWith("http://")) return false
        val host = text.removePrefix("http://").substringBefore('/').substringBefore(':').lowercase()
        return host == "localhost" || host.endsWith(".local") || host == "127.0.0.1" ||
            host.startsWith("10.") || host.startsWith("192.168.") ||
            Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(host)
    }

    /** What to tell the user about a server URL that was refused, and why. */
    fun serverProblem(url: String): String? = when {
        url.isBlank() -> "Enter the address of your server, or pick Mail.tm above - it needs no setup."
        !url.trim().lowercase().startsWith("http") -> "That does not look like a web address."
        // No literal unencrypted URL here: tools/audit_project.py treats any plain-HTTP endpoint
        // in a main source as a finding, and an example inside a sentence is indistinguishable
        // from one Phormi actually calls. The host shapes are named instead.
        !isAcceptableServer(url) ->
            "Phormi will not send a mailbox password to a public unencrypted address. " +
                "Use https://, or a host on your own network - localhost, a .local name, " +
                "or a private address such as 192.168.1.20 or 10.0.0.5."
        else -> null
    }
}
