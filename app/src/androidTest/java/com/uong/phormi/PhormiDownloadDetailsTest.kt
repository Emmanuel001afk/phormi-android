package com.uong.phormi

import android.content.ClipboardManager
import android.content.Context
import android.widget.ListView
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
@UnstableApi
class PhormiDownloadDetailsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val packageName = context.packageName

    private fun await(message: String, timeoutMs: Long = 15000, predicate: () -> Boolean) {
        val deadline = android.os.SystemClock.uptimeMillis() + timeoutMs
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(100)
        }
        fail(message)
    }

    @Test fun olderTruncatedRecordsRecoverOnlyMatchingNamesFromTheLinkPath() {
        val fullName = "Long_series_name_".repeat(12) + "episode_37_final.mp4"
        val truncated = fullName.take(180)
        val source = "https://example.com/videos/${android.net.Uri.encode(fullName)}?token=not-a-filename"
        assertEquals(fullName, PhormiDownloadSupport.recoverSuggestedName(truncated, source))
        assertNull(PhormiDownloadSupport.recoverSuggestedName(truncated, "https://example.com/different.mp4?name=$fullName"))
        assertNull(PhormiDownloadSupport.recoverSuggestedName("short.mp4", source))

        val file = java.io.File(context.cacheDir, "legacy-recovery-${System.nanoTime()}").apply { writeText("test") }
        PhormiDownloadEngine.recordExternalCompleted(context, source, truncated, "video/mp4", "Video",
            android.net.Uri.fromFile(file).toString(), file.length())
        val id = PhormiDownloadEngine.items(context).first { it.localUri == android.net.Uri.fromFile(file).toString() }.id
        try {
            // Emulate the on-disk schema used by the earlier release and read it through the engine.
            val prefs = context.getSharedPreferences("phormi_downloads_v2", Context.MODE_PRIVATE)
            val array = org.json.JSONArray(prefs.getString("items", "[]"))
            val old = (0 until array.length()).map { array.getJSONObject(it) }.first { it.getString("id") == id }
            old.remove("suggestedFileName")
            prefs.edit().putString("items", array.toString()).commit()
            assertEquals(fullName, PhormiDownloadEngine.record(context, id)!!.suggestedFileName)
        } finally {
            PhormiDownloadEngine.delete(context, id)
            file.delete()
        }
    }

    @Test fun completedDownloadHasDetailsAndKeepsExplicitOpenAndConfirmedDelete() {
        val name = "Completed_series_with_a_long_title_episode_42_${System.nanoTime()}.mp4"
        val file = java.io.File(context.cacheDir, name).apply { writeText("test video") }
        PhormiDownloadEngine.recordExternalCompleted(context, "https://example.com/$name", name,
            "video/mp4", "Video", android.net.Uri.fromFile(file).toString(), file.length())
        val id = PhormiDownloadEngine.items(context).first { it.title == name }.id
        try {
            ActivityScenario.launch(DownloadsActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val list = activity.findViewById<ListView>(R.id.downloads_list)
                    val position = (0 until list.adapter.count).first { (list.adapter.getItem(it) as DownloadsActivity.Row).id == id }
                    val row = list.adapter.getView(position, null, list)
                    assertEquals("Play", row.findViewById<android.widget.TextView>(R.id.download_action).text)
                    assertEquals(android.view.View.VISIBLE, row.findViewById<android.view.View>(R.id.download_open_with).visibility)
                    assertTrue(row.performClick())
                }
                val details = device.wait(Until.findObject(By.res(packageName, "download_details_name")), 5000)
                assertNotNull(details)
                assertEquals(name, details.text)
                device.findObject(By.text(java.util.regex.Pattern.compile("(?i)close"))).click()
                assertTrue(device.wait(Until.hasObject(By.desc("Delete download")), 5000))
                device.findObject(By.desc("Delete download")).click()
                assertTrue(device.wait(Until.hasObject(By.text("Delete download?")), 5000))
                device.findObject(By.text(java.util.regex.Pattern.compile("(?i)keep"))).click()
                assertTrue("Keep must not delete the file", file.exists())
                assertNotNull(PhormiDownloadEngine.record(context, id))
                val deleteAgain = device.wait(Until.findObject(By.desc("Delete download")), 5000)
                assertNotNull("Delete button should return after closing the confirmation", deleteAgain)
                deleteAgain.click()
                val confirmDelete = device.wait(Until.findObject(By.res("android:id/button1")), 5000)
                assertNotNull(confirmDelete)
                confirmDelete.click()
                await("Confirmed delete should remove the record") { PhormiDownloadEngine.record(context, id) == null }
                assertFalse("Confirmed delete should remove the file", file.exists())
            }
        } finally {
            PhormiDownloadEngine.delete(context, id)
            file.delete()
        }
    }

    /** A throttled real HTTP transfer makes it possible to tap while bytes are still arriving. */
    @Test fun detailsKeepRealDownloadRunningAndExposeFullFilename() {
        // The episode appears after the old 180-character persistence cutoff.
        val name = "A_very_long_video_series_name_that_does_not_fit_the_download_row_".repeat(4) +
            "season_04_episode_37_${System.nanoTime()}.mp4"
        val running = AtomicBoolean(true)
        val server = ServerSocket(0)
        val worker = thread(isDaemon = true, name = "download-details-fixture") {
            runCatching {
                server.accept().use { socket ->
                    socket.soTimeout = 10000
                    val input = socket.getInputStream().bufferedReader()
                    while (true) if (input.readLine().isNullOrEmpty()) break
                    val output = socket.getOutputStream()
                    output.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: 8388608\r\nConnection: close\r\n\r\n".toByteArray())
                    val chunk = ByteArray(8192) { 1 }
                    while (running.get()) {
                        output.write(chunk)
                        output.flush()
                        Thread.sleep(100)
                    }
                }
            }
        }
        var id: String? = null
        try {
            ActivityScenario.launch(DownloadsActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val outcome = PhormiDownloadEngine.enqueue(activity, null,
                        "http://127.0.0.1:${server.localPort}/video.mp4",
                        "attachment; filename=\"$name\"", "video/mp4", "Phormi test")
                    assertTrue("The local video should be queued", outcome is PhormiDownloadQueuePolicy.Outcome.Queued)
                    id = PhormiDownloadEngine.items(activity).first { it.suggestedFileName == name }.id
                }
                val downloadId = requireNotNull(id)
                val snapshot = org.json.JSONArray(context.getSharedPreferences("phormi_downloads_v2", Context.MODE_PRIVATE)
                    .getString("items", "[]"))
                val savedRecord = (0 until snapshot.length()).map { snapshot.getJSONObject(it) }
                    .first { it.getString("id") == downloadId }
                assertEquals("Full suggested name must survive process restart", name,
                    savedRecord.getString("suggestedFileName"))
                await("Transfer never started") {
                    val item = PhormiDownloadEngine.record(context, downloadId)
                    item?.state == PhormiDownloadEngine.State.RUNNING && item.downloaded > 0
                }
                val savedName = PhormiDownloadEngine.record(context, downloadId)!!.title
                assertTrue("Save name should respect the existing limit", savedName.length <= 180)
                assertFalse("Fixture must exercise the old cutoff", savedName.contains("episode_37"))
                assertTrue("Long filename did not appear in the list",
                    device.wait(Until.hasObject(By.text(savedName)), 10000))
                device.findObject(By.text(savedName)).click()
                val filename = device.wait(Until.findObject(By.res(packageName, "download_details_name")), 5000)
                assertNotNull("Details should open when the row is tapped", filename)
                assertEquals(name, filename.text)
                assertTrue("Episode must be readable in full", filename.text.contains("episode_37"))
                assertEquals(savedName, device.findObject(By.res(packageName, "download_details_save_name")).text)
                val before = PhormiDownloadEngine.record(context, downloadId)!!.downloaded
                await("Tapping details stopped the transfer") {
                    val item = PhormiDownloadEngine.record(context, downloadId)
                    item?.state == PhormiDownloadEngine.State.RUNNING && item.downloaded > before
                }
                val statusBefore = device.findObject(By.res(packageName, "download_details_status")).text
                await("Open details did not update progress") {
                    device.findObject(By.res(packageName, "download_details_status"))?.text != statusBefore
                }
                val copy = device.findObject(By.text(java.util.regex.Pattern.compile("(?i)copy filename")))
                assertNotNull(copy)
                copy.click()
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                assertEquals(name, clipboard.primaryClip!!.getItemAt(0).text.toString())
                assertTrue("Copy should leave details open", device.hasObject(By.res(packageName, "download_details_name")))
                device.findObject(By.text(java.util.regex.Pattern.compile("(?i)close"))).click()

                // Regression: the old long-press handler immediately cancelled active transfers.
                scenario.onActivity { activity ->
                    val list = activity.findViewById<ListView>(R.id.downloads_list)
                    val position = (0 until list.adapter.count).first { (list.adapter.getItem(it) as DownloadsActivity.Row).id == downloadId }
                    val row = list.adapter.getView(position, null, list)
                    assertTrue(row.performLongClick())
                }
                assertTrue(device.wait(Until.hasObject(By.res(packageName, "download_details_name")), 5000))
                assertEquals(PhormiDownloadEngine.State.RUNNING, PhormiDownloadEngine.record(context, downloadId)!!.state)
                device.findObject(By.text(java.util.regex.Pattern.compile("(?i)close"))).click()

                device.findObject(By.desc("Cancel download")).click()
                assertTrue(device.wait(Until.hasObject(By.text("Cancel download?")), 5000))
                assertEquals(PhormiDownloadEngine.State.RUNNING, PhormiDownloadEngine.record(context, downloadId)!!.state)
                device.findObject(By.text(java.util.regex.Pattern.compile("(?i)keep"))).click()
                assertEquals(PhormiDownloadEngine.State.RUNNING, PhormiDownloadEngine.record(context, downloadId)!!.state)
                val cancelAgain = device.wait(Until.findObject(By.desc("Cancel download")), 5000)
                assertNotNull("Cancel button should return after closing the confirmation", cancelAgain)
                cancelAgain.click()
                val confirmCancel = device.wait(Until.findObject(By.res("android:id/button1")), 5000)
                assertNotNull(confirmCancel)
                confirmCancel.click()
                await("Explicitly confirmed cancellation should still work") {
                    PhormiDownloadEngine.record(context, downloadId)?.state == PhormiDownloadEngine.State.CANCELLED
                }
            }
        } finally {
            running.set(false)
            server.close()
            worker.join(TimeUnit.SECONDS.toMillis(3))
            id?.let { PhormiDownloadEngine.cancel(context, it); PhormiDownloadEngine.delete(context, it) }
        }
    }
}
