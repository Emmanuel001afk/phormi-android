package com.uong.phormi

import android.content.Context
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PhormiTabNetworkErrorTest {
    private fun method(name: String, vararg parameters: Class<*>) =
        MainActivity::class.java.getDeclaredMethod(name, *parameters).apply { isAccessible = true }

    @Test fun failedPageKeepsItsUrlAcrossOverviewSnapshotAndRefreshRetriesIt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("phormi_tabs", Context.MODE_PRIVATE).edit().clear().commit()
        val port = ServerSocket(0).use { it.localPort }
        val url = "http://127.0.0.1:$port/failure-test"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun activeView(activity: MainActivity) = method("activeWebView").invoke(activity) as WebView
            fun errorUrl(activity: MainActivity): String? {
                val tabs = MainActivity::class.java.getDeclaredField("tabs").apply { isAccessible = true }.get(activity) as List<*>
                val view = activeView(activity)
                val tab = tabs.first { entry -> entry!!.javaClass.getDeclaredField("webView").apply { isAccessible = true }.get(entry) === view }!!
                return tab.javaClass.getDeclaredField("networkErrorUrl").apply { isAccessible = true }.get(tab) as? String
            }
            fun await(label: String, predicate: (MainActivity) -> Boolean) {
                val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
                while (System.nanoTime() < end) {
                    var ready = false
                    scenario.onActivity { ready = predicate(it) }
                    if (ready) return
                    Thread.sleep(50)
                }
                fail(label)
            }
            scenario.onActivity { activeView(it).loadUrl(url) }
            await("Error page did not load") { errorUrl(it) == url && activeView(it).progress == 100 }
            scenario.onActivity { activity ->
                method("saveTabsImmediate", Boolean::class.javaPrimitiveType!!).invoke(activity, true)
                val prefs = context.getSharedPreferences("phormi_tabs", Context.MODE_PRIVATE)
                val index = prefs.getInt("active_index", 0)
                assertEquals(url, JSONArray(prefs.getString("tab_urls", "[]")).getString(index))
                assertEquals("", JSONArray(prefs.getString("tab_webview_states", "[]")).getString(index))
            }
            ServerSocket(port).use { server ->
                val responder = Thread {
                    while (!server.isClosed) {
                        try {
                            server.accept().use { socket ->
                                socket.soTimeout = 5000
                                val input = socket.getInputStream().bufferedReader()
                                while (!input.readLine().isNullOrEmpty()) { }
                                val body = "<html><head><title>Recovered site</title></head><body>ok</body></html>".toByteArray()
                                socket.getOutputStream().apply {
                                    write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                    write(body); flush()
                                }
                            }
                        } catch (_: java.io.IOException) { if (server.isClosed) break }
                    }
                }.apply { isDaemon = true; start() }
                scenario.onActivity { method("refreshActivePage").invoke(it) }
                await("Retry did not load the site") { errorUrl(it) == null && activeView(it).title == "Recovered site" }
            }
        }
    }
}
