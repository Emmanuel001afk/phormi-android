package com.uong.phormi

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.WebView
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.Executors
import java.io.File
import java.io.OutputStream
import java.util.UUID

/** A bounded, asynchronous transfer from the WebView which owns the blob URL. */
internal class PhormiBlobDownload(
    private val context: Context,
    private val webView: WebView,
    private val url: String,
    private val disposition: String?,
    private val suggestedMime: String?,
    private val onDone: (String?) -> Unit
) {
    private val stateName = "PhormiBlob_" + UUID.randomUUID().toString().replace("-", "")
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var uri: Uri? = null
    private var file: File? = null
    private var output: OutputStream? = null
    private var name = ""
    private var suggestedFileName = ""
    private var mime = "application/octet-stream"
    private var expected = -1L
    private var written = 0L
    private var ended = false
    private var lastActivity = android.os.SystemClock.elapsedRealtime()

    private val watchdog = object : Runnable {
        override fun run() {
            val idle = synchronized(this@PhormiBlobDownload) {
                android.os.SystemClock.elapsedRealtime() - lastActivity
            }
            if (idle >= TIMEOUT_MS) abort("Download timed out")
            else handler.postDelayed(this, TIMEOUT_MS - idle)
        }
    }

    fun start() {
        handler.postDelayed(watchdog, TIMEOUT_MS)
        // evaluateJavascript does not await Promises. Keep the asynchronous result in the
        // page and poll it in bounded chunks instead of returning a Promise or a whole file.
        val script = """(function() {
            const state = window[${JSONObject.quote(stateName)}] = { status: 'pending' };
            state.next = function() {
                state.status = 'pending'; delete state.data;
                const reader = new FileReader();
                reader.onload = function() {
                    state.data = reader.result.split(',')[1];
                    state.status = 'chunk';
                };
                reader.onerror = function() { state.error = 'Could not read file'; state.status = 'error'; };
                reader.readAsDataURL(state.blob.slice(state.offset, state.offset + $CHUNK_BYTES));
                state.offset += $CHUNK_BYTES;
            };
            fetch(${JSONObject.quote(url)}).then(function(response) {
                if (!response.ok) throw new Error('HTTP ' + response.status);
                return response.blob();
            }).then(function(blob) {
                state.blob = blob; state.size = blob.size; state.mime = blob.type;
                state.offset = 0; state.status = 'ready';
            }).catch(function(e) { state.error = String(e && e.message || e); state.status = 'error'; });
        })();"""
        try {
            webView.evaluateJavascript(script) { poll() }
        } catch (e: Exception) {
            abort(e.message ?: "Could not start download")
        }
    }

    private fun poll() {
        if (synchronized(this) { ended }) return
        try {
            webView.evaluateJavascript("(function(){const s=window[${JSONObject.quote(stateName)}];" +
                "return JSON.stringify(s ? {status:s.status,size:s.size,mime:s.mime,data:s.data,error:s.error} : {status:'missing'});})()") { result ->
                try {
                    val json = JSONObject(JSONTokener(result).nextValue() as String)
                    when (json.optString("status")) {
                        "pending" -> handler.postDelayed({ poll() }, 100L)
                        "ready" -> worker.execute {
                            if (begin(json.optString("mime"), json.optLong("size", -1))) {
                                if (expected == 0L) finish() else handler.post { nextChunk() }
                            }
                        }
                        "chunk" -> worker.execute {
                            if (write(json.optString("data"))) {
                                if (written == expected) finish() else handler.post { nextChunk() }
                            }
                        }
                        "error" -> abort(json.optString("error", "Download failed"))
                        else -> abort("Download interrupted: page is no longer available")
                    }
                } catch (e: Exception) { abort(e.message ?: "Download interrupted") }
            }
        } catch (e: Exception) { abort(e.message ?: "Download interrupted") }
    }

    private fun nextChunk() {
        if (synchronized(this) { ended }) return
        try {
            webView.evaluateJavascript("window[${JSONObject.quote(stateName)}].next()") { poll() }
        } catch (e: Exception) { abort(e.message ?: "Download interrupted") }
    }

    @Synchronized private fun begin(blobMime: String, size: Long): Boolean {
        if (ended || output != null) return false
        if (size < 0) { failInternal("Invalid download size"); return false }
        lastActivity = android.os.SystemClock.elapsedRealtime()
        return try {
            val info = PhormiDownloadSupport.resolve(url, disposition,
                suggestedMime?.takeUnless { it.isBlank() || it == "application/octet-stream" } ?: blobMime,
                null, null, null)
            name = info.fileName
            suggestedFileName = info.suggestedFileName
            mime = info.mimeType
            expected = size
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("Could not create download")
                output = context.contentResolver.openOutputStream(uri!!) ?: error("Could not open download")
            } else {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) error("Could not open Downloads folder")
                // createNewFile reserves the name, rather than overwriting another transfer.
                for (attempt in 0..PhormiDownloadNamingPolicy.MAX_SUFFIX) {
                    val existing = dir.list()?.toList() ?: error("Could not read Downloads folder")
                    val free = PhormiDownloadNamingPolicy.uniqueFileName(name,
                        PhormiDownloadNamingPolicy.takenAmong(existing))
                        ?: error("Could not create download")
                    val candidate = File(dir, free)
                    if (candidate.createNewFile()) { file = candidate; name = free; break }
                }
                uri = Uri.fromFile(file ?: error("Could not create download"))
                output = file!!.outputStream()
            }
            true
        } catch (e: Exception) { failInternal(e.message ?: "Could not create download"); false }
    }

    @Synchronized private fun write(encoded: String): Boolean {
        if (ended || output == null) return false
        lastActivity = android.os.SystemClock.elapsedRealtime()
        return try {
            require(encoded.length <= ((CHUNK_BYTES + 2) / 3) * 4) { "Download chunk too large" }
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            require(bytes.isNotEmpty() && bytes.size <= CHUNK_BYTES && bytes.size.toLong() <= expected - written) { "Invalid download size" }
            output!!.write(bytes)
            written += bytes.size
            true
        } catch (e: Exception) { failInternal(e.message ?: "Could not write download"); false }
    }

    @Synchronized private fun finish(): Boolean {
        if (ended || output == null) return false
        return try {
            check(written == expected) { "Download was incomplete" }
            output!!.close()
            output = null
            val saved = uri ?: error("Download location missing")
            if (saved.scheme == "content") {
                val values = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                check(context.contentResolver.update(saved, values, null, null) > 0) { "Could not publish download" }
            } else {
                android.media.MediaScannerConnection.scanFile(context, arrayOf(file!!.absolutePath), arrayOf(mime), null)
            }
            PhormiDownloadEngine.recordExternalCompleted(context, url, name, mime,
                PhormiDownloadSupport.category(name, mime), saved.toString(), written, suggestedFileName)
            ended = true
            complete(null)
            true
        } catch (e: Exception) { failInternal(e.message ?: "Could not finish download"); false }
    }

    @Synchronized fun abort(message: String) {
        if (!ended) failInternal(message)
    }

    private fun failInternal(message: String) {
        ended = true
        runCatching { output?.close() }
        output = null
        uri?.let { saved ->
            runCatching {
                if (saved.scheme == "content") context.contentResolver.delete(saved, null, null)
                else file?.delete()
            }
        }
        // A file can be reserved before its URI is assigned.
        if (uri == null) runCatching { file?.delete() }
        complete(message)
    }

    private fun complete(error: String?) {
        handler.post {
            handler.removeCallbacks(watchdog)
            runCatching { webView.evaluateJavascript("delete window[${JSONObject.quote(stateName)}]", null) }
            worker.shutdown()
            onDone(error)
        }
    }

    companion object {
        private const val CHUNK_BYTES = 64 * 1024
        private const val TIMEOUT_MS = 120_000L
    }
}
