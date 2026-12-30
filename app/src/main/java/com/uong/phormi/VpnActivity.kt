package com.uong.phormi

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The free public VPN list, and an honest report of what the tunnel is doing.
 *
 * Phormi runs the selected profile using its bundled ics-openvpn engine and Android VPN service.
 * This screen therefore reports what [PhormiVpnMonitor] derived from evidence - the operating
 * system's view of VPN networks and the engine's own status callback - and never what a request
 * was sent. It also does not create a second local TUN or drain packets, which is what used to
 * block the whole phone when a VPN was enabled.
 *
 * Three lines on this screen have one job each, because they used to overwrite one another:
 * the connection state, the saved server, and where the list came from.
 */
class VpnActivity : AppCompatActivity(), PhormiVpnMonitor.Listener {

    companion object {
        const val EXTRA_AUTO_CONNECT = "vpn_auto_connect"
        private const val CACHE_FILE = "vpn_servers.cache"
        private const val USER_AGENT = "PhormiApp/1.0"
        private const val NOTIFICATIONS_BLOCKED =
            "Notifications are off for Phormi, so this will not appear in the shade."
    }

    private lateinit var listView: ListView
    private lateinit var statusView: TextView
    private lateinit var selectionView: TextView
    private lateinit var listStatusView: TextView
    private lateinit var loadingView: TextView
    private lateinit var search: EditText
    private lateinit var btnConnect: TextView
    private lateinit var btnDisconnect: TextView

    private val allServers = mutableListOf<PhormiVpnSourcePolicy.Server>()
    private val shown = mutableListOf<PhormiVpnSourcePolicy.Server>()
    private lateinit var adapter: BaseAdapter
    private var selected: PhormiVpnSourcePolicy.Server? = null
    private var selectedSummary: String? = null
    private var currentVerdict: PhormiVpnStatePolicy.Verdict? = null
    private var listOutcomes = emptyList<PhormiVpnSourcePolicy.Outcome>()
    private var listAgeMs: Long? = null
    private var saverBlocked = false

    /** One load at a time; [generation] makes a superseded load drop its results. */
    private val listLoading = AtomicBoolean(false)
    private val generation = AtomicInteger(0)
    private val coordinator = Executors.newSingleThreadExecutor(daemonThreads("phormi-vpn-list"))
    private val fetchers =
        Executors.newFixedThreadPool(PhormiVpnSourcePolicy.sources.size, daemonThreads("phormi-vpn-source"))
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(PhormiVpnSourcePolicy.CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(PhormiVpnSourcePolicy.READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            // Redirects are followed: both feeds are mirrors that move. Credentials are never
            // attached to a request here, so there is nothing to strip across a hop.
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private fun daemonThreads(name: String) = ThreadFactory { runnable ->
        Thread(runnable, name).apply { isDaemon = true }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_vpn)

        listView = findViewById(R.id.vpn_list)
        statusView = findViewById(R.id.vpn_status)
        selectionView = findViewById(R.id.vpn_selection)
        listStatusView = findViewById(R.id.vpn_list_status)
        loadingView = findViewById(R.id.vpn_loading)
        search = findViewById(R.id.vpn_search)
        btnConnect = findViewById(R.id.vpn_connect)
        btnDisconnect = findViewById(R.id.vpn_disconnect)

        findViewById<TextView>(R.id.vpn_back).setOnClickListener { finish() }
        findViewById<TextView>(R.id.vpn_refresh).setOnClickListener { loadServers(forceRefresh = true) }
        findViewById<TextView>(R.id.vpn_engine_validation)?.setOnClickListener { showDiagnostics() }
        btnConnect.setOnClickListener { connectSelected() }
        btnDisconnect.setOnClickListener { disconnectVpn() }

        // The saved server has to be visible in the list. It survived in preferences before, and
        // nowhere on screen, so reopening the VPN left the user guessing which row was theirs.
        listView.choiceMode = ListView.CHOICE_MODE_SINGLE
        adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(position: Int) = shown[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val row = convertView ?: layoutInflater.inflate(R.layout.item_vpn, parent, false)
                val server = shown[position]
                row.findViewById<TextView>(R.id.vpn_item_title).text = PhormiVpnSourcePolicy.title(server)
                // The transport summary needs the decoded profile, so it is worked out once for
                // the selected server rather than for every row on every redraw.
                row.findViewById<TextView>(R.id.vpn_item_meta).text = PhormiVpnSourcePolicy.meta(server, null)
                row.findViewById<TextView>(R.id.vpn_item_privacy).text = PhormiVpnSourcePolicy.privacy(server)
                return row
            }
        }
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ -> select(shown[position], position) }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = applyFilter()
            override fun afterTextChanged(s: Editable?) = Unit
        })

        renderSelection()
        renderListStatus()
        loadServers(forceRefresh = false)
    }

    override fun onStart() {
        super.onStart()
        PhormiVpnMonitor.addListener(this)
        PhormiVpnMonitor.screenOpened(this)
    }

    override fun onResume() {
        super.onResume()
        renderVerdict(PhormiVpnMonitor.verdict(this))
    }

    override fun onStop() {
        PhormiVpnMonitor.screenClosed(this)
        PhormiVpnMonitor.removeListener(this)
        super.onStop()
    }

    override fun onDestroy() {
        PhormiVpnMonitor.screenDestroyed(this)
        coordinator.shutdownNow()
        fetchers.shutdownNow()
        super.onDestroy()
    }

    /** The monitor's answer changed. It calls this on the main thread. */
    override fun onVpnState(
        verdict: PhormiVpnStatePolicy.Verdict,
        facts: PhormiVpnStatePolicy.Facts
    ) {
        if (isFinishing || isDestroyed) return
        renderVerdict(verdict)
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        if (savedInstanceState == null) autoConnectIfRequested()
    }

    /**
     * The browser's reconnect shortcut lands here directly.
     *
     * It used to return quietly whenever a stale request flag was set, which turned the menu row
     * into a permanent no-op. Now it either runs or says why it cannot.
     */
    private fun autoConnectIfRequested() {
        if (!intent.getBooleanExtra(EXTRA_AUTO_CONNECT, false)) return
        val facts = PhormiVpnMonitor.facts(this)
        val blocked = PhormiVpnStatePolicy.reconnectBlockedReason(PhormiVpnMonitor.savedLabel(this), facts)
        if (blocked != null) {
            Toast.makeText(this, blocked, Toast.LENGTH_LONG).show()
            return
        }
        connectSelected()
    }

    private fun renderVerdict(verdict: PhormiVpnStatePolicy.Verdict) {
        currentVerdict = verdict
        val blocked = verdict.connected && verdict.notice == null
        statusView.text = if (blocked) verdict.statusText() + "\n" + NOTIFICATIONS_BLOCKED else verdict.statusText()
        statusView.setTextColor(
            when (verdict.severity) {
                PhormiVpnStatePolicy.Severity.GOOD -> PhormiUiColors.success(this)
                PhormiVpnStatePolicy.Severity.CAUTION -> PhormiUiColors.warning(this)
                PhormiVpnStatePolicy.Severity.BAD -> PhormiUiColors.danger(this)
                PhormiVpnStatePolicy.Severity.NEUTRAL -> PhormiUiColors.secondary(this)
            }
        )
        // A disabled button that still looks enabled is how this screen came to ignore taps.
        val hasProfile = !PhormiVpnMonitor.savedLabel(this).isNullOrBlank()
        setButton(btnConnect, verdict.connectEnabled && hasProfile)
        setButton(btnDisconnect, verdict.disconnectEnabled)
        btnDisconnect.text = verdict.disconnectLabel
    }

    private fun setButton(button: TextView, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.45f
    }

    private fun renderSelection() {
        val label = PhormiVpnMonitor.savedLabel(this)
        if (label.isNullOrBlank()) {
            selectionView.text = "No server selected yet - pick one below."
            return
        }
        val transport = selectedSummary?.let { " · $it" }.orEmpty()
        val privacy = selected?.let { " · ${PhormiVpnSourcePolicy.privacy(it)}" }.orEmpty()
        selectionView.text = "Selected: $label$transport$privacy"
    }

    private fun renderListStatus() {
        val countries = shown.map { it.countryCode }.distinct().size
        val headline = when {
            listLoading.get() -> "Loading free public servers…"
            allServers.isEmpty() && listOutcomes.isNotEmpty() ->
                "No servers could be loaded. " + PhormiVpnSourcePolicy.sourceReport(listOutcomes)
            allServers.isEmpty() -> "No servers loaded - tap Refresh."
            else -> PhormiVpnSourcePolicy.listReport(allServers.size, shown.size, countries, listAgeMs)
        }
        val sources = if (listOutcomes.isNotEmpty() && allServers.isNotEmpty()) {
            "\n" + PhormiVpnSourcePolicy.sourceReport(listOutcomes)
        } else {
            ""
        }
        val saver = if (saverBlocked) {
            "\nData saver is set to ${PhormiDataSaver.label(dataSaverMode())}, so Phormi did not " +
                "download the list. Tap Refresh to fetch it."
        } else {
            ""
        }
        listStatusView.text = (headline + sources + saver).trim()
    }

    private fun dataSaverMode(): String =
        getSharedPreferences(PhormiBrowserPreferences.STORE, MODE_PRIVATE)
            .getString(PhormiDataSaver.KEY_MODE, PhormiDataSaver.OFF) ?: PhormiDataSaver.OFF

    private fun select(server: PhormiVpnSourcePolicy.Server, position: Int) {
        selected = server
        listView.setItemChecked(position, true)
        PhormiVpnMonitor.saveSelection(this, server)
        val profile = PhormiVpnSourcePolicy.profileOrNull(server.ovpnBase64)
        selectedSummary = PhormiVpnSourcePolicy.profileSummary(profile)
        renderSelection()
        if (profile == null) {
            // Better said now than handed to an engine that will reject it with its own wording.
            Toast.makeText(
                this,
                "This server's profile is not a usable OpenVPN config. Pick another.",
                Toast.LENGTH_LONG
            ).show()
        }
        renderVerdict(PhormiVpnMonitor.verdict(this))
    }

    private fun connectSelected() {
        if (PhormiVpnMonitor.savedLabel(this).isNullOrBlank()) {
            Toast.makeText(this, "Select a server first", Toast.LENGTH_SHORT).show()
            return
        }
        // The state line above is the report. A toast is only for what the screen cannot show:
        // something the user has to go and do, or a reason nothing could be asked.
        PhormiVpnMonitor.connect(this, this, ::report)
    }

    private fun disconnectVpn() {
        PhormiVpnMonitor.disconnect(this, ::report)
    }

    private fun report(outcome: OpenVpnController.Outcome) {
        if (isFinishing || isDestroyed) return
        if (outcome is OpenVpnController.Outcome.Sent) return
        Toast.makeText(this, outcome.message, Toast.LENGTH_LONG).show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != OpenVpnController.REQ_API_PERMISSION &&
            requestCode != OpenVpnController.REQ_VPN_CONSENT
        ) {
            return
        }
        PhormiVpnMonitor.consentAnswered(this, resultCode == Activity.RESULT_OK)
    }

    private fun showDiagnostics() {
        val facts = PhormiVpnMonitor.facts(this)
        val verdict = currentVerdict ?: PhormiVpnMonitor.verdict(this)
        val embedded = PhormiVpnEngineValidator.format(PhormiVpnEngineValidator.inspect(this))
        val message = PhormiVpnStatePolicy.diagnostics(
            facts,
            verdict,
            PhormiVpnMonitor.boundClient(),
            PhormiVpnMonitor.installedClients()
        ) + "\n\nEmbedded engine\n" + embedded
        AlertDialog.Builder(this)
            .setTitle("VPN diagnostics")
            .setMessage(message)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun applyFilter() {
        val query = search.text?.toString().orEmpty()
        shown.clear()
        shown.addAll(allServers.filter { PhormiVpnSourcePolicy.matches(it, query) })
        adapter.notifyDataSetChanged()
        restoreCheckedRow()
        renderListStatus()
    }

    /** Keep the saved server marked after the list changes underneath it. */
    private fun restoreCheckedRow() {
        val savedIp = getSharedPreferences(PhormiVpnMonitor.PREFS, MODE_PRIVATE)
            .getString(PhormiVpnMonitor.KEY_IP, null)
        if (savedIp.isNullOrBlank()) return
        val index = shown.indexOfFirst { it.ip == savedIp }
        if (index >= 0) {
            listView.setItemChecked(index, true)
            if (selected == null) selected = shown[index]
        }
    }

    /**
     * Load the list.
     *
     * The feeds publish roughly a megabyte each, so a load is not free: a fresh cache is reused,
     * Text only data saver does not fetch at all unless the user asks, both sources are fetched
     * at once inside one budget, and each one reports separately when it fails.
     */
    private fun loadServers(forceRefresh: Boolean) {
        if (!listLoading.compareAndSet(false, true)) return
        val request = generation.incrementAndGet()
        loadingView.visibility = View.VISIBLE
        listView.visibility = View.GONE
        renderListStatus()
        val saverBlocks = !forceRefresh && PhormiDataSaver.settings(dataSaverMode()).blockImages
        coordinator.execute {
            val file = File(cacheDir, CACHE_FILE)
            val cached = readCache(file)
            val cacheAge = if (cached.isEmpty()) {
                null
            } else {
                (System.currentTimeMillis() - file.lastModified()).coerceAtLeast(0L)
            }
            if (!forceRefresh && (PhormiVpnSourcePolicy.cacheIsFresh(cacheAge) || saverBlocks)) {
                publish(request, cached, emptyList(), cacheAge, saverBlocked = saverBlocks)
                return@execute
            }
            val outcomes = fetchAll(request)
            if (request != generation.get()) return@execute
            val merged = PhormiVpnSourcePolicy.merge(outcomes)
            if (merged.isNotEmpty()) writeCache(file, merged)
            // A stale cache beats an empty screen, as long as the screen says it is stale.
            val list = if (merged.isEmpty()) cached else merged
            val age = if (merged.isEmpty() && cached.isNotEmpty()) cacheAge else null
            publish(request, list, outcomes, age, saverBlocked = false)
        }
    }

    private fun fetchAll(request: Int): List<PhormiVpnSourcePolicy.Outcome> {
        val sources = PhormiVpnSourcePolicy.sources
        val futures = sources.map { source -> fetchers.submit(Callable { fetch(source) }) }
        val deadline = System.currentTimeMillis() + PhormiVpnSourcePolicy.FETCH_TIMEOUT_MS
        return sources.mapIndexed { index, source ->
            val future = futures[index]
            try {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) throw TimeoutException("the fetch budget ran out")
                future.get(remaining, TimeUnit.MILLISECONDS)
            } catch (timeout: TimeoutException) {
                future.cancel(true)
                PhormiVpnSourcePolicy.Outcome(source, emptyList(), "timed out")
            } catch (error: Exception) {
                future.cancel(true)
                PhormiVpnSourcePolicy.Outcome(
                    source,
                    emptyList(),
                    PhormiVpnSourcePolicy.describeFailure(null, error.message ?: error.javaClass.simpleName)
                )
            }
        }
    }

    private fun fetch(source: PhormiVpnSourcePolicy.Source): PhormiVpnSourcePolicy.Outcome {
        val request = Request.Builder()
            .url(source.url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/csv, text/plain;q=0.9, */*;q=0.5")
            .build()
        return try {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@use PhormiVpnSourcePolicy.Outcome(
                        source,
                        emptyList(),
                        PhormiVpnSourcePolicy.describeFailure(response.code, null)
                    )
                }
                val body = response.body
                    ?: return@use PhormiVpnSourcePolicy.Outcome(source, emptyList(), "returned no body")
                val bytes = body.contentLength().coerceAtLeast(0L)
                val text = body.string()
                val servers = PhormiVpnSourcePolicy.parseCsv(text, source.label)
                val size = if (bytes > 0L) bytes else text.length.toLong()
                if (servers.isEmpty()) {
                    PhormiVpnSourcePolicy.Outcome(source, emptyList(), "published no usable servers", size)
                } else {
                    PhormiVpnSourcePolicy.Outcome(source, servers, null, size)
                }
            }
        } catch (error: Exception) {
            PhormiVpnSourcePolicy.Outcome(
                source,
                emptyList(),
                PhormiVpnSourcePolicy.describeFailure(null, error.message ?: error.javaClass.simpleName)
            )
        }
    }

    private fun readCache(file: File): List<PhormiVpnSourcePolicy.Server> = try {
        if (file.isFile && file.length() <= PhormiVpnSourcePolicy.MAX_CACHE_CHARS) {
            file.bufferedReader().use { PhormiVpnSourcePolicy.readCache(it) }
        } else emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    private fun writeCache(file: File, servers: List<PhormiVpnSourcePolicy.Server>) {
        try {
            file.bufferedWriter().use { PhormiVpnSourcePolicy.writeCache(it, servers) }
        } catch (_: Exception) {
            // A cache that cannot be written costs a download next time, nothing more.
        }
    }

    private fun publish(
        request: Int,
        servers: List<PhormiVpnSourcePolicy.Server>,
        outcomes: List<PhormiVpnSourcePolicy.Outcome>,
        cacheAge: Long?,
        saverBlocked: Boolean
    ) {
        if (request != generation.get()) return
        runOnUiThread {
            listLoading.set(false)
            if (request != generation.get() || isFinishing || isDestroyed) return@runOnUiThread
            allServers.clear()
            allServers.addAll(servers)
            listOutcomes = outcomes
            listAgeMs = cacheAge
            this.saverBlocked = saverBlocked
            loadingView.visibility = View.GONE
            listView.visibility = View.VISIBLE
            applyFilter()
            if (servers.isEmpty() && outcomes.isNotEmpty()) {
                Toast.makeText(
                    this,
                    "No free servers could be loaded: " + PhormiVpnSourcePolicy.sourceReport(outcomes),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
