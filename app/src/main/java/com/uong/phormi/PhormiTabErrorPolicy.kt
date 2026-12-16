package com.uong.phormi

/** Decisions for the browser's own network-error document, not arbitrary site data URLs. */
object PhormiTabErrorPolicy {
    fun isDataHtml(url: String?): Boolean = url?.trim()?.startsWith("data:text/html", ignoreCase = true) == true

    /** WebView may report the generated document as data: or as its failed history URL. */
    fun isErrorCallback(failedUrl: String?, callbackUrl: String?): Boolean {
        if (failedUrl.isNullOrBlank() || callbackUrl.isNullOrBlank()) return false
        return isDataHtml(callbackUrl) || callbackUrl.equals("about:blank", true) || callbackUrl == failedUrl
    }
}
