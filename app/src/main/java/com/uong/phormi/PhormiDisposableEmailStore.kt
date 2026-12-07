package com.uong.phormi

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The mailboxes this device has created, and which one the screen is acting on.
 *
 * Two things this store exists to get right:
 *
 * - **The selection is an id, not a TextView.** The previous build identified the current mailbox
 *   by matching the status line against stored addresses. That line also displayed "Creating
 *   mailbox…", "Create failed: …" and "No mailbox selected", so after any failure Refresh and
 *   Delete matched nothing and returned silently - no toast, no message, no way to tell it had
 *   run. [selectedId] is the single source of truth and the screen renders from it.
 * - **A stored record is a claim about the past.** A disposable mailbox is deleted by the service
 *   on its own schedule, so [Record.wasAlive] and [Record.lastCheckedAt] say when Phormi last
 *   asked, and never assert that the mailbox is alive now.
 *
 * Secrets: a mailbox password can read that one throwaway inbox and nothing else - not the user's
 * identity, not any other account. It is kept in app-private storage (`allowBackup` is false for
 * this application, and the data-extraction rules exclude it), and it is never logged, never put
 * in an error message, and never included in a notification. That is a deliberate judgement about
 * proportionality, not an oversight: the credential this screen used to store was a long-lived API
 * key for a whole mail server, which is a different thing and is now only ever supplied by someone
 * running that server themselves.
 */
object PhormiDisposableEmailStore {
    private const val PREFS = "phormi_disposable_email"
    private const val KEY_ACCOUNTS = "accounts_v2"
    private const val KEY_SELECTED = "selected_id"
    private const val KEY_SERVER = "server"
    private const val KEY_API_KEY = "api_key"

    /** A mailbox Phormi created, and the last thing known about it. */
    data class Record(
        val key: String,
        val providerId: String,
        val providerLabel: String,
        val apiBase: String,
        val webInbox: String,
        val selfHosted: Boolean,
        val id: String,
        val address: String,
        val password: String,
        val apiKey: String,
        val createdAt: Long,
        val lastCheckedAt: Long,
        val wasAlive: Boolean
    ) {
        fun toProvider() = PhormiDisposableEmailPolicy.Provider(
            id = providerId,
            label = providerLabel,
            apiBase = apiBase,
            webInbox = webInbox,
            selfHosted = selfHosted
        )

        fun toMailbox() = PhormiDisposableEmailEngine.Mailbox(
            provider = toProvider(),
            id = id,
            address = address,
            password = password,
            apiKey = apiKey,
            createdAt = createdAt
        )

        /** Never print a credential, even a throwaway one, into a view a screenshot can catch. */
        fun redacted() = copy(password = "", apiKey = "")
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The self-hosted server address, if one was ever saved.
     *
     * There is deliberately **no default**. The previous build pre-filled
     * `http://localhost:8080`, which on a phone is the phone: nothing was listening, the app had
     * deleted its own localhost server, and the first tap produced a socket error instead of an
     * explanation. An empty value means "not configured", and the screen says so.
     */
    fun server(context: Context): String = prefs(context).getString(KEY_SERVER, "").orEmpty()

    fun apiKey(context: Context): String = prefs(context).getString(KEY_API_KEY, "").orEmpty()

    fun saveConfig(context: Context, server: String, apiKey: String) {
        prefs(context).edit()
            .putString(KEY_SERVER, server.trim().trimEnd('/'))
            .putString(KEY_API_KEY, apiKey.trim())
            .apply()
    }

    fun add(context: Context, mailbox: PhormiDisposableEmailEngine.Mailbox): Record {
        val record = Record(
            key = mailbox.address,
            providerId = mailbox.provider.id,
            providerLabel = mailbox.provider.label,
            apiBase = mailbox.provider.apiBase,
            webInbox = mailbox.provider.webInbox,
            selfHosted = mailbox.provider.selfHosted,
            id = mailbox.id,
            address = mailbox.address,
            password = mailbox.password,
            apiKey = mailbox.apiKey,
            createdAt = mailbox.createdAt,
            lastCheckedAt = mailbox.createdAt,
            wasAlive = true
        )
        val remaining = list(context).filterNot { it.key == record.key }
        write(context, (listOf(record) + remaining).take(MAX_RECORDS))
        select(context, record.key)
        return record
    }

    fun list(context: Context): List<Record> {
        migrateLegacy(context)
        val raw = prefs(context).getString(KEY_ACCOUNTS, "[]").orEmpty()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val o = array.optJSONObject(i) ?: continue
                    val address = o.optString("address").trim()
                    if (address.isBlank()) continue
                    add(
                        Record(
                            key = address,
                            providerId = o.optString("providerId"),
                            providerLabel = o.optString("providerLabel").ifBlank { "a mailbox service" },
                            apiBase = o.optString("apiBase"),
                            webInbox = o.optString("webInbox"),
                            selfHosted = o.optBoolean("selfHosted", false),
                            id = o.optString("id"),
                            address = address,
                            password = o.optString("password"),
                            apiKey = o.optString("apiKey"),
                            createdAt = o.optLong("createdAt", 0L),
                            lastCheckedAt = o.optLong("lastCheckedAt", 0L),
                            wasAlive = o.optBoolean("wasAlive", true)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun find(context: Context, key: String): Record? = list(context).firstOrNull { it.key == key }

    fun selectedId(context: Context): String? =
        prefs(context).getString(KEY_SELECTED, null)?.takeIf { it.isNotBlank() }

    /**
     * The mailbox the screen acts on.
     *
     * Falls back to the newest record when the stored selection no longer exists, so a deleted
     * mailbox cannot leave the screen pointing at nothing - which is what made Refresh and Delete
     * silently inert before.
     */
    fun selected(context: Context): Record? {
        val all = list(context)
        if (all.isEmpty()) return null
        val id = selectedId(context)
        return all.firstOrNull { it.key == id } ?: all.first()
    }

    fun select(context: Context, key: String?) {
        prefs(context).edit().apply {
            if (key == null) remove(KEY_SELECTED) else putString(KEY_SELECTED, key)
        }.apply()
    }

    fun markChecked(context: Context, key: String, alive: Boolean, at: Long) {
        val updated = list(context).map {
            if (it.key == key) it.copy(lastCheckedAt = at, wasAlive = alive) else it
        }
        write(context, updated)
    }

    fun remove(context: Context, key: String) {
        write(context, list(context).filterNot { it.key == key })
        if (selectedId(context) == key) select(context, list(context).firstOrNull()?.key)
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_ACCOUNTS).remove(KEY_SELECTED).apply()
    }

    /** How many records to keep, so a screen used for testing cannot grow preferences forever. */
    const val MAX_RECORDS = 25

    private fun write(context: Context, records: List<Record>) {
        val json = JSONArray()
        records.forEach { record ->
            json.put(
                JSONObject().apply {
                    put("providerId", record.providerId)
                    put("providerLabel", record.providerLabel)
                    put("apiBase", record.apiBase)
                    put("webInbox", record.webInbox)
                    put("selfHosted", record.selfHosted)
                    put("id", record.id)
                    put("address", record.address)
                    put("password", record.password)
                    put("apiKey", record.apiKey)
                    put("createdAt", record.createdAt)
                    put("lastCheckedAt", record.lastCheckedAt)
                    put("wasAlive", record.wasAlive)
                }
            )
        }
        prefs(context).edit().putString(KEY_ACCOUNTS, json.toString()).apply()
    }

    private const val KEY_LEGACY = "mailboxes"
    @Volatile private var migrated = false

    /**
     * Bring forward the mailboxes the previous build stored, once.
     *
     * Those records carry an address, a server and an `expiresAt` that was hardcoded to thirty
     * days no matter which TTL was requested - so they outlived the real mailbox by weeks and the
     * screen would open on an address the server had already deleted, showing a 404. They are
     * converted into self-hosted records with no expiry claim at all; liveness is now something
     * Phormi asks the server about instead of something it stores.
     */
    private fun migrateLegacy(context: Context) {
        if (migrated) return
        synchronized(this) {
            if (migrated) return
            val prefs = prefs(context)
            val raw = prefs.getString(KEY_LEGACY, null)
            if (raw.isNullOrBlank()) {
                migrated = true
                return
            }
            val legacy = runCatching { JSONArray(raw) }.getOrNull()
            if (legacy == null || legacy.length() == 0) {
                prefs.edit().remove(KEY_LEGACY).apply()
                migrated = true
                return
            }
            val existing = prefs.getString(KEY_ACCOUNTS, null)
            if (existing.isNullOrBlank()) {
                val apiKey = prefs.getString(KEY_API_KEY, "").orEmpty()
                val json = JSONArray()
                for (i in 0 until legacy.length()) {
                    val o = legacy.optJSONObject(i) ?: continue
                    val address = o.optString("address").trim()
                    val server = o.optString("server").trim().ifBlank { prefs.getString(KEY_SERVER, "").orEmpty() }
                    if (address.isBlank()) continue
                    json.put(
                        JSONObject().apply {
                            put("providerId", PhormiDisposableEmailPolicy.SELF_HOSTED_ID)
                            put("providerLabel", "Your own server")
                            put("apiBase", server)
                            put("webInbox", server)
                            put("selfHosted", true)
                            put("id", "")
                            put("address", address)
                            put("password", "")
                            put("apiKey", apiKey)
                            put("createdAt", o.optLong("createdAt", 0L))
                            put("lastCheckedAt", 0L)
                            put("wasAlive", false)
                        }
                    )
                }
                if (json.length() > 0) prefs.edit().putString(KEY_ACCOUNTS, json.toString()).apply()
            }
            // The retired key held an `expiresAt` that was a guess rather than a fact. Nothing
            // reads it now, so it is removed rather than left to mislead anyone inspecting the
            // file into thinking those mailboxes are still alive.
            prefs.edit().remove(KEY_LEGACY).apply()
            migrated = true
        }
    }
}
