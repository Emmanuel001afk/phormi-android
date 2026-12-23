package com.uong.phormi

import android.net.Uri
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import java.net.URL
import java.net.URLDecoder

/** Centralizes filename, MIME, source-link, and authenticated download headers. */
object PhormiDownloadSupport {
    data class RequestInfo(
        val sourceUrl: String,
        val fileName: String,
        val mimeType: String,
        val headers: Map<String, String>,
        val category: String,
        /** Server-suggested name, retained separately from the filesystem-length save name. */
        val suggestedFileName: String
    )

    fun resolve(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        userAgent: String?,
        referer: String?,
        cookies: String?
    ): RequestInfo {
        val cleanUrl = url.trim()
        val serverMime = mimeType?.substringBefore(';')?.trim().takeIf { !it.isNullOrBlank() }
        val urlMime = guessMime(cleanUrl)
        val initialMime = serverMime ?: urlMime ?: "application/octet-stream"
        val explicitName = contentDispositionFileName(contentDisposition)
        val suggested = explicitName ?: URLUtil.guessFileName(cleanUrl, contentDisposition, initialMime)
        val suggestedFileName = sanitizeSuggestedName(improveGenericName(suggested, cleanUrl, initialMime, explicitName != null))
        val fileName = suggestedFileName.take(180).ifBlank { "phormi_download" }
        val filenameMime = guessMime(fileName)
        val resolvedMime = if (serverMime.equals("application/octet-stream", true) && filenameMime != null) filenameMime
            else initialMime
        val headers = linkedMapOf<String, String>()
        if (!userAgent.isNullOrBlank()) headers["User-Agent"] = userAgent
        if (!referer.isNullOrBlank()) headers["Referer"] = referer
        if (!cookies.isNullOrBlank()) headers["Cookie"] = cookies
        return RequestInfo(cleanUrl, fileName, resolvedMime, headers, category(fileName, resolvedMime), suggestedFileName)
    }

    /** Handles both filename="..." and RFC 5987 filename*=UTF-8''... forms. */
    private fun contentDispositionFileName(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val encoded = Regex("(?i)filename\\s*\\*\\s*=\\s*(?:UTF-8''|[^']*'[^']*')?([^;]+)").find(value)?.groupValues?.getOrNull(1)
        if (!encoded.isNullOrBlank()) return decodeDispositionName(encoded)
        val quoted = Regex("(?i)filename\\s*=\\s*\\\"([^\\\"]+)\\\"").find(value)?.groupValues?.getOrNull(1)
        if (!quoted.isNullOrBlank()) return quoted.trim()
        val plain = Regex("(?i)filename\\s*=\\s*([^;]+)").find(value)?.groupValues?.getOrNull(1)
        return plain?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun decodeDispositionName(value: String): String = runCatching {
        URLDecoder.decode(value.trim().trim('"'), "UTF-8")
    }.getOrElse { value.trim().trim('"') }

    private fun guessMime(url: String): String? {
        val ext = runCatching { URL(url).path.substringAfterLast('.', "").lowercase() }.getOrNull()
        return ext?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
    }

    private fun improveGenericName(name: String, url: String, mime: String, explicitName: Boolean): String {
        var result = name.trim()
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        val pathName = runCatching {
            URLDecoder.decode(URL(url).path.substringAfterLast('/'), "UTF-8")
        }.getOrNull().orEmpty()
        val urlReallyEndsInBin = pathName.endsWith(".bin", true)

        // Do not invent a .bin filename just because the server supplied a generic
        // application/octet-stream response. Preserve a real .bin URL or an explicit
        // Content-Disposition filename because those can be intentional binary files.
        val syntheticBin = result.endsWith(".bin", true) && !explicitName && !urlReallyEndsInBin
        if (result.isBlank() || result.equals("downloadfile", true) || result.equals("download", true) || syntheticBin) {
            if (pathName.isNotBlank() && pathName != "/") result = pathName.substringAfterLast('/')
            if ((result.isBlank() || (result.endsWith(".bin", true) && !urlReallyEndsInBin)) && !ext.isNullOrBlank()) {
                result = result.removeSuffix(".bin").removeSuffix(".BIN").ifBlank { "phormi_download" } + "." + ext
            }
            if (result.isBlank() || result.equals("downloadfile", true)) result = "phormi_download"
        }
        if (!result.contains('.') && !ext.isNullOrBlank()) result += ".${ext}"
        return result
    }

    private fun sanitizeSuggestedName(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\r\\n]+"), "_").trim()
        // Bound untrusted response metadata, but keep substantially more than the save-name
        // limit so long series/episode names remain readable in Download details.
        return cleaned.take(4096).ifBlank { "phormi_download" }
    }

    /**
     * Older records stored only the first 180 characters. Recover a longer name only when
     * the URL path's sanitized basename exactly starts with that stored name. Do not inspect
     * query parameters or claim a recovery when a server supplied a different filename.
     */
    internal fun recoverSuggestedName(savedName: String, sourceUrl: String): String? {
        if (savedName.length != 180 || !PhormiDownloadRequestPolicy.isHttpUrl(sourceUrl)) return null
        val basename = runCatching { Uri.parse(sourceUrl).lastPathSegment }.getOrNull() ?: return null
        val candidate = sanitizeSuggestedName(basename)
        return candidate.takeIf { it.length > savedName.length && it.startsWith(savedName) }
    }

    fun category(fileName: String, mime: String): String {
        val n = fileName.lowercase()
        val m = mime.lowercase()
        return when {
            m.startsWith("video/") || n.endsWith(".mp4") || n.endsWith(".webm") || n.endsWith(".mkv") || n.endsWith(".mov") -> "Video"
            m.startsWith("image/") -> "Image"
            m.startsWith("audio/") -> "Audio"
            m == "application/pdf" || n.endsWith(".pdf") -> "PDF"
            n.endsWith(".zip") || n.endsWith(".rar") || n.endsWith(".7z") || n.endsWith(".tar") || m.contains("zip") -> "Archive"
            m.startsWith("text/") || listOf(".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx").any(n::endsWith) -> "Document"
            else -> "Other"
        }
    }
}
