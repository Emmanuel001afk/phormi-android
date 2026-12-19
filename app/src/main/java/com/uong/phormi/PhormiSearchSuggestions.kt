package com.uong.phormi

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListPopupWindow
import android.widget.TextView
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** An address-field popup; remote requests never carry cookies and are canceled on edits/blur. */
class PhormiSearchSuggestions(
    private val activity: Activity,
    private val input: EditText,
    anchor: View,
    private val selected: (PhormiSuggestionPolicy.Item) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private var call: Call? = null
    private var delayed: Runnable? = null
    private var generation = 0
    private var local = emptyList<PhormiSuggestionPolicy.Item>()
    private var rows = emptyList<PhormiSuggestionPolicy.Item>()
    private var disclosure: String? = null
    private var suppress = false
    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size + if (disclosure != null) 1 else 0
        override fun getItem(position: Int): Any? = if (disclosure != null && position == 0) null else rows.getOrNull(position - if (disclosure != null) 1 else 0)
        override fun getItemId(position: Int) = position.toLong()
        override fun isEnabled(position: Int) = getItem(position) != null
        override fun areAllItemsEnabled() = false
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val item = getItem(position) as? PhormiSuggestionPolicy.Item
            val box = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(if (item == null) 8 else 9), dp(16), dp(if (item == null) 8 else 9))
            }
            box.addView(TextView(activity).apply {
                text = item?.title ?: disclosure.orEmpty()
                textSize = if (item == null) 12f else 15f
                setTextColor(if (item == null) PhormiUiColors.secondary(activity) else PhormiUiColors.text(activity))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (item != null) box.addView(TextView(activity).apply {
                text = item.detail
                textSize = 12f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(PhormiUiColors.secondary(activity))
            })
            return box
        }
    }
    private val popup = ListPopupWindow(activity).apply {
        anchorView = anchor
        setAdapter(adapter)
        isModal = false
        inputMethodMode = android.widget.PopupWindow.INPUT_METHOD_NEEDED
        setBackgroundDrawable(GradientDrawable().apply {
            setColor(PhormiUiColors.surface(activity))
            setStroke(dp(1), PhormiUiColors.border(activity))
            cornerRadius = dp(12).toFloat()
        })
        setOnItemClickListener { _, _, position, _ ->
            val choice = adapter.getItem(position) as? PhormiSuggestionPolicy.Item ?: return@setOnItemClickListener
            suppress = true
            dismissAndCancel()
            try { selected(choice) } finally { suppress = false }
        }
    }

    init {
        input.setOnFocusChangeListener { _, focused ->
            if (focused) {
                local = localItems()
                update(online = false)
            } else dismissAndCancel()
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!suppress && input.hasFocus()) update(online = true)
            }
        })
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt().coerceAtLeast(1)

    private fun localItems(): List<PhormiSuggestionPolicy.Item> {
        val favorites = PhormiFavorites.getAll(activity).map {
            PhormiSuggestionPolicy.Item(it.title, "Favorite · ${it.url}", it.url, PhormiSuggestionPolicy.Kind.FAVORITE)
        }
        val history = HistoryActivity.recent(activity, 300).map {
            val search = PhormiSearchHistory.queryFromUrl(it.url)
            PhormiSuggestionPolicy.Item(search ?: it.title, if (search != null) "Search history" else "History · ${it.url}",
                search ?: it.url, if (search != null) PhormiSuggestionPolicy.Kind.SEARCH_HISTORY else PhormiSuggestionPolicy.Kind.HISTORY)
        }
        return favorites + history
    }

    private fun update(online: Boolean) {
        cancelWork()
        val query = input.text?.toString().orEmpty().trim()
        if (!input.hasFocus() || query.isBlank()) { popup.dismiss(); return }
        val prefs = activity.getSharedPreferences(PhormiBrowserPreferences.STORE, Activity.MODE_PRIVATE)
        val enabled = prefs.getBoolean(PhormiBrowserPreferences.ONLINE_SEARCH_SUGGESTIONS, true)
        val provider = if (online && enabled) PhormiSuggestionPolicy.provider(PhormiBrowserPreferences.searchProvider(activity), query) else null
        val token = generation
        render(query, emptyList(), provider?.name)
        if (provider == null) return
        val task = Runnable {
            if (token != generation || !input.hasFocus()) return@Runnable
            val request = Request.Builder().url(provider.url).header("Accept", "application/json").build()
            val next = client.newCall(request)
            call = next
            next.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = Unit
                override fun onResponse(call: Call, response: Response) {
                    val suggestions = runCatching { response.use {
                        val body = it.body ?: return@use emptyList()
                        if (!it.isSuccessful || body.contentLength() > PhormiSuggestionPolicy.MAX_RESPONSE_CHARS) return@use emptyList()
                        val text = body.charStream().use { reader ->
                            val buf = CharArray(4096)
                            val result = StringBuilder()
                            while (result.length <= PhormiSuggestionPolicy.MAX_RESPONSE_CHARS) {
                                val count = reader.read(buf)
                                if (count < 0) break
                                result.append(buf, 0, count)
                            }
                            result.toString()
                        }
                        PhormiSuggestionPolicy.parseOnline(provider, text)
                    } }.getOrDefault(emptyList())
                    main.post {
                        if (token == generation && input.hasFocus() && input.text.toString().trim() == query &&
                            prefs.getBoolean(PhormiBrowserPreferences.ONLINE_SEARCH_SUGGESTIONS, true) &&
                            PhormiBrowserPreferences.searchProvider(activity) == provider.name) {
                            render(query, suggestions, provider.name)
                        }
                    }
                }
            })
        }
        delayed = task
        main.postDelayed(task, 350)
    }

    private fun render(query: String, online: List<String>, provider: String?) {
        if (activity.isFinishing || activity.isDestroyed || !input.hasFocus() ||
            !popup.anchorView.isAttachedToWindow || !popup.anchorView.isShown) return
        rows = PhormiSuggestionPolicy.combine(query, local, online, provider)
        disclosure = provider?.let { "Online suggestions: typing is sent to ${if (it == "YouTube") "Google (YouTube)" else it}" }
        adapter.notifyDataSetChanged()
        if (adapter.count == 0) { popup.dismiss(); return }
        popup.width = (popup.anchorView.width).coerceAtLeast(dp(220))
        popup.show()
    }

    private fun cancelWork() {
        generation++
        delayed?.let(main::removeCallbacks)
        delayed = null
        call?.cancel()
        call = null
    }

    fun dismissAndCancel() {
        cancelWork()
        popup.dismiss()
    }
}
