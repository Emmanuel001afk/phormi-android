package com.uong.phormi

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import okhttp3.OkHttpClient
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Disposable email: create a throwaway mailbox, read the message that arrives, take the code out
 * of it, and delete the mailbox.
 *
 * Three rules this screen is built around, each of which the previous version broke:
 *
 * - **It works without configuring anything.** Mail.tm and Mail.gw are public and need no API key,
 *   and they are tried in order so one having a bad day is not the user's problem. The self-hosted
 *   server this screen used to require is now an advanced option, and it has no pre-filled address
 *   - a default of `http://localhost:8080` pointed at the phone itself, where nothing listens.
 * - **The selection is stored state, not text on screen.** Which mailbox is current comes from
 *   [PhormiDisposableEmailStore.selected]; the status line is an output. Previously the status
 *   line *was* the identity, so once it displayed "Create failed: …" both Refresh and Delete
 *   matched nothing and returned without a word.
 * - **Every refusal is reported with its reason and its service.** Not "could not create mailbox"
 *   but which provider said what, and what Phormi did about it.
 */
class PhormiDisposableEmailActivity : Activity() {

    private val generation = AtomicInteger(0)
    private val executor = Executors.newSingleThreadExecutor(daemonThreads("phormi-disposable-email"))
    private val engine: PhormiDisposableEmailEngine by lazy {
        PhormiDisposableEmailEngine(
            OkHttpClient.Builder()
                .connectTimeout(PhormiDisposableEmailPolicy.CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(PhormiDisposableEmailPolicy.READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
                // A credential is attached to these requests, so a redirect must not be followed
                // into replaying it at a host Phormi did not choose.
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        )
    }

    private lateinit var providerSpinner: Spinner
    private lateinit var mailboxSpinner: Spinner
    private lateinit var statusLine: TextView
    private lateinit var inboxLine: TextView
    private lateinit var codeBox: TextView
    private lateinit var messagesView: TextView
    private lateinit var createButton: Button
    private lateinit var refreshButton: Button
    private lateinit var deleteButton: Button
    private lateinit var copyAddressButton: Button
    private lateinit var copyCodeButton: Button
    private lateinit var openInboxButton: Button
    private lateinit var advancedToggle: Button
    private lateinit var advancedPanel: LinearLayout
    private lateinit var serverInput: EditText
    private lateinit var apiKeyInput: EditText

    private var lastCode: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
        applyState()
        val selected = PhormiDisposableEmailStore.selected(this)
        if (selected != null) checkAliveThenRefresh(selected) else refreshInbox()
    }

    // --- layout ----------------------------------------------------------------------------------

    private fun render() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 28, 28, 28)
            setBackgroundColor(PhormiUiColors.background(this@PhormiDisposableEmailActivity))
        }

        root.addView(
            TextView(this).apply {
                text = "Disposable email"
                textSize = 23f
                setTextColor(PhormiUiColors.text(this@PhormiDisposableEmailActivity))
                setPadding(0, 0, 0, 8)
            }
        )
        root.addView(
            TextView(this).apply {
                text = "Creates a throwaway inbox on a public service, waits for the message, " +
                    "puts the verification code at the top, and deletes the inbox when you are done. " +
                    "Nothing needs configuring. Mail goes through that service, not through Phormi - " +
                    "so never use it for anything you would not say aloud."
                setTextColor(PhormiUiColors.secondary(this@PhormiDisposableEmailActivity))
                setPadding(0, 0, 0, 16)
            }
        )

        providerSpinner = Spinner(this)
        root.addView(providerSpinner)
        root.addView(spacer(10))

        createButton = Button(this).apply {
            text = "Create a mailbox"
            setOnClickListener { createMailbox() }
        }
        root.addView(createButton)

        mailboxSpinner = Spinner(this)
        mailboxSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long
            ) {
                if (rendering) return
                val key = mailboxKeys.getOrNull(position) ?: return
                if (PhormiDisposableEmailStore.selectedId(this@PhormiDisposableEmailActivity) == key) return
                PhormiDisposableEmailStore.select(this@PhormiDisposableEmailActivity, key)
                applyState()
                PhormiDisposableEmailStore.find(this@PhormiDisposableEmailActivity, key)
                    ?.let { checkAliveThenRefresh(it) }
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        root.addView(mailboxSpinner)
        root.addView(spacer(6))

        statusLine = TextView(this).apply {
            textSize = 15f
            setTextColor(PhormiUiColors.accent(this@PhormiDisposableEmailActivity))
            setPadding(0, 8, 0, 4)
        }
        root.addView(statusLine)

        inboxLine = TextView(this).apply {
            textSize = 14f
            setTextColor(PhormiUiColors.secondary(this@PhormiDisposableEmailActivity))
            setPadding(0, 0, 0, 8)
        }
        root.addView(inboxLine)

        codeBox = TextView(this).apply {
            textSize = 26f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(PhormiUiColors.success(this@PhormiDisposableEmailActivity))
            setPadding(0, 10, 0, 10)
            visibility = View.GONE
        }
        root.addView(codeBox)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        copyCodeButton = Button(this).apply {
            text = "Copy code"
            isEnabled = false
            setOnClickListener { copy(lastCode, "Verification code copied") }
        }
        copyAddressButton = Button(this).apply {
            text = "Copy address"
            setOnClickListener {
                copy(PhormiDisposableEmailStore.selected(this@PhormiDisposableEmailActivity)?.address, "Address copied")
            }
        }
        refreshButton = Button(this).apply {
            text = "Refresh inbox"
            setOnClickListener { refreshInbox() }
        }
        deleteButton = Button(this).apply {
            text = "Delete mailbox"
            setOnClickListener { deleteMailbox() }
        }
        actions.addView(copyCodeButton)
        actions.addView(copyAddressButton)
        actions.addView(refreshButton)
        actions.addView(deleteButton)
        root.addView(actions)

        openInboxButton = Button(this).apply {
            text = "Open this inbox in the browser"
            setOnClickListener { openWebInbox() }
        }
        root.addView(openInboxButton)

        advancedToggle = Button(this).apply {
            text = "Use your own server instead"
            setOnClickListener {
                advancedPanel.visibility = if (advancedPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }
        root.addView(advancedToggle)

        advancedPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        advancedPanel.addView(
            TextView(this).apply {
                text = "Advanced: a MailTub server you run yourself. Leave this alone unless you " +
                    "have one - the public services above need no setup."
                setTextColor(PhormiUiColors.secondary(this@PhormiDisposableEmailActivity))
                setPadding(0, 8, 0, 8)
            }
        )
        serverInput = EditText(this).apply {
            hint = "https://mail.example.com"
            setSingleLine(true)
            setText(PhormiDisposableEmailStore.server(this@PhormiDisposableEmailActivity))
            setTextColor(PhormiUiColors.text(this@PhormiDisposableEmailActivity))
        }
        advancedPanel.addView(serverInput)
        apiKeyInput = EditText(this).apply {
            hint = "Server API key (optional)"
            setSingleLine(true)
            setText(PhormiDisposableEmailStore.apiKey(this@PhormiDisposableEmailActivity))
            setTextColor(PhormiUiColors.text(this@PhormiDisposableEmailActivity))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        advancedPanel.addView(apiKeyInput)
        advancedPanel.addView(
            Button(this).apply {
                text = "Save server"
                setOnClickListener { saveServer() }
            }
        )
        root.addView(advancedPanel)

        messagesView = TextView(this).apply {
            textSize = 14f
            setTextColor(PhormiUiColors.text(this@PhormiDisposableEmailActivity))
            setPadding(0, 14, 0, 14)
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this)
        scroll.addView(messagesView)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        setContentView(root)
    }

    private fun spacer(height: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, height)
    }

    private fun daemonThreads(name: String) = ThreadFactory { runnable ->
        Thread(runnable, name).apply { isDaemon = true }
    }

    // --- state -----------------------------------------------------------------------------------

    private var mailboxKeys: List<String> = emptyList()

    /**
     * Setting a Spinner's adapter fires its selection listener, and that listener renders again.
     * It converges, but only by coincidence of the selection already matching - so the render pass
     * is explicitly marked and the listener ignores it.
     */
    private var rendering = false

    /** Render from stored state. Nothing here reads a TextView to decide what is true. */
    private fun applyState() {
        rendering = true
        try {
            renderState()
        } finally {
            rendering = false
        }
    }

    private fun renderState() {
        val records = PhormiDisposableEmailStore.list(this)
        mailboxKeys = records.map { it.key }
        val selected = PhormiDisposableEmailStore.selected(this)

        val choices = buildList {
            add(AUTO_LABEL)
            PhormiDisposableEmailPolicy.PUBLIC_PROVIDERS.forEach { add(it.label) }
            val server = PhormiDisposableEmailStore.server(this@PhormiDisposableEmailActivity)
            if (server.isNotBlank()) add(PhormiDisposableEmailPolicy.selfHosted(server).label)
        }
        val keepProvider = providerSpinner.selectedItemPosition
        providerSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, choices)
        if (keepProvider in choices.indices) providerSpinner.setSelection(keepProvider)

        if (records.isEmpty()) {
            mailboxSpinner.visibility = View.GONE
        } else {
            mailboxSpinner.visibility = View.VISIBLE
            mailboxSpinner.adapter = ArrayAdapter(
                this, android.R.layout.simple_spinner_dropdown_item,
                records.map { record ->
                    val checked = if (record.wasAlive) "" else " (not there last time Phormi looked)"
                    "${record.address} · ${record.providerLabel}$checked"
                }
            )
            val index = records.indexOfFirst { it.key == selected?.key }
            mailboxSpinner.setSelection(if (index < 0) 0 else index)
        }

        val now = System.currentTimeMillis()
        statusLine.text = when {
            selected == null -> "No mailbox yet. Create one - it takes a second and needs no account."
            // Not a deletion claim: wasAlive=false only means the service did not confirm it the
            // last time Phormi asked, which is not the same thing and must not be said as though
            // it were.
            !selected.wasAlive && selected.lastCheckedAt > 0 ->
                "${selected.address} on ${selected.providerLabel}, but the service did not confirm it " +
                    "${PhormiDisposableEmailPolicy.ageWords(now - selected.lastCheckedAt)} ago when Phormi last looked."
            else -> PhormiDisposableEmailPolicy.mailboxLine(
                selected.address, selected.providerLabel, "", now, false
            ) + staleness(selected, now)
        }

        val hasMailbox = selected != null
        refreshButton.isEnabled = hasMailbox
        deleteButton.isEnabled = hasMailbox
        copyAddressButton.isEnabled = hasMailbox
        openInboxButton.isEnabled = hasMailbox
        if (!hasMailbox) {
            lastCode = null
            codeBox.visibility = View.GONE
            copyCodeButton.isEnabled = false
            messagesView.text = ""
            inboxLine.text = ""
        }
    }

    private fun staleness(record: PhormiDisposableEmailStore.Record, now: Long): String {
        if (!PhormiDisposableEmailPolicy.isStale(record.createdAt, now)) return ""
        val age = PhormiDisposableEmailPolicy.ageWords(now - record.createdAt)
        return " Created $age ago - disposable mailboxes are deleted by the service, so this one " +
            "may already be gone."
    }

    private fun chosenProviders(): List<PhormiDisposableEmailPolicy.Provider> {
        val server = PhormiDisposableEmailStore.server(this)
        val selfHosted = if (server.isBlank()) null else PhormiDisposableEmailPolicy.selfHosted(server)
        val position = providerSpinner.selectedItemPosition
        val label = providerSpinner.selectedItem?.toString().orEmpty()
        return when {
            label == AUTO_LABEL -> PhormiDisposableEmailPolicy.PUBLIC_PROVIDERS + listOfNotNull(selfHosted)
            selfHosted != null && label == selfHosted.label -> listOf(selfHosted)
            position == 0 -> PhormiDisposableEmailPolicy.PUBLIC_PROVIDERS + listOfNotNull(selfHosted)
            else -> PhormiDisposableEmailPolicy.PUBLIC_PROVIDERS.filter { it.label == label }
                .ifEmpty { PhormiDisposableEmailPolicy.PUBLIC_PROVIDERS }
        }
    }

    // --- actions ---------------------------------------------------------------------------------

    private fun createMailbox() {
        val request = generation.incrementAndGet()
        createButton.isEnabled = false
        statusLine.text = "Creating a mailbox…"
        val providers = chosenProviders()
        val apiKey = PhormiDisposableEmailStore.apiKey(this)
        executor.execute {
            val result = engine.create(providers, apiKey)
            if (request != generation.get()) return@execute
            runOnUiThread {
                createButton.isEnabled = true
                if (request != generation.get() || isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is PhormiDisposableEmailEngine.Created.Ok -> {
                        PhormiDisposableEmailStore.add(this, result.mailbox)
                        applyState()
                        toast("Mailbox created on ${result.mailbox.provider.label}")
                        result.note?.let { inboxLine.text = it }
                        loadInbox(PhormiDisposableEmailStore.selected(this), request)
                    }

                    is PhormiDisposableEmailEngine.Created.Failed -> {
                        applyState()
                        statusLine.text = "No mailbox was created."
                        inboxLine.text = result.failures.map { it.message }.distinct().joinToString("\n")
                    }
                }
            }
        }
    }

    private fun checkAliveThenRefresh(record: PhormiDisposableEmailStore.Record) {
        val request = generation.incrementAndGet()
        statusLine.text = "Checking ${record.address}…"
        executor.execute {
            val alive = engine.alive(record.toMailbox())
            PhormiDisposableEmailStore.markChecked(this, record.key, alive, System.currentTimeMillis())
            if (request != generation.get()) return@execute
            runOnUiThread {
                if (request != generation.get() || isFinishing || isDestroyed) return@runOnUiThread
                applyState()
                if (!alive) {
                    statusLine.text = "${record.address} is no longer on ${record.providerLabel}."
                    inboxLine.text = "Disposable mailboxes are deleted by the service on their own " +
                        "schedule. Create a new one to keep going."
                    messagesView.text = ""
                    return@runOnUiThread
                }
                loadInbox(record, request)
            }
        }
    }

    private fun refreshInbox() {
        val record = PhormiDisposableEmailStore.selected(this)
        if (record == null) {
            statusLine.text = "No mailbox yet. Create one first."
            return
        }
        loadInbox(record, generation.incrementAndGet())
    }

    private fun loadInbox(record: PhormiDisposableEmailStore.Record?, request: Int) {
        if (record == null) {
            statusLine.text = "No mailbox is selected."
            return
        }
        refreshButton.isEnabled = false
        inboxLine.text = "Refreshing ${record.address}…"
        executor.execute {
            val result = engine.read(record.toMailbox())
            if (result is PhormiDisposableEmailEngine.Read.Ok) {
                PhormiDisposableEmailStore.markChecked(this, record.key, true, System.currentTimeMillis())
            } else if (result is PhormiDisposableEmailEngine.Read.Failed && result.failure.mailboxGone) {
                PhormiDisposableEmailStore.markChecked(this, record.key, false, System.currentTimeMillis())
            }
            if (request != generation.get()) return@execute
            runOnUiThread {
                refreshButton.isEnabled = true
                if (request != generation.get() || isFinishing || isDestroyed) return@runOnUiThread
                applyState()
                when (result) {
                    is PhormiDisposableEmailEngine.Read.Ok -> showInbox(result.inbox)
                    is PhormiDisposableEmailEngine.Read.Failed -> {
                        inboxLine.text = result.failure.message
                        messagesView.text = ""
                        lastCode = null
                        codeBox.visibility = View.GONE
                        copyCodeButton.isEnabled = false
                    }
                }
            }
        }
    }

    private fun showInbox(inbox: PhormiDisposableEmailEngine.Inbox) {
        val summaries = inbox.messages.map { it.summary }
        val read = PhormiDisposableEmailPolicy.sizeWords(inbox.bytesRead)
        val counted = if (inbox.totalItems > summaries.size) {
            "showing ${summaries.size} of ${inbox.totalItems}"
        } else {
            PhormiDisposableEmailPolicy.inboxLine(summaries, inbox.provider.label)
        }
        inboxLine.text = "$counted · $read read"

        // The code is the reason the screen is open, so it leads - but only when one was found
        // with enough confidence to be worth pasting into a form.
        val found = inbox.messages.firstNotNullOfOrNull { it.code }
        lastCode = found
        if (found == null) {
            codeBox.visibility = View.GONE
            copyCodeButton.isEnabled = false
        } else {
            codeBox.visibility = View.VISIBLE
            codeBox.text = "Code: $found"
            copyCodeButton.isEnabled = true
        }

        messagesView.text = if (inbox.messages.isEmpty()) {
            "Nothing has arrived yet. Tap Refresh inbox after the site sends the message."
        } else {
            buildString {
                inbox.messages.forEach { message ->
                    val summary = message.summary
                    val when_ = PhormiDisposableEmailPolicy.ageOf(summary.createdAt, System.currentTimeMillis())
                    append(if (summary.seen) "Read" else "New").append(" · ")
                    append(summary.sender).append('\n')
                    append(summary.subject).append('\n')
                    if (when_.isNotBlank()) append(when_).append(" ago")
                    if (summary.size > 0) {
                        if (when_.isNotBlank()) append(" · ")
                        append(PhormiDisposableEmailPolicy.sizeWords(summary.size))
                    }
                    if (summary.hasAttachments) append(" · has attachments")
                    append("\n\n")
                    message.code?.let { append("Code: ").append(it).append("\n\n") }
                    val body = message.body.display
                    append(
                        when {
                            body.isNotBlank() -> body
                            summary.intro.isNotBlank() -> summary.intro
                            else -> "(this message has no readable text)"
                        }
                    )
                    message.body.attachments.forEach { attachment ->
                        append("\nAttachment: ").append(attachment.filename)
                        if (attachment.contentType.isNotBlank()) append(" (").append(attachment.contentType).append(')')
                        if (attachment.size > 0) append(" ").append(PhormiDisposableEmailPolicy.sizeWords(attachment.size))
                    }
                    append("\n\n────────────\n\n")
                }
            }
        }
    }

    private fun deleteMailbox() {
        val record = PhormiDisposableEmailStore.selected(this)
        if (record == null) {
            // Said out loud. The old build returned here in silence, so the button looked broken.
            statusLine.text = "There is no mailbox to delete."
            return
        }
        val request = generation.incrementAndGet()
        deleteButton.isEnabled = false
        statusLine.text = "Deleting ${record.address}…"
        executor.execute {
            val result = engine.delete(record.toMailbox())
            if (request != generation.get()) return@execute
            runOnUiThread {
                deleteButton.isEnabled = true
                if (request != generation.get() || isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is PhormiDisposableEmailEngine.Read.Ok -> {
                        PhormiDisposableEmailStore.remove(this, record.key)
                        lastCode = null
                        codeBox.visibility = View.GONE
                        copyCodeButton.isEnabled = false
                        messagesView.text = ""
                        applyState()
                        statusLine.text = "${record.address} was deleted."
                        inboxLine.text = ""
                        toast("Mailbox deleted")
                    }

                    is PhormiDisposableEmailEngine.Read.Failed -> {
                        applyState()
                        statusLine.text = result.failure.message
                        inboxLine.text = "The mailbox is still listed here. Phormi could not reach " +
                            "${record.providerLabel} to remove it."
                    }
                }
            }
        }
    }

    private fun saveServer() {
        val server = serverInput.text.toString()
        val problem = PhormiDisposableEmailPolicy.serverProblem(server)
        if (server.isNotBlank() && problem != null) {
            // Refused with the reason, rather than saved and then failed obscurely at request time.
            statusLine.text = problem
            return
        }
        PhormiDisposableEmailStore.saveConfig(this, server, apiKeyInput.text.toString())
        applyState()
        toast(if (server.isBlank()) "Server cleared" else "Server saved")
    }

    private fun openWebInbox() {
        val record = PhormiDisposableEmailStore.selected(this) ?: return
        val url = record.webInbox
        if (url.isBlank()) {
            statusLine.text = "That mailbox has no web inbox to open."
            return
        }
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure {
            statusLine.text = "Nothing on this device can open $url."
        }
    }

    private fun copy(value: String?, confirmation: String) {
        if (value.isNullOrBlank()) {
            toast("There is nothing to copy")
            return
        }
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("Phormi disposable email", value))
        toast(confirmation)
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        generation.incrementAndGet()
        executor.shutdownNow()
        super.onDestroy()
    }

    private companion object {
        const val AUTO_LABEL = "Automatic (try each service)"
    }
}
