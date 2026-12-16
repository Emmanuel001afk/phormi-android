package com.uong.phormi

import android.net.Uri
import android.os.Build
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONTokener
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PhormiBlobDownloadTest {
    @Test fun savesMultipleChunksAndEmptyBlobAndRecordsEachCopy() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var web: WebView
            val pageReady = CountDownLatch(1)
            scenario.onActivity { activity ->
                web = WebView(activity).apply {
                    settings.javaScriptEnabled = true
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) { pageReady.countDown() }
                    }
                    loadDataWithBaseURL("https://example.com/", "<html></html>", "text/html", "UTF-8", null)
                }
            }
            assertTrue(pageReady.await(15, TimeUnit.SECONDS))
            val records = mutableListOf<String>()
            var sharedBlobUrl: String? = null
            try {
                for (size in listOf(150_000, 0, 150_000)) {
                    val complete = CountDownLatch(1)
                    var error: String? = null
                    val fileName = "phormi-test-${java.util.UUID.randomUUID()}.bin"
                    scenario.onActivity { activity ->
                        fun startTransfer(blobUrl: String) {
                            PhormiBlobDownload(activity, web, blobUrl, "attachment; filename=\"$fileName\"", null) {
                                error = it
                                complete.countDown()
                            }.start()
                        }
                        val existing = sharedBlobUrl
                        if (size != 0 && existing != null) startTransfer(existing)
                        else web.evaluateJavascript("URL.createObjectURL(new Blob([new Uint8Array($size).map((_, i) => i % 251)], {type:'application/octet-stream'}))") { value ->
                            val blobUrl = JSONTokener(value).nextValue() as String
                            if (size != 0) sharedBlobUrl = blobUrl
                            startTransfer(blobUrl)
                        }
                    }
                    assertTrue("Blob transfer timed out", complete.await(30, TimeUnit.SECONDS))
                    assertNull(error)
                    scenario.onActivity { activity ->
                        val item = PhormiDownloadEngine.items(activity).first { it.title == fileName }
                        records.add(item.id)
                        val bytes = activity.contentResolver.openInputStream(Uri.parse(item.localUri!!))!!.use { it.readBytes() }
                        assertEquals(size, bytes.size)
                        bytes.forEachIndexed { index, byte -> assertEquals((index % 251).toByte(), byte) }
                    }
                }
            } finally {
                scenario.onActivity { activity ->
                    records.forEach { PhormiDownloadEngine.delete(activity, it) }
                    web.destroy()
                }
            }
        }
    }

    @Test fun revokedBlobReportsFailure() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var web: WebView
            val ready = CountDownLatch(1)
            val finished = CountDownLatch(1)
            var failure: String? = null
            scenario.onActivity { activity ->
                web = WebView(activity).apply {
                    settings.javaScriptEnabled = true
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) { ready.countDown() }
                    }
                    loadDataWithBaseURL("https://example.com/", "<html></html>", "text/html", "UTF-8", null)
                }
            }
            assertTrue(ready.await(15, TimeUnit.SECONDS))
            try {
                scenario.onActivity { activity ->
                    web.evaluateJavascript("(function(){const u=URL.createObjectURL(new Blob(['x']));URL.revokeObjectURL(u);return u;})()") { value ->
                        PhormiBlobDownload(activity, web, JSONTokener(value).nextValue() as String, null, null) {
                            failure = it
                            finished.countDown()
                        }.start()
                    }
                }
                assertTrue(finished.await(15, TimeUnit.SECONDS))
                assertNotNull(failure)
            } finally { scenario.onActivity { web.destroy() } }
        }
    }
}
