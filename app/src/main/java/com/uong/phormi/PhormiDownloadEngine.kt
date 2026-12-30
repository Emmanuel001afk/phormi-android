package com.uong.phormi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Call
import org.json.JSONArray
import org.json.JSONObject

/**
 * Browser download engine. Unlike Android DownloadManager, this owns the transfer loop so
 * Phormi can pause, resume from the existing byte position, preserve browser headers/cookies,
 * and keep one stable error state instead of repeatedly emitting the same error.
 */
object PhormiDownloadEngine {
    private const val PREFS = "phormi_downloads_v2"
    private const val KEY_ITEMS = "items"
    private val lock = Any()

    /**
     * The parsed download list, and the exact preferences string it was parsed from.
     *
     * Guarded by [lock]. A read hands back this list instead of parsing the history again; the
     * source string is compared by identity, because that instance only changes when the key is
     * written, and comparing a history-sized blob by value would cost roughly what parsing it
     * costs. Between writes the in-memory list is the live one and may be ahead of disk - see
     * [PhormiDownloadProgressPolicy] and [flush].
     */
    private var cachedRecords: List<Record>? = null
    private var cachedSource: String? = null

    /** When the snapshot was last written, and whether the in-memory list is ahead of it. Both guarded by [lock]. */
    private var lastSnapshotAt = 0L
    private var snapshotBehind = false

    private val webRequestHeaders = ConcurrentHashMap<String, Map<String, String>>()
    /** Credentials are deliberately memory-only and disappear when the process exits. */
    private val runtimeHeaders = ConcurrentHashMap<String, Map<String, String>>()

    enum class State { QUEUED, RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED }

    data class Item(
        val id: String,
        val title: String,
        val sourceUrl: String,
        val mimeType: String,
        val category: String,
        val state: State,
        val downloaded: Long,
        val total: Long,
        val localUri: String?,
        val error: String?,
        val createdAt: Long,
        val suggestedFileName: String = title
    )

    data class Record(
        val id: String,
        val title: String,
        val sourceUrl: String,
        val mimeType: String,
        val category: String,
        val headers: Map<String, String>,
        val state: State,
        val downloaded: Long,
        val total: Long,
        val localUri: String?,
        val error: String?,
        val createdAt: Long,
        val etag: String? = null,
        val lastModified: String? = null,
        val suggestedFileName: String = title
    )

    fun rememberWebRequestHeaders(url: String, headers: Map<String, String>?) {
        if (url.isBlank() || headers.isNullOrEmpty() || !PhormiDownloadRequestPolicy.isHttpUrl(url)) return
        val clean = headers.filterKeys { key ->
            key.isNotBlank() && !key.equals("Host", true) && !key.equals("Content-Length", true) &&
                !key.equals("Transfer-Encoding", true)
        }.filterValues { it.isNotBlank() }
        if (clean.isNotEmpty()) webRequestHeaders[normalizeSourceUrl(url)] = clean
    }

    private fun rememberedHeaders(url: String): Map<String, String> =
        webRequestHeaders.remove(normalizeSourceUrl(url)).orEmpty()

    internal fun headersForRequest(record: Record): Map<String, String> =
        runtimeHeaders[record.id]?.toMap() ?: record.headers

    internal fun forgetRuntimeHeaders(id: String) {
        runtimeHeaders.remove(id)
    }

    /**
     * Queue a download and report what became of the request.
     *
     * Every path out of this function is spoken aloud by the caller: an address the network
     * policy refuses and a file that is already on its way used to return silently, which
     * the browser then announced as "Download queued".
     */
    fun enqueue(
        context: Context,
        webView: WebView?,
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        userAgentOverride: String? = null,
        contentLength: Long = -1L
    ): PhormiDownloadQueuePolicy.Outcome {
        if (url.isBlank()) return PhormiDownloadQueuePolicy.Outcome.NotQueued("Cannot download this link")
        if (url.startsWith("blob:", true) || url.startsWith("data:", true)) {
            // blob: and data: have no HTTP transport. MainActivity's own saver keeps them and
            // reports for itself, so there is nothing left for the caller to say.
            return if (handToLocalDownload(context, url, contentDisposition, mimeType)) {
                PhormiDownloadQueuePolicy.Outcome.Delegated
            } else {
                PhormiDownloadQueuePolicy.Outcome.NotQueued("Cannot download this link")
            }
        }
        if (!PhormiDownloadRequestPolicy.isHttpUrl(url)) {
            return PhormiDownloadQueuePolicy.Outcome.NotQueued("Cannot download this link safely")
        }
        val browserPrefs = context.getSharedPreferences(PhormiBrowserPreferences.STORE, Context.MODE_PRIVATE)
        val cleartextReach = PhormiDownloadRequestPolicy.addressReach(
            url,
            browserPrefs.getStringSet(PhormiNetworkPolicy.KEY_CLEARTEXT_HOSTS, emptySet()).orEmpty(),
            browserPrefs.getBoolean(PhormiNetworkPolicy.KEY_ALLOW_LAN_HTTP, true)
        )
        if (!cleartextReach.allowed) return PhormiDownloadQueuePolicy.Outcome.Refused(cleartextReach.reason)
        val userAgent = userAgentOverride?.takeIf { it.isNotBlank() }
            ?: webView?.settings?.userAgentString?.takeIf { it.isNotBlank() }
            ?: WebSettings.getDefaultUserAgent(context)
        val referer = webView?.url?.takeIf { PhormiDownloadRequestPolicy.isHttpUrl(it) }
        runCatching { CookieManager.getInstance().flush() }
        // Never substitute referrer-page cookies for a destination URL without cookies.
        val cookies = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        val info = PhormiDownloadSupport.resolve(url, contentDisposition, mimeType, userAgent, referer, cookies)
        val sourceKey = normalizeSourceUrl(info.sourceUrl)
        val exactWebHeaders = rememberedHeaders(info.sourceUrl)
        val requestHeaders = PhormiDownloadRequestPolicy.initialHeaders(
            defaults = info.headers,
            observedForExactUrl = exactWebHeaders,
            destinationUrl = info.sourceUrl,
            destinationCookies = cookies
        )
        val persistentHeaders = PhormiDownloadRequestPolicy.headersForPersistence(requestHeaders)
        val id = UUID.randomUUID().toString()
        val record = Record(
            id = id,
            title = info.fileName,
            sourceUrl = sourceKey,
            mimeType = info.mimeType,
            category = info.category,
            headers = persistentHeaders,
            state = State.QUEUED,
            downloaded = 0L,
            total = contentLength.takeIf { it > 0L } ?: -1L,
            localUri = null,
            error = null,
            createdAt = System.currentTimeMillis(),
            suggestedFileName = info.suggestedFileName
        )
        // WebView download callbacks can arrive concurrently. Keep the duplicate check and
        // record creation in the same critical section so two callbacks cannot race past it.
        synchronized(lock) {
            val existingActive = records(context).firstOrNull {
                normalizeSourceUrl(it.sourceUrl) == sourceKey &&
                    it.state in setOf(State.QUEUED, State.RUNNING, State.PAUSED)
            }
            if (existingActive != null) {
                return PhormiDownloadQueuePolicy.Outcome.AlreadyDownloading(existingActive.title)
            }
            save(context, record)
            runtimeHeaders[id] = requestHeaders
        }
        start(context, ACTION_ENQUEUE, id)
        return PhormiDownloadQueuePolicy.Outcome.Queued
    }

    /**
     * Hand stranded records back to the transfer service, and report how many that was.
     *
     * Android does not always restart a sticky foreground service after the process dies,
     * and a record left claiming an active transfer would otherwise sit on the Downloads
     * screen as a progress bar that never moves while the browser badge keeps counting it.
     * Resume is a Range request against the partial file, so re-attaching costs no
     * re-downloaded bytes. Called from a foreground screen only: starting a foreground
     * service is refused from the background on Android 12+, and [start] would then have to
     * mark the record failed.
     */
    fun reconcileInterrupted(context: Context): Int {
        val serviceLive = PhormiDownloadService.isLive
        val stranded = records(context).filter { PhormiDownloadResumePolicy.isStranded(it.state.name, serviceLive) }
        stranded.forEach { start(context, ACTION_ENQUEUE, it.id) }
        return stranded.size
    }

    fun items(context: Context): List<Item> = records(context).map {
        Item(it.id, it.title, it.sourceUrl, it.mimeType, it.category, it.state, it.downloaded, it.total, it.localUri, it.error, it.createdAt, it.suggestedFileName)
    }.sortedByDescending { it.createdAt }

    fun pause(context: Context, id: String) {
        val current = record(context, id) ?: return
        if (current.state !in setOf(State.QUEUED, State.RUNNING)) return
        updateState(context, id, State.PAUSED, null)
        start(context, ACTION_PAUSE, id)
    }

    fun resume(context: Context, id: String) {
        val current = record(context, id) ?: return
        if (current.state !in setOf(State.PAUSED, State.QUEUED, State.FAILED)) return
        updateState(context, id, State.QUEUED, null)
        start(context, ACTION_RESUME, id)
    }
    fun cancel(context: Context, id: String) {
        val current = record(context, id) ?: return
        if (current.state !in setOf(State.QUEUED, State.RUNNING, State.PAUSED, State.FAILED)) return
        // Cancellation is terminal but intentionally keeps the row until the user presses
        // Delete, matching the browser download workflow.
        updateState(context, id, State.CANCELLED, "Download cancelled")
        start(context, ACTION_CANCEL, id)
    }

    @android.annotation.SuppressLint("NewApi")
    fun delete(context: Context, id: String) {
        val existing = record(context, id)
        val localUri = existing?.localUri?.takeIf { it.isNotBlank() }

        // Delete the actual MediaStore/file entry first. Do not treat a zero-row delete
        // as success: the visible row must not disappear while the physical file remains.
        localUri?.let { uriString ->
            runCatching {
                val uri = Uri.parse(uriString)
                val removed = if (uri.scheme == "content") {
                    context.contentResolver.delete(uri, null, null)
                } else {
                    if (uri.path?.let { java.io.File(it).delete() } == true) 1 else 0
                }
                if (removed <= 0 && uri.scheme == "content" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    uri.path?.let { path ->
                        val idPart = path.substringAfterLast('/').toLongOrNull()
                        if (idPart != null) {
                            runCatching {
                                context.contentResolver.delete(
                                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                    MediaStore.Downloads._ID + " = ?",
                                    arrayOf(idPart.toString())
                                )
                            }
                        }
                    }
                }
            }
        }

        // Older Phormi builds used Android DownloadManager. If the same local URI is still
        // registered there, remove that record too; otherwise it gets re-imported on refresh.
        runCatching {
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
            manager.query(android.app.DownloadManager.Query()).use { cursor ->
                val idCol = cursor.getColumnIndex(android.app.DownloadManager.COLUMN_ID)
                val uriCol = cursor.getColumnIndex(android.app.DownloadManager.COLUMN_LOCAL_URI)
                if (idCol >= 0) {
                    while (cursor.moveToNext()) {
                        val legacyId = cursor.getLong(idCol)
                        val legacyUri = if (uriCol >= 0) cursor.getString(uriCol) else null
                        if (!localUri.isNullOrBlank() && legacyUri == localUri) {
                            manager.remove(legacyId)
                        }
                    }
                }
            }
        }

        remove(context, id)
        forgetRuntimeHeaders(id)
    }

    fun record(context: Context, id: String): Record? = records(context).firstOrNull { it.id == id }

    private fun normalizeSourceUrl(value: String): String =
        runCatching { Uri.parse(value).buildUpon().fragment(null).build().toString() }
            .getOrDefault(value.trim())


    private fun start(context: Context, action: String, id: String) {
        if (PhormiDownloadService.dispatch(action, id)) return
        val intent = Intent(context, PhormiDownloadService::class.java).apply {
            this.action = action
            putExtra(EXTRA_ID, id)
        }
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (e: Exception) {
            if (action == ACTION_ENQUEUE || action == ACTION_RESUME) {
                updateState(context, id, State.FAILED, "Download service could not start")
            }
        }
    }

    /**
     * Hand a blob:/data: download to the browser's own saver.
     *
     * This used to reach `startDownload` by reflection on a three-argument signature. That
     * signature does not exist: the function takes six parameters with defaults, which
     * Kotlin compiles to one full-arity method plus a synthetic bridge, so the lookup threw
     * and `runCatching` swallowed it - the branch reported nothing and saved nothing.
     */
    private fun handToLocalDownload(context: Context, url: String, cd: String?, mime: String?): Boolean {
        val activity = context as? MainActivity ?: return false
        return runCatching { activity.startLocalDownload(url, cd, mime) }.isSuccess
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun records(context: Context): List<Record> = synchronized(lock) { loadLocked(context) }

    /**
     * The download list, parsed at most once per stored snapshot. Callers hold [lock].
     *
     * Only this engine writes the key, so the cached list stays the live one until something
     * writes it again - including the progress reports that are waiting for the heartbeat in
     * [PhormiDownloadProgressPolicy].
     */
    private fun loadLocked(context: Context): List<Record> {
        val stored = prefs(context).getString(KEY_ITEMS, "[]") ?: "[]"
        val cached = cachedRecords
        if (cached != null && stored === cachedSource) return cached
        val array = runCatching { JSONArray(stored) }.getOrElse { JSONArray() }
        val out = mutableListOf<Record>()
        var hadPersistedSecrets = false
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val storedHeaders = mutableMapOf<String, String>()
            val h = o.optJSONObject("headers")
            if (h != null) h.keys().forEach { key -> storedHeaders[key] = h.optString(key) }
            val headers = PhormiDownloadRequestPolicy.headersForPersistence(storedHeaders)
            if (headers != storedHeaders) hadPersistedSecrets = true
            val state = runCatching { State.valueOf(o.optString("state", State.FAILED.name)) }.getOrDefault(State.FAILED)
            out += Record(
                id = o.optString("id"),
                title = o.optString("title", "Download"),
                sourceUrl = o.optString("sourceUrl"),
                mimeType = o.optString("mimeType", "application/octet-stream"),
                category = o.optString("category", "Other"),
                headers = headers,
                state = state,
                downloaded = o.optLong("downloaded", 0L),
                total = o.optLong("total", -1L),
                localUri = o.optString("localUri").takeIf { it.isNotBlank() },
                error = o.optString("error").takeIf { it.isNotBlank() },
                createdAt = o.optLong("createdAt", 0L),
                etag = o.optString("etag").takeIf { it.isNotBlank() },
                lastModified = o.optString("lastModified").takeIf { it.isNotBlank() },
                suggestedFileName = o.optString("suggestedFileName").takeIf { it.isNotBlank() }
                    ?: PhormiDownloadSupport.recoverSuggestedName(
                        o.optString("title", "Download"), o.optString("sourceUrl"))
                    ?: o.optString("title", "Download")
            )
        }
        val result = out.filter { it.id.isNotBlank() }
        return if (hadPersistedSecrets) {
            // A credential an older build persisted is stripped on the way in and the cleaned
            // list goes straight back to disk. That write is never throttled.
            writeLocked(context, result)
            result
        } else {
            cachedRecords = result
            cachedSource = stored
            result
        }
    }

    /** Add or replace one row, durably. */
    internal fun save(context: Context, record: Record) {
        store(context, record, PhormiDownloadProgressPolicy.Change.OUTCOME)
    }

    internal fun remove(context: Context, id: String) = synchronized(lock) {
        writeLocked(context, loadLocked(context).filterNot { it.id == id })
    }

    /**
     * Put the snapshot on disk if the in-memory list is ahead of it.
     *
     * Progress reports wait for the heartbeat on purpose, so the moments that are about to stop
     * watching - the transfer service going away - flush first. A killed process is not covered
     * and does not need to be: resume reads the length of the partial file, not this snapshot.
     */
    internal fun flush(context: Context) {
        synchronized(lock) {
            if (!snapshotBehind) return
            val list = cachedRecords ?: return
            writeLocked(context, list)
        }
    }

    /**
     * Replace one row in the in-memory list, then write the snapshot only if this is a change
     * disk cannot wait for.
     */
    private fun store(context: Context, record: Record, change: PhormiDownloadProgressPolicy.Change) {
        synchronized(lock) {
            val list = loadLocked(context).toMutableList()
            val index = list.indexOfFirst { it.id == record.id }
            if (index >= 0) list[index] = record else list += record
            cachedRecords = list
            val now = System.currentTimeMillis()
            if (PhormiDownloadProgressPolicy.mustWriteNow(change, lastSnapshotAt, now)) {
                writeLocked(context, list)
            } else {
                snapshotBehind = true
            }
        }
    }

    /**
     * Serialize [list] into the preferences snapshot. Callers hold [lock], and this is the only
     * place the key is written.
     *
     * `apply()` keeps the disk part off this thread; the serialized string becomes the cache's
     * source immediately, because that is the instance a later read gets back. Any write re-arms
     * the progress heartbeat, since it carries the latest progress with it.
     */
    private fun writeLocked(context: Context, list: List<Record>) {
        val array = JSONArray()
        list.forEach { r ->
            val headers = JSONObject()
            PhormiDownloadRequestPolicy.headersForPersistence(r.headers).forEach { (k, v) -> headers.put(k, v) }
            array.put(JSONObject()
                .put("id", r.id)
                .put("title", r.title)
                .put("suggestedFileName", r.suggestedFileName)
                .put("sourceUrl", r.sourceUrl)
                .put("mimeType", r.mimeType)
                .put("category", r.category)
                .put("headers", headers)
                .put("state", r.state.name)
                .put("downloaded", r.downloaded)
                .put("total", r.total)
                .put("localUri", r.localUri ?: "")
                .put("error", r.error ?: "")
                .put("createdAt", r.createdAt)
                .put("etag", r.etag ?: "")
                .put("lastModified", r.lastModified ?: ""))
        }
        val snapshot = array.toString()
        prefs(context).edit().putString(KEY_ITEMS, snapshot).apply()
        cachedRecords = list
        cachedSource = snapshot
        lastSnapshotAt = System.currentTimeMillis()
        snapshotBehind = false
    }

    internal fun updateState(context: Context, id: String, state: State, error: String? = null) {
        mutate(context, id, PhormiDownloadProgressPolicy.Change.OUTCOME) { current ->
            current.copy(state = state, error = error)
        }
        if (state == State.COMPLETED || state == State.CANCELLED) forgetRuntimeHeaders(id)
    }

    /**
     * Report the bytes moved so far.
     *
     * This is display state: the Downloads screen, the browser badge and the transfer
     * notification all read the in-memory list, so the numbers still move on every tick, while
     * disk sees them on the heartbeat in [PhormiDownloadProgressPolicy] instead of on every tick.
     */
    internal fun updateProgress(context: Context, id: String, downloaded: Long, total: Long) {
        mutate(context, id, PhormiDownloadProgressPolicy.Change.PROGRESS) { current ->
            current.copy(downloaded = downloaded, total = total, error = null)
        }
    }

    internal fun updateUri(context: Context, id: String, uri: String, total: Long) {
        mutate(context, id, PhormiDownloadProgressPolicy.Change.OUTCOME) { current ->
            current.copy(localUri = uri, total = total)
        }
    }

    internal fun updateValidators(context: Context, id: String, etag: String?, lastModified: String?) {
        if (etag.isNullOrBlank() && lastModified.isNullOrBlank()) return
        mutate(context, id, PhormiDownloadProgressPolicy.Change.OUTCOME) { current ->
            current.copy(
                etag = etag?.takeIf { it.isNotBlank() } ?: current.etag,
                lastModified = lastModified?.takeIf { it.isNotBlank() } ?: current.lastModified
            )
        }
    }

    /**
     * Change one row under a single lock acquisition.
     *
     * The old shape read the row and then saved it, which took the lock twice and parsed the
     * whole history twice for every progress tick - while the UI thread waits on that same lock
     * for the badge and for the Downloads screen's poll.
     */
    private fun mutate(
        context: Context,
        id: String,
        change: PhormiDownloadProgressPolicy.Change,
        transform: (Record) -> Record
    ) {
        synchronized(lock) {
            val current = loadLocked(context).firstOrNull { it.id == id } ?: return
            store(context, transform(current), change)
        }
    }


    /** Register a download completed by a browser-native source such as blob: or data:.
     * These sources cannot be fetched by OkHttp, but they must still appear in the same
     * Downloads list and use the same completed/open/delete lifecycle.
     */
    internal fun recordExternalCompleted(
        context: Context,
        sourceUrl: String,
        title: String,
        mimeType: String,
        category: String,
        localUri: String,
        total: Long,
        suggestedFileName: String = title
    ) {
        val sourceKey = runCatching {
            if (sourceUrl.length <= 2048) normalizeSourceUrl(sourceUrl)
            else "phormi-data:" + java.security.MessageDigest.getInstance("SHA-256")
                .digest(sourceUrl.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }.getOrElse { "phormi-external:" + sourceUrl.hashCode() }
        synchronized(lock) {
            // Every saved copy has its own destination, even if the page reuses the URL.
            save(context, Record(
                id = UUID.randomUUID().toString(),
                title = title,
                sourceUrl = sourceKey,
                mimeType = mimeType.ifBlank { "application/octet-stream" },
                category = category,
                headers = emptyMap(),
                state = State.COMPLETED,
                downloaded = total.coerceAtLeast(0L),
                total = total.coerceAtLeast(0L),
                localUri = localUri,
                error = null,
                createdAt = System.currentTimeMillis(),
                suggestedFileName = suggestedFileName
            ))
        }
    }

    const val ACTION_ENQUEUE = "com.uong.phormi.download.ENQUEUE"
    const val ACTION_PAUSE = "com.uong.phormi.download.PAUSE"
    const val ACTION_RESUME = "com.uong.phormi.download.RESUME"
    const val ACTION_CANCEL = "com.uong.phormi.download.CANCEL"
    const val EXTRA_ID = "download_id"
}

class PhormiDownloadService : Service() {
    companion object {
        private var live: PhormiDownloadService? = null
        private const val CHANNEL_ID = "phormi_downloads"
        private const val NOTIFICATION_ID = 4417
        private const val MAX_HTTP_REDIRECTS = 10

        fun dispatch(action: String, id: String): Boolean {
            val service = live ?: return false
            service.handleControl(action, id)
            return true
        }

        /**
         * Whether a transfer worker can exist in this process. Read-only: unlike [dispatch]
         * it performs nothing, so a caller can ask before deciding to hand work over.
         */
        val isLive: Boolean get() = live != null
    }

    private val executor = Executors.newCachedThreadPool()
    private val running = ConcurrentHashMap<String, Boolean>()
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val httpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private enum class Control { NONE, PAUSE, CANCEL }
    private val cancelSignals = ConcurrentHashMap<String, Control>()


    override fun onCreate() {
        super.onCreate()
        live = this
        createChannel()
        startForeground(NOTIFICATION_ID, notification("Phormi downloads", "Preparing download…", 0, false))
        // Reconnect persisted queued/running records if Android recreates the service. This is
        // the missing bridge that keeps the Downloads screen and the real transfer lifecycle in sync.
        PhormiDownloadEngine.items(this)
            .filter { it.state == PhormiDownloadEngine.State.QUEUED || it.state == PhormiDownloadEngine.State.RUNNING }
            .forEach { launch(it.id) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(PhormiDownloadEngine.EXTRA_ID)
        if (!id.isNullOrBlank()) handleControl(intent?.action.orEmpty(), id)
        return START_STICKY
    }

    private fun handleControl(action: String, id: String) {
        when (action) {
            PhormiDownloadEngine.ACTION_ENQUEUE -> launch(id)
            PhormiDownloadEngine.ACTION_PAUSE -> pause(id)
            PhormiDownloadEngine.ACTION_RESUME -> resume(id)
            PhormiDownloadEngine.ACTION_CANCEL -> cancel(id)
        }
        refreshNotification()
    }

    private fun launch(id: String) {
        if (running.putIfAbsent(id, true) != null) return
        cancelSignals[id] = Control.NONE
        PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.QUEUED, null)
        executor.execute {
            try {
                download(id)
            } finally {
                running.remove(id)
                if (cancelSignals[id] != Control.CANCEL) cancelSignals.remove(id)
                refreshNotification()
                maybeStop()
            }
        }
    }

    private fun pause(id: String) {
        cancelSignals[id] = Control.PAUSE
        activeCalls[id]?.cancel()
        if (!running.containsKey(id)) PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.PAUSED, null)
    }

    private fun resume(id: String) {
        cancelSignals[id] = Control.NONE
        if (!running.containsKey(id)) {
            launch(id)
            return
        }
        // If the transfer is still unwinding a user-requested pause, let that same worker
        // continue instead of starting a second worker or making the user wait/retry.
        PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.QUEUED, null)
    }

    private fun cancel(id: String) {
        cancelSignals[id] = Control.CANCEL
        activeCalls[id]?.cancel()
        val record = PhormiDownloadEngine.record(this, id)
        if (record != null) {
            // If there is no active worker, remove the file immediately. If a worker is still
            // writing, the CancelException path deletes it after the stream closes.
            if (!running.containsKey(id)) record.localUri?.let { deleteUri(it) }
            PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.CANCELLED, "Download cancelled")
        }
    }

    private fun download(id: String) {
        var attempts = 0
        var cleanRestarts = 0
        while (true) {
            val record = PhormiDownloadEngine.record(this, id) ?: return
            when (cancelSignals[id]) {
                Control.CANCEL -> return
                Control.PAUSE -> {
                    PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.PAUSED, null)
                    return
                }
                else -> Unit
            }
            PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.RUNNING, null)
            try {
                val result = performRequest(record, cleanRestarts)
                if (result) return
            } catch (paused: PauseException) {
                if (cancelSignals[id] == Control.CANCEL) return
                PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.PAUSED, null)
                return
            } catch (cancelled: CancelException) {
                val current = PhormiDownloadEngine.record(this, id)
                if (current != null) {
                    current.localUri?.let { deleteUri(it) }
                    PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.CANCELLED, "Download cancelled")
                }
                return
            } catch (_: CleanRestartException) {
                if (!PhormiDownloadResumePolicy.mayRestart(cleanRestarts)) {
                    PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.FAILED,
                        "Server returned an invalid byte range after a clean restart")
                    return
                }
                cleanRestarts++
                continue
            } catch (http: HttpFailure) {
                if (cancelSignals[id] == Control.CANCEL) return
                if (http.code == 429 || http.code in 500..599) {
                    attempts++
                    if (attempts <= 3) {
                        Thread.sleep((attempts * 2000L).coerceAtMost(8000L))
                        continue
                    }
                }
                PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.FAILED, humanHttpError(http.code))
                PhormiNotificationManager.post(this, PhormiNotificationManager.CHANNEL_DOWNLOADS, 6000 + id.hashCode(), "Download failed", humanHttpError(http.code), Intent(this, DownloadsActivity::class.java))
                return
            } catch (network: IOException) {
                if (cancelSignals[id] == Control.CANCEL) return
                if (cancelSignals[id] == Control.PAUSE) {
                    PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.PAUSED, null)
                    return
                }
                // A cancellation caused by Pause followed immediately by Resume is a control
                // transition, not a network failure. Retry the same byte range immediately.
                if (activeCalls[id]?.isCanceled() == true && cancelSignals[id] == Control.NONE) {
                    continue
                }
                // Not every I/O failure is a dropped connection. A full disk, an unwritable
                // Downloads folder and a redirect loop cannot be waited out: retrying them
                // every three seconds keeps a foreground service alive for a transfer that
                // is already over, and tells the user the network is the problem.
                val permanent = PhormiDownloadFailurePolicy.classify(network)
                if (permanent != null) {
                    PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.FAILED, permanent.reason)
                    PhormiNotificationManager.post(this, PhormiNotificationManager.CHANNEL_DOWNLOADS, 6000 + id.hashCode(), "Download failed", permanent.reason, Intent(this, DownloadsActivity::class.java))
                    return
                }
                // A broken mobile/Wi-Fi connection is not a permanent failure. Keep the row in
                // a waiting state and retry quietly until the user pauses or cancels it.
                attempts = 0
                PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.QUEUED, "Waiting for connection…")
                Thread.sleep(3000L)
            } catch (t: Throwable) {
                PhormiDownloadEngine.updateState(this, id, PhormiDownloadEngine.State.FAILED, t.message ?: "Download failed")
                PhormiNotificationManager.post(this, PhormiNotificationManager.CHANNEL_DOWNLOADS, 6000 + id.hashCode(), "Download failed", t.message ?: "Download failed", Intent(this, DownloadsActivity::class.java))
                return
            }
        }
    }

    private fun downloadAddressReach(url: String): PhormiNetworkPolicy.Reach {
        val browserPrefs = getSharedPreferences(PhormiBrowserPreferences.STORE, Context.MODE_PRIVATE)
        return PhormiDownloadRequestPolicy.addressReach(
            url,
            browserPrefs.getStringSet(PhormiNetworkPolicy.KEY_CLEARTEXT_HOSTS, emptySet()).orEmpty(),
            browserPrefs.getBoolean(PhormiNetworkPolicy.KEY_ALLOW_LAN_HTTP, true)
        )
    }

    private fun performRequest(record: PhormiDownloadEngine.Record, cleanRestartsUsed: Int): Boolean {
        when (cancelSignals[record.id]) {
            Control.CANCEL -> throw CancelException()
            Control.PAUSE -> throw PauseException()
            else -> Unit
        }
        val destinationReach = downloadAddressReach(record.sourceUrl)
        if (!destinationReach.allowed) throw DownloadPolicyException("Download blocked: ${destinationReach.reason}")
        // The on-disk partial length is authoritative: persisted progress may be ahead
        // of buffered bytes if Android killed the process during a write.
        val hasPartialFile = !record.localUri.isNullOrBlank()
        val existing = PhormiDownloadResumePolicy.resumeOffset(
            persistedProgress = record.downloaded,
            actualFileLength = if (hasPartialFile) localByteLength(record.localUri) else null,
            hasPartialFile = hasPartialFile
        )
        val requestBuilder = Request.Builder().url(record.sourceUrl).get()
        PhormiDownloadEngine.headersForRequest(record).forEach { (key, value) ->
            if (key.isNotBlank() && value.isNotBlank()) requestBuilder.header(key, value)
        }
        requestBuilder.header("Accept", "*/*")
        requestBuilder.header("Accept-Language", java.util.Locale.getDefault().toLanguageTag() + ",en;q=0.8")
        requestBuilder.header("Accept-Encoding", "identity")
        if (existing > 0L) {
            requestBuilder.header("Range", "bytes=$existing-")
            record.etag?.takeIf { it.isNotBlank() }?.let { requestBuilder.header("If-Range", it) }
                ?: record.lastModified?.takeIf { it.isNotBlank() }?.let { requestBuilder.header("If-Range", it) }
        }

        try {
            executeWithSafeRedirects(record.id, requestBuilder.build()).use { response ->
                val code = response.code
                val contentRange = response.header("Content-Range")
                val rangeStart = contentRange
                    ?.substringAfter("bytes ", "")
                    ?.substringBefore("-")
                    ?.toLongOrNull()
                when (PhormiDownloadResumePolicy.responseAction(existing, code, rangeStart, cleanRestartsUsed)) {
                    PhormiDownloadResumePolicy.ResponseAction.CLEAN_RESTART -> {
                        clearPartialFile(record.localUri)
                        PhormiDownloadEngine.updateProgress(this, record.id, 0L, -1L)
                        throw CleanRestartException()
                    }
                    PhormiDownloadResumePolicy.ResponseAction.FAIL -> {
                        if (code == 416) throw HttpFailure(code)
                        throw InvalidPartialResponseException("Server returned an invalid Content-Range")
                    }
                    PhormiDownloadResumePolicy.ResponseAction.ACCEPT -> Unit
                }
                if (!response.isSuccessful) throw HttpFailure(code)
                val body = response.body ?: throw IOException("Server returned an empty download")
                val append = existing > 0L && code == 206 && rangeStart == existing
                val rangeTotal = contentRange?.substringAfter("/", "")?.toLongOrNull()
                val bodyLength = body.contentLength()
                val total = when {
                    code == 206 && rangeTotal != null -> rangeTotal
                    code == 206 && bodyLength >= 0L -> existing + bodyLength
                    bodyLength >= 0L -> bodyLength
                    else -> record.total
                }
                PhormiDownloadEngine.updateValidators(
                    this,
                    record.id,
                    response.header("ETag"),
                    response.header("Last-Modified")
                )
                val actualStart = if (append) existing else 0L
                if (!append && existing > 0L) {
                    PhormiDownloadEngine.updateProgress(this, record.id, 0L, total)
                }

                val uri = ensureDestination(record, actualStart == 0L)
                    ?: throw IOException("Could not create the Downloads file")
                PhormiDownloadEngine.updateUri(this, record.id, uri, total)

                body.byteStream().buffered().use { input ->
                    val output = openOutput(uri, append)
                    output.use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var downloaded = actualStart
                        var lastReport = System.currentTimeMillis()
                        while (true) {
                            when (cancelSignals[record.id]) {
                                Control.CANCEL -> throw CancelException()
                                Control.PAUSE -> throw PauseException()
                                else -> Unit
                            }
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            out.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastReport >= PhormiDownloadProgressPolicy.TICK_MS) {
                                lastReport = now
                                PhormiDownloadEngine.updateProgress(this, record.id, downloaded, total)
                                refreshNotification()
                            }
                        }
                        out.flush()
                        PhormiDownloadEngine.updateProgress(this, record.id, downloaded, total)
                        if (total > 0L && downloaded < total) {
                            throw IOException("Connection ended before the file was complete")
                        }
                        publish(uri)
                        PhormiDownloadEngine.updateState(this, record.id, PhormiDownloadEngine.State.COMPLETED, null)
                        PhormiNotificationManager.post(this, PhormiNotificationManager.CHANNEL_DOWNLOADS, 5000 + record.id.hashCode(), "Download complete", record.title, Intent(this, DownloadsActivity::class.java))
                        return true
                    }
                }
            }
        } finally {
            activeCalls.remove(record.id)
        }
    }

    private fun executeWithSafeRedirects(id: String, initialRequest: Request): okhttp3.Response {
        var request = initialRequest
        for (redirectCount in 0..MAX_HTTP_REDIRECTS) {
            when (cancelSignals[id]) {
                Control.CANCEL -> throw CancelException()
                Control.PAUSE -> throw PauseException()
                else -> Unit
            }
            val call = httpClient.newCall(request)
            activeCalls[id] = call
            val response = call.execute()
            if (!PhormiDownloadRequestPolicy.isRedirectCode(response.code) || redirectCount == MAX_HTTP_REDIRECTS) {
                return response
            }
            val nextUrl = PhormiDownloadRequestPolicy.resolveRedirect(request.url.toString(), response.header("Location"))
                ?: return response
            val nextReach = downloadAddressReach(nextUrl)
            if (!nextReach.allowed) {
                response.close()
                throw DownloadPolicyException("Download redirect blocked: ${nextReach.reason}")
            }
            val headers = request.headers.names().associateWith { name -> request.header(name).orEmpty() }
            val safeHeaders = PhormiDownloadRequestPolicy.headersForRedirect(
                request.url.toString(), nextUrl, headers
            )
            response.close()
            activeCalls.remove(id, call)
            request = Request.Builder().url(nextUrl).get().apply {
                safeHeaders.forEach { (name, value) -> header(name, value) }
            }.build()
        }
        throw IOException("Too many download redirects")
    }

    private fun clearPartialFile(uriString: String?) {
        if (uriString.isNullOrBlank()) return
        try {
            openOutput(uriString, append = false).use { it.flush() }
        } catch (error: Exception) {
            throw InvalidPartialFileException(error)
        }
    }

    private fun localByteLength(uriString: String?): Long {
        if (uriString.isNullOrBlank()) return 0L
        return runCatching {
            val uri = Uri.parse(uriString)
            if (uri.scheme == "file") {
                uri.path?.let { File(it).length() } ?: 0L
            } else {
                contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length.coerceAtLeast(0L) } ?: 0L
            }
        }.getOrDefault(0L)
    }

    private fun ensureDestination(record: PhormiDownloadEngine.Record, truncate: Boolean): String? {
        if (!truncate && !record.localUri.isNullOrBlank()) return record.localUri
        if (!record.localUri.isNullOrBlank()) return record.localUri
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, record.title)
                put(MediaStore.Downloads.MIME_TYPE, record.mimeType.ifBlank { "application/octet-stream" })
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            return uri?.toString()
        }
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dir.exists()) dir.mkdirs()
        // From Android 10 the name goes to MediaStore, which resolves a collision itself.
        // Here the engine writes into the public folder directly, so a name that is already
        // taken would truncate a file the user did not ask to replace.
        val name = PhormiDownloadNamingPolicy.uniqueFileName(
            record.title,
            PhormiDownloadNamingPolicy.takenAmong(dir.list()?.toList().orEmpty())
        ) ?: return null
        return File(dir, name).toURI().toString()
    }

    private fun openOutput(uriString: String, append: Boolean): java.io.OutputStream {
        val uri = Uri.parse(uriString)
        if (uri.scheme == "content") {
            return contentResolver.openOutputStream(uri, if (append) "wa" else "w")
                ?: throw IOException("Could not open download")
        }
        val path = uri.path ?: throw IOException("Invalid download path")
        val file = File(path)
        if (!file.parentFile.exists()) file.parentFile.mkdirs()
        return FileOutputStream(file, append)
    }

    private fun publish(uriString: String) {
        val uri = Uri.parse(uriString)
        if (uri.scheme == "content" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            contentResolver.update(uri, values, null, null)
        } else if (uri.scheme == "file") {
            val path = uri.path ?: return
            android.media.MediaScannerConnection.scanFile(this, arrayOf(path), null, null)
        }
    }

    private fun deleteUri(uriString: String) {
        runCatching {
            val uri = Uri.parse(uriString)
            if (uri.scheme == "content") contentResolver.delete(uri, null, null)
            else uri.path?.let { File(it).delete() }
        }
    }

    private fun acceptFor(mime: String): String = when {
        mime.startsWith("video/") -> "video/*,*/*;q=0.8"
        mime.startsWith("audio/") -> "audio/*,*/*;q=0.8"
        mime.startsWith("image/") -> "image/*,*/*;q=0.8"
        mime == "application/pdf" -> "application/pdf,*/*;q=0.8"
        else -> "*/*"
    }

    private fun humanHttpError(code: Int): String = when (code) {
        400 -> "Server rejected the download (HTTP 400 Bad Request)"
        401 -> "Download requires authentication (HTTP 401 Unauthorized)"
        403 -> "Server refused the download (HTTP 403 Forbidden)"
        404 -> "File was not found (HTTP 404 Not Found)"
        408 -> "Server timed out (HTTP 408 Request Timeout)"
        409 -> "Server rejected the request (HTTP 409 Conflict)"
        410 -> "File is no longer available (HTTP 410 Gone)"
        429 -> "Server rate-limited the download (HTTP 429 Too Many Requests)"
        500 -> "Server error (HTTP 500 Internal Server Error)"
        502 -> "Gateway error (HTTP 502 Bad Gateway)"
        503 -> "Server is temporarily unavailable (HTTP 503 Service Unavailable)"
        504 -> "Gateway timed out (HTTP 504 Gateway Timeout)"
        else -> if (code in 400..499) "Server rejected the download (HTTP $code Client Error)" else "Server error (HTTP $code)"
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun notification(title: String, text: String, progress: Int, indeterminate: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, DownloadsActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else Notification.Builder(this)
        return builder.setSmallIcon(R.drawable.ic_phormi_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress.coerceIn(0, 100), indeterminate)
            .build()
    }

    private fun refreshNotification() {
        val active = PhormiDownloadEngine.items(this).filter { it.state == PhormiDownloadEngine.State.RUNNING || it.state == PhormiDownloadEngine.State.QUEUED }
        if (active.isEmpty()) return
        val first = active.first()
        val percent = if (first.total > 0L) ((first.downloaded * 100L) / first.total).toInt() else 0
        val text = if (first.total > 0L) "$percent% · ${formatBytes(first.downloaded)} of ${formatBytes(first.total)}" else "${formatBytes(first.downloaded)} downloaded"
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(first.title, text, percent, first.total <= 0L))
    }

    private fun maybeStop() {
        val active = PhormiDownloadEngine.items(this).any { it.state == PhormiDownloadEngine.State.RUNNING || it.state == PhormiDownloadEngine.State.QUEUED }
        if (!active) {
            // Nothing is transferring any more, so the snapshot should not be left behind the
            // in-memory list when the service goes away.
            PhormiDownloadEngine.flush(this)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun formatBytes(value: Long): String = when {
        value < 1024 -> "$value B"
        value < 1024 * 1024 -> "${value / 1024} KB"
        value < 1024 * 1024 * 1024 -> "${value / (1024 * 1024)} MB"
        else -> "${value / (1024 * 1024 * 1024)} GB"
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        PhormiDownloadEngine.items(this).filter { it.state == PhormiDownloadEngine.State.RUNNING || it.state == PhormiDownloadEngine.State.QUEUED }
            .forEach { PhormiDownloadEngine.updateState(this, it.id, PhormiDownloadEngine.State.PAUSED, "Paused by Android after the background transfer time limit") }
        stopSelf(startId)
    }

    override fun onDestroy() {
        if (live === this) live = null
        // The last progress reports may still be waiting for the heartbeat.
        PhormiDownloadEngine.flush(this)
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private class PauseException : Exception()
    private class CancelException : Exception()
    private class CleanRestartException : Exception()
    private class InvalidPartialResponseException(message: String) : Exception(message)
    private class InvalidPartialFileException(cause: Throwable) : Exception("Could not clear an invalid partial download", cause)
    private class DownloadPolicyException(message: String) : Exception(message)
    private class HttpFailure(val code: Int) : Exception()
}
