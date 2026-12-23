package com.uong.phormi

import android.app.DownloadManager
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog

/** Chrome-style in-app download list backed by PhormiDownloadEngine. */
@androidx.media3.common.util.UnstableApi
class DownloadsActivity : AppCompatActivity() {
    data class Row(
        val id: String,
        val title: String,
        val status: String,
        val progress: Int,
        val downloaded: Long,
        val total: Long,
        val state: String,
        val localUri: String?,
        val mimeType: String?,
        val error: String? = null,
        val legacy: Boolean = false,
        val createdAt: Long = 0L,
        val suggestedFileName: String = title
    )

    private val rows = mutableListOf<Row>()
    private lateinit var adapter: BaseAdapter
    private lateinit var empty: TextView
    private lateinit var list: ListView
    private var detailsDialog: AlertDialog? = null
    private var detailsId: String? = null
    private var detailsName: TextView? = null
    private var detailsStatus: TextView? = null
    private var detailsNameLabel: TextView? = null
    private var detailsSaveLabel: TextView? = null
    private var detailsSaveName: TextView? = null
    private val handler = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            if (!isFinishing && !isDestroyed) {
                loadDownloads()
                handler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_downloads)
        findViewById<TextView>(R.id.btn_downloads_back).setOnClickListener { finish() }
        empty = findViewById(R.id.downloads_empty)
        list = findViewById(R.id.downloads_list)
        adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(position: Int) = rows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val view = convertView ?: layoutInflater.inflate(R.layout.item_download, parent, false)
                val row = rows[position]
                view.findViewById<TextView>(R.id.download_title).text = row.title
                view.findViewById<TextView>(R.id.download_status).text = row.status
                val progress = view.findViewById<ProgressBar>(R.id.download_progress)
                progress.isIndeterminate = row.total <= 0L && row.state in setOf("RUNNING", "QUEUED")
                if (!progress.isIndeterminate) progress.progress = row.progress
                progress.visibility = if (row.state in setOf("RUNNING", "QUEUED", "PAUSED")) View.VISIBLE else View.GONE

                val action = view.findViewById<TextView>(R.id.download_action)
                val delete = view.findViewById<TextView>(R.id.download_delete)
                val openWith = view.findViewById<TextView>(R.id.download_open_with)
                openWith.visibility = if (row.state == "COMPLETED") View.VISIBLE else View.GONE
                openWith.contentDescription = "Open ${row.title} with another app"
                openWith.setOnClickListener { openRowExternally(row) }
                val playable = row.state == "COMPLETED" && isPlayable(row.mimeType, row.title)
                val completed = row.state == "COMPLETED"
                action.visibility = if (completed || (!row.legacy && row.state !in setOf("COMPLETED", "CANCELLED"))) View.VISIBLE else View.GONE
                action.text = if (completed) { if (playable) "Play" else "Open" } else when (row.state) {
                    "RUNNING" -> "Pause"
                    "PAUSED", "QUEUED" -> "Resume"
                    "FAILED" -> "Retry"
                    else -> "Resume"
                }
                action.contentDescription = if (completed) { if (playable) "Play media" else "Open downloaded file" } else when (row.state) {
                    "RUNNING" -> "Pause download"
                    "FAILED" -> "Retry download"
                    else -> "Resume download"
                }
                action.setOnClickListener {
                    if (completed) {
                        if (playable) playRow(row) else openRow(row)
                        return@setOnClickListener
                    }
                    when (row.state) {
                        "RUNNING" -> PhormiDownloadEngine.pause(this@DownloadsActivity, row.id)
                        "PAUSED", "QUEUED", "FAILED" -> PhormiDownloadEngine.resume(this@DownloadsActivity, row.id)
                    }
                }
                // Legacy DownloadManager rows are real files too. Keep Delete available for
                // them instead of making the old download path impossible to clean up.
                delete.visibility = View.VISIBLE
                delete.text = if (row.state == "COMPLETED" || row.state == "CANCELLED") "Delete" else "Cancel"
                delete.contentDescription = if (row.state == "COMPLETED" || row.state == "CANCELLED") "Delete download" else "Cancel download"
                delete.setOnClickListener { confirmRemove(row) }
                // A row describes a download; it must never cancel one. Completed files have
                // their existing explicit Play/Open action, alongside their details.
                view.setOnClickListener { showDetails(row) }
                view.setOnLongClickListener { showDetails(row); true }
                return view
            }
        }
        list.adapter = adapter
        // A transfer left active by a dead process would otherwise be listed here as
        // "Downloading" with a bar that never moves and no worker behind it.
        PhormiDownloadEngine.reconcileInterrupted(this)
        loadDownloads()
    }

    override fun onResume() { super.onResume(); handler.removeCallbacks(poll); handler.post(poll) }
    override fun onPause() { handler.removeCallbacks(poll); super.onPause() }
    override fun onDestroy() {
        detailsDialog?.dismiss()
        super.onDestroy()
    }

    private fun loadDownloads() {
        rows.clear()
        PhormiDownloadEngine.items(this).forEach { item ->
            val progress = if (item.total > 0L) ((item.downloaded * 100L) / item.total).toInt().coerceIn(0, 100) else 0
            val status = when (item.state) {
                PhormiDownloadEngine.State.RUNNING -> "Downloading · $progress% · ${formatBytes(item.downloaded)} of ${if (item.total > 0) formatBytes(item.total) else "unknown size"}"
                PhormiDownloadEngine.State.QUEUED -> if (item.error.isNullOrBlank()) "Waiting to download · ${formatBytes(item.downloaded)} of ${if (item.total > 0) formatBytes(item.total) else "unknown size"}" else item.error
                PhormiDownloadEngine.State.PAUSED -> "Paused · $progress% · ${formatBytes(item.downloaded)} of ${if (item.total > 0) formatBytes(item.total) else "unknown size"}"
                PhormiDownloadEngine.State.COMPLETED -> "${item.category} · Completed · ${formatBytes(item.total.coerceAtLeast(item.downloaded))}"
                PhormiDownloadEngine.State.FAILED -> "Failed · ${item.error ?: "Download failed"}"
                PhormiDownloadEngine.State.CANCELLED -> "Cancelled · Ready to delete"
            }
            rows += Row(item.id, item.title, status ?: "", progress, item.downloaded, item.total, item.state.name, item.localUri, item.mimeType, item.error, false, item.createdAt, item.suggestedFileName)
        }

        // Preserve already-completed downloads created by the older DownloadManager path,
        // but do not duplicate files already owned by Phormi's current download engine.
        val phormiUris = rows.mapNotNull { it.localUri?.takeIf(String::isNotBlank) }.toSet()
        val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        runCatching {
            manager.query(DownloadManager.Query()).use { cursor ->
                val idCol = cursor.getColumnIndex(DownloadManager.COLUMN_ID)
                val titleCol = cursor.getColumnIndex(DownloadManager.COLUMN_TITLE)
                val statusCol = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                val uriCol = cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
                val sizeCol = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val mimeCol = cursor.getColumnIndex(DownloadManager.COLUMN_MEDIA_TYPE)
                while (cursor.moveToNext()) {
                    if (cursor.getInt(statusCol) != DownloadManager.STATUS_SUCCESSFUL) continue
                    val downloadId = cursor.getLong(idCol)
                    val local = runCatching { manager.getUriForDownloadedFile(downloadId)?.toString() }.getOrNull()
                        ?: if (uriCol >= 0) cursor.getString(uriCol) else null
                    if (!local.isNullOrBlank() && local in phormiUris) continue
                    val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() }
                        ?: local?.let { PhormiFileOpener.displayName(this, Uri.parse(it), "Download") }
                        ?: "Download"
                    val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else -1L
                    rows += Row(
                        id = "d:${cursor.getLong(idCol)}",
                        title = title,
                        status = "Completed · ${formatBytes(size)}",
                        progress = 100,
                        downloaded = size,
                        total = size,
                        state = "COMPLETED",
                        localUri = local,
                        mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) else null,
                        legacy = true,
                        createdAt = 0L
                    )
                }
            }
        }
        rows.sortWith(compareByDescending<Row> { it.createdAt }.thenByDescending { it.id })
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        val active = rows.count { it.state == "RUNNING" || it.state == "QUEUED" }
        val paused = rows.count { it.state == "PAUSED" }
        findViewById<TextView>(R.id.downloads_summary).text = when {
            active > 0 -> "$active downloading${if (paused > 0) " · $paused paused" else ""} · Tap a download for details"
            paused > 0 -> "$paused paused · Tap a download for details"
            else -> "${rows.size} downloads · Tap a download for details"
        }
        adapter.notifyDataSetChanged()
        updateDetails()
    }

    /** Read-only details: no URL, cookies or other potentially private request headers. */
    private fun showDetails(row: Row) {
        detailsDialog?.dismiss()
        val content = layoutInflater.inflate(R.layout.dialog_download_details, null)
        val name = content.findViewById<TextView>(R.id.download_details_name)
        val status = content.findViewById<TextView>(R.id.download_details_status)
        name.text = row.suggestedFileName
        status.text = row.status
        detailsId = row.id
        detailsName = name
        detailsStatus = status
        detailsNameLabel = content.findViewById(R.id.download_details_name_label)
        detailsSaveLabel = content.findViewById(R.id.download_details_save_label)
        detailsSaveName = content.findViewById(R.id.download_details_save_name)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Download details")
            .setView(content)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy filename", null)
            .create()
        detailsDialog = dialog
        dialog.setOnDismissListener {
            if (detailsDialog === dialog) {
                detailsDialog = null
                detailsId = null
                detailsName = null
                detailsStatus = null
                detailsNameLabel = null
                detailsSaveLabel = null
                detailsSaveName = null
            }
        }
        dialog.show()
        // Override the default neutral-button handler so copying does not dismiss details.
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Download filename", name.text))
            Toast.makeText(this, "Filename copied", Toast.LENGTH_SHORT).show()
        }
        updateDetails()
    }

    private fun updateDetails() {
        val id = detailsId ?: return
        val current = rows.firstOrNull { it.id == id }
        if (current == null) {
            detailsStatus?.text = "This download is no longer in the list."
            return
        }
        // Avoid resetting a text selection every time progress is polled.
        detailsName?.let { if (it.text.toString() != current.suggestedFileName) it.text = current.suggestedFileName }
        val shortened = current.suggestedFileName != current.title
        detailsNameLabel?.text = if (shortened) "Full suggested filename" else "Filename"
        detailsSaveLabel?.visibility = if (shortened) View.VISIBLE else View.GONE
        detailsSaveName?.apply {
            visibility = if (shortened) View.VISIBLE else View.GONE
            if (text.toString() != current.title) text = current.title
        }
        detailsStatus?.text = current.status
    }

    private fun confirmRemove(row: Row) {
        val deleting = row.state == "COMPLETED" || row.state == "CANCELLED"
        AlertDialog.Builder(this)
            .setTitle(if (deleting) "Delete download?" else "Cancel download?")
            .setMessage(if (deleting) "Delete this download and its file?" else "Stop this download?")
            .setNegativeButton("Keep", null)
            .setPositiveButton(if (deleting) "Delete" else "Cancel download") { _, _ ->
                // Re-check the state: the transfer may have finished while confirmation was open.
                val current = rows.firstOrNull { it.id == row.id } ?: return@setPositiveButton
                if (current.legacy && current.id.startsWith("d:")) {
                    val id = current.id.removePrefix("d:").toLongOrNull() ?: return@setPositiveButton
                    val removed = runCatching {
                        (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(id)
                    }.getOrDefault(0)
                    if (removed <= 0) Toast.makeText(this, "Could not delete this download.", Toast.LENGTH_SHORT).show()
                } else if (deleting && current.state in setOf("COMPLETED", "CANCELLED")) {
                    PhormiDownloadEngine.delete(this, current.id)
                } else if (!deleting && current.state !in setOf("COMPLETED", "CANCELLED")) {
                    PhormiDownloadEngine.cancel(this, current.id)
                } else {
                    Toast.makeText(this, "Download status changed. Please check it again.", Toast.LENGTH_SHORT).show()
                }
                loadDownloads()
            }
            .show()
    }

    private fun playRow(row: Row) {
        if (row.state != "COMPLETED") return
        val uri = row.localUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        if (uri == null) {
            Toast.makeText(this, "The downloaded media is no longer available.", Toast.LENGTH_LONG).show()
            return
        }
        val mime = PhormiFileOpener.resolveMimeType(this, uri, row.mimeType, row.title)
        if (!mime.startsWith("video/") && !mime.startsWith("audio/")) {
            openRow(row)
            return
        }
        val intent = android.content.Intent(this, PhormiMediaViewerActivity::class.java).apply {
            putExtra("uri", uri)
            putExtra("mime", mime)
            putExtra("title", row.title)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, "Phormi could not start the media player.", Toast.LENGTH_LONG).show()
        }
    }

    private fun openRow(row: Row) {
        if (row.state != "COMPLETED") return
        val uri = row.localUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        if (uri == null) {
            Toast.makeText(this, "The downloaded file is no longer available.", Toast.LENGTH_LONG).show()
            return
        }
        val mime = PhormiFileOpener.resolveMimeType(this, uri, row.mimeType, row.title)
        if (!PhormiFileOpener.open(this, uri, mime)) {
            Toast.makeText(this, "No installed app can open ${row.title}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openRowExternally(row: Row) {
        val uri = row.localUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        if (uri == null || !PhormiFileOpener.openExternal(this, uri, row.mimeType, row.title)) {
            Toast.makeText(this, "Could not share this file with another app. It may have been moved or deleted.", Toast.LENGTH_LONG).show()
        }
    }

    private fun isPlayable(mimeType: String?, title: String): Boolean {
        val mime = mimeType.orEmpty().lowercase()
        if (mime.startsWith("video/") || mime.startsWith("audio/")) return true
        return listOf(
            ".mp4", ".m4v", ".webm", ".mkv", ".mov", ".avi", ".3gp", ".3g2",
            ".ts", ".m2ts", ".mts", ".mpeg", ".mpg", ".ogv", ".flv", ".wmv",
            ".mp3", ".m4a", ".flac", ".wav", ".ogg", ".oga", ".aac", ".opus"
        ).any(title.lowercase()::endsWith)
    }

    private fun formatBytes(value: Long): String = when {
        value < 0L -> "unknown size"
        value < 1024L -> "$value B"
        value < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", value / 1024.0)
        value < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", value / (1024.0 * 1024.0))
        else -> String.format(Locale.US, "%.2f GB", value / (1024.0 * 1024.0 * 1024.0))
    }
}
