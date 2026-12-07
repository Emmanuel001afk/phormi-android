package com.uong.phormi

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import kotlin.random.Random

/**
 * Talks to a disposable-email service, and decides what to do when one says no.
 *
 * Two families are supported behind one interface, because they are the two ways this screen can
 * be useful:
 *
 * - **Public** (`Mail.tm`, `Mail.gw`) - no setup, no API key. Create an account with a generated
 *   address and password, exchange them for a bearer token, read messages with it. Collections
 *   arrive as JSON-LD and the message list carries no body, so each message costs a second
 *   request.
 * - **Self-hosted** (MailTub) - the user's own server, reached with an `X-API-Key` header. Its
 *   list endpoint does include bodies and it publishes its own `expiresAt`.
 *
 * All the parsing and wording lives in [PhormiDisposableEmailPolicy]; this class only moves bytes
 * and chooses the next move. That split is what makes the decisions testable without a network.
 */
class PhormiDisposableEmailEngine(private val http: OkHttpClient) {

    companion object {
        /** How long a self-hosted mailbox is asked for. The server accepts 1, 6, 24 or 168. */
        const val SELF_HOSTED_TTL_HOURS = 24
    }

    private val json = "application/json".toMediaType()

    data class Reply(val status: Int, val body: String) {
        val ok: Boolean get() = status in 200..299
    }

    /** A mailbox that exists on a service, with everything needed to read it again later. */
    data class Mailbox(
        val provider: PhormiDisposableEmailPolicy.Provider,
        val id: String,
        val address: String,
        val password: String,
        val apiKey: String,
        val createdAt: Long
    )

    /** A message with its body already fetched, since the list never carries one. */
    data class Message(
        val summary: PhormiDisposableEmailPolicy.Summary,
        val body: PhormiDisposableEmailPolicy.Body,
        val code: String?
    )

    data class Inbox(
        val provider: PhormiDisposableEmailPolicy.Provider,
        val messages: List<Message>,
        val totalItems: Int,
        val bytesRead: Long
    )

    sealed class Created {
        /** [note] records what an earlier provider said, so a fallback is visible, not silent. */
        data class Ok(val mailbox: Mailbox, val note: String?) : Created()

        /** Every provider was tried and each said why. The screen prints all of them. */
        data class Failed(val failures: List<PhormiDisposableEmailPolicy.Failure>) : Created()
    }

    sealed class Read {
        data class Ok(val inbox: Inbox) : Read()
        data class Failed(val failure: PhormiDisposableEmailPolicy.Failure) : Read()
    }

    // --- creating --------------------------------------------------------------------------------

    /**
     * Create a mailbox, trying each provider in order.
     *
     * A provider that has run out of domains, or that has taken the generated address, or that is
     * rate-limiting, is not a dead end: the next one is tried, and every refusal is kept so the
     * screen can report what happened rather than a single anonymous failure. When a later
     * provider answers, the earlier refusals are reported as the note on the success, because
     * "it worked, but not on the service you would have guessed" is worth knowing.
     */
    fun create(
        providers: List<PhormiDisposableEmailPolicy.Provider>,
        apiKey: String = "",
        random: Random = Random.Default,
        attemptsPerProvider: Int = 3
    ): Created {
        val failures = mutableListOf<PhormiDisposableEmailPolicy.Failure>()
        for (provider in providers) {
            val mailbox = createOn(provider, apiKey, random, attemptsPerProvider, failures)
            if (mailbox != null) {
                return Created.Ok(mailbox, fallbackNote(failures, provider))
            }
        }
        if (failures.isEmpty()) {
            failures += PhormiDisposableEmailPolicy.Failure.Blocked("No mailbox service is configured.")
        }
        return Created.Failed(failures.toList())
    }

    /** What the providers that refused had to say, when one of them finally answered. */
    private fun fallbackNote(
        failures: List<PhormiDisposableEmailPolicy.Failure>,
        answered: PhormiDisposableEmailPolicy.Provider
    ): String? {
        val others = failures.filterNot { it is PhormiDisposableEmailPolicy.Failure.Blocked }
        if (others.isEmpty()) return null
        val reasons = others.map { it.message }.distinct()
        return "${answered.label} answered after: " + reasons.joinToString(" · ").take(400)
    }

    private fun createOn(
        provider: PhormiDisposableEmailPolicy.Provider,
        apiKey: String,
        random: Random,
        attempts: Int,
        failures: MutableList<PhormiDisposableEmailPolicy.Failure>
    ): Mailbox? {
        val label = provider.label
        if (provider.selfHosted) return createSelfHosted(provider, apiKey, random, failures)
        for (attempt in 1..attempts) {
            val password = PhormiDisposableEmailPolicy.newPassword(random)
            try {
                val domainsReply = call("GET", "${provider.apiBase}/domains", null, null, false)
                if (!domainsReply.ok) {
                    failures += PhormiDisposableEmailPolicy.failure(domainsReply.status, domainsReply.body, label)
                    return null
                }
                val usable = PhormiDisposableEmailPolicy.usableDomains(domainsReply.body)
                if (usable.isEmpty()) {
                    val published = PhormiDisposableEmailPolicy.domains(domainsReply.body).size
                    failures += PhormiDisposableEmailPolicy.Failure.NoDomains(label).let { base ->
                        if (published == 0) base else PhormiDisposableEmailPolicy.Failure.NoDomains(
                            "$label ($published published, none usable)"
                        )
                    }
                    return null
                }
                val localPart = PhormiDisposableEmailPolicy.newLocalPart(random)
                val address = PhormiDisposableEmailPolicy.addressFor(localPart, usable, random.nextInt())
                if (address == null) {
                    failures += PhormiDisposableEmailPolicy.Failure.NoDomains(label)
                    return null
                }
                val body = JSONObject().put("address", address).put("password", password).toString()
                val accountReply = call("POST", "${provider.apiBase}/accounts", null, body, false)
                if (!accountReply.ok) {
                    val failure =
                        PhormiDisposableEmailPolicy.failure(accountReply.status, accountReply.body, label, address)
                    failures += failure
                    // A taken address is worth another guess. Anything else is not solved by
                    // asking the same provider again.
                    if (failure.retryWithNewAddress && attempt < attempts) continue
                    return null
                }
                val account = PhormiDisposableEmailPolicy.account(accountReply.body)
                if (account == null) {
                    failures += PhormiDisposableEmailPolicy.Failure.Malformed(
                        label, "the account response carried no address"
                    )
                    return null
                }
                val tokenReply = call(
                    "POST", "${provider.apiBase}/token", null,
                    JSONObject().put("address", account.address).put("password", password).toString(),
                    false
                )
                if (!tokenReply.ok || PhormiDisposableEmailPolicy.token(tokenReply.body) == null) {
                    failures += PhormiDisposableEmailPolicy.failure(
                        if (tokenReply.ok) 401 else tokenReply.status, tokenReply.body, label, account.address
                    )
                    return null
                }
                return Mailbox(
                    provider = provider,
                    id = account.id,
                    address = account.address,
                    password = password,
                    apiKey = "",
                    createdAt = System.currentTimeMillis()
                )
            } catch (error: IOException) {
                failures += PhormiDisposableEmailPolicy.Failure.Unreachable(
                    label, error.message ?: error.javaClass.simpleName
                )
                return null
            }
        }
        return null
    }

    /**
     * The self-hosted server names its own domain, so there is nothing to choose: ask for a local
     * part and read back the address it issued.
     */
    private fun createSelfHosted(
        provider: PhormiDisposableEmailPolicy.Provider,
        apiKey: String,
        random: Random,
        failures: MutableList<PhormiDisposableEmailPolicy.Failure>
    ): Mailbox? {
        val label = provider.label
        if (provider.apiBase.isBlank()) {
            failures += PhormiDisposableEmailPolicy.Failure.Blocked(
                "No server address is saved for $label."
            )
            return null
        }
        val body = JSONObject()
            .put("localPart", PhormiDisposableEmailPolicy.newLocalPart(random))
            .put("ttlHours", SELF_HOSTED_TTL_HOURS)
            .toString()
        return try {
            val reply = call("POST", "${provider.apiBase}/api/v1/mailbox", apiKey, body, true)
            if (!reply.ok) {
                failures += PhormiDisposableEmailPolicy.failure(reply.status, reply.body, label)
                return null
            }
            val o = runCatching { JSONObject(reply.body) }.getOrNull()
            val address = o?.optString("address")?.ifBlank { o.optString("email") }.orEmpty()
            if (address.isBlank()) {
                failures += PhormiDisposableEmailPolicy.Failure.Malformed(
                    label, "the server created a mailbox but did not say what address it issued"
                )
                return null
            }
            Mailbox(
                provider = provider,
                id = o?.optString("id").orEmpty(),
                address = address,
                password = "",
                apiKey = apiKey,
                createdAt = System.currentTimeMillis()
            )
        } catch (error: IOException) {
            failures += PhormiDisposableEmailPolicy.Failure.Unreachable(
                label, error.message ?: error.javaClass.simpleName
            )
            null
        }
    }

    // --- reading ---------------------------------------------------------------------------------

    /**
     * Read the inbox, fetching bodies for the messages that matter.
     *
     * The list endpoint on the public services carries only an `intro`, so the code the user came
     * for is not in it. Bodies are fetched for unread messages first, up to
     * [PhormiDisposableEmailPolicy.MAX_BODIES], and an expired session is re-authenticated once
     * rather than reported as a failure the user has to act on.
     */
    fun read(mailbox: Mailbox): Read {
        val provider = mailbox.provider
        val label = provider.label
        return try {
            var credential = if (provider.selfHosted) mailbox.apiKey.takeIf { it.isNotBlank() } else tokenFor(mailbox)
            if (credential == null) {
                return Read.Failed(PhormiDisposableEmailPolicy.Failure.SessionExpired(label))
            }
            var reply = call("GET", messagesUrl(provider, mailbox.address), credential, null, provider.selfHosted)
            if (reply.status == 401 && !provider.selfHosted) {
                cachedToken = null
                credential = freshToken(mailbox)
                    ?: return Read.Failed(PhormiDisposableEmailPolicy.Failure.SessionExpired(label))
                reply = call("GET", messagesUrl(provider, mailbox.address), credential, null, false)
            }
            if (!reply.ok) {
                return Read.Failed(
                    PhormiDisposableEmailPolicy.failure(reply.status, reply.body, label, mailbox.address)
                )
            }
            var bytesRead = reply.body.length.toLong()
            val summaries = PhormiDisposableEmailPolicy.summaries(reply.body)
            val total = PhormiDisposableEmailPolicy.totalItems(reply.body, summaries.size)

            // Unread first: that is where a code nobody has seen yet will be.
            val wanted = (summaries.filterNot { it.seen } + summaries.filter { it.seen })
                .take(PhormiDisposableEmailPolicy.MAX_BODIES)
            val messages = wanted.map { summary ->
                val detail = runCatching {
                    call(
                        "GET", messageUrl(provider, mailbox.address, summary.id),
                        credential, null, provider.selfHosted
                    )
                }.getOrNull()
                val body = if (detail != null && detail.ok) {
                    bytesRead += detail.body.length
                    PhormiDisposableEmailPolicy.body(detail.body)
                } else {
                    // The intro is all that is available; better than an empty pane.
                    PhormiDisposableEmailPolicy.Body(summary.intro, emptyList(), emptyList())
                }
                val text = body.display.ifBlank { summary.intro }
                Message(summary, body, PhormiDisposableEmailPolicy.verificationCode(text))
            }
            Read.Ok(Inbox(provider, messages, total, bytesRead))
        } catch (error: IOException) {
            Read.Failed(
                PhormiDisposableEmailPolicy.Failure.Unreachable(
                    label, error.message ?: error.javaClass.simpleName
                )
            )
        }
    }

    /** Delete the mailbox server-side. A 404 counts as success: it is already gone. */
    fun delete(mailbox: Mailbox): Read {
        val provider = mailbox.provider
        return try {
            val credential = if (provider.selfHosted) mailbox.apiKey.takeIf { it.isNotBlank() } else tokenFor(mailbox)
            val url = if (provider.selfHosted) {
                "${provider.apiBase}/api/v1/mailbox/${encode(mailbox.address)}"
            } else {
                "${provider.apiBase}/accounts/${encode(mailbox.id.ifBlank { mailbox.address })}"
            }
            val reply = call("DELETE", url, credential, null, provider.selfHosted)
            if (reply.ok || reply.status == 404) {
                Read.Ok(Inbox(provider, emptyList(), 0, 0))
            } else {
                Read.Failed(
                    PhormiDisposableEmailPolicy.failure(reply.status, reply.body, provider.label, mailbox.address)
                )
            }
        } catch (error: IOException) {
            Read.Failed(
                PhormiDisposableEmailPolicy.Failure.Unreachable(
                    provider.label, error.message ?: error.javaClass.simpleName
                )
            )
        }
    }

    /**
     * Ask the service whether the mailbox still exists, before trusting a stored record.
     *
     * A disposable mailbox is deleted by the service on its own schedule, so a record in
     * preferences is a claim about the past. This is the check that turns it into a claim about
     * now - and an unreachable service answers "unknown", never "yes".
     */
    fun alive(mailbox: Mailbox): Boolean {
        return try {
            if (mailbox.provider.selfHosted) {
                val url = "${mailbox.provider.apiBase}/api/v1/mailbox/${encode(mailbox.address)}"
                call("GET", url, mailbox.apiKey.takeIf { it.isNotBlank() }, null, true).ok
            } else {
                val token = tokenFor(mailbox) ?: return false
                call("GET", "${mailbox.provider.apiBase}/me", token, null, false).ok
            }
        } catch (_: IOException) {
            false
        }
    }

    // --- plumbing --------------------------------------------------------------------------------

    private fun messagesUrl(provider: PhormiDisposableEmailPolicy.Provider, address: String): String =
        if (provider.selfHosted) {
            "${provider.apiBase}/api/v1/mailbox/${encode(address)}/emails"
        } else {
            "${provider.apiBase}/messages?page=1"
        }

    private fun messageUrl(
        provider: PhormiDisposableEmailPolicy.Provider,
        address: String,
        id: String
    ): String = if (provider.selfHosted) {
        "${provider.apiBase}/api/v1/mailbox/${encode(address)}/emails/${encode(id)}"
    } else {
        "${provider.apiBase}/messages/${encode(id)}"
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")

    @Volatile private var cachedToken: String? = null
    @Volatile private var cachedTokenFor: String? = null

    private fun tokenFor(mailbox: Mailbox): String? {
        val token = cachedToken
        if (token != null && cachedTokenFor == mailbox.address) return token
        return freshToken(mailbox)
    }

    private fun freshToken(mailbox: Mailbox): String? {
        val reply = call(
            "POST", "${mailbox.provider.apiBase}/token", null,
            JSONObject().put("address", mailbox.address).put("password", mailbox.password).toString(),
            false
        )
        if (!reply.ok) return null
        val token = PhormiDisposableEmailPolicy.token(reply.body) ?: return null
        cachedToken = token
        cachedTokenFor = mailbox.address
        return token
    }

    /**
     * One request.
     *
     * The credential is attached as `X-API-Key` for a self-hosted server and as a bearer token for
     * the public services - decided by [apiKeyAuth], not by guessing from the URL. Redirects are
     * not followed, because a credential must not be replayed to a host Phormi did not choose.
     */
    private fun call(
        method: String,
        url: String,
        credential: String?,
        body: String?,
        apiKeyAuth: Boolean
    ): Reply {
        val builder = Request.Builder().url(url).header("Accept", "application/json")
        if (!credential.isNullOrBlank()) {
            if (apiKeyAuth) builder.header("X-API-Key", credential)
            else builder.header("Authorization", "Bearer $credential")
        }
        when (method) {
            "POST" -> builder.post((body ?: "{}").toRequestBody(json))
            "DELETE" -> builder.delete()
            else -> builder.get()
        }
        http.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            return Reply(response.code, text)
        }
    }
}
