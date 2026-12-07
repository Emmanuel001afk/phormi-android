package com.uong.phormi

import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * Named browsing environments. Each environment has separate WebView cookies,
 * storage and site sessions, so one website can hold two different accounts at once.
 *
 * The screen answers three questions the previous one left to guesswork: how many
 * tabs each environment holds, when it was last used, and what deleting it would
 * cost. Every decision - the list, the counts summary, whether a delete may happen,
 * whether a name is usable, what typed text becomes - is made in
 * [PhormiEnvironmentPolicy] and [PhormiNetworkPolicy], so this class only renders.
 *
 * This screen also provides a simple URL launcher for legitimate manual testing
 * inside the selected environment.
 */
class TabEnvironmentActivity : AppCompatActivity() {
    private lateinit var list: LinearLayout
    private lateinit var launchButton: Button
    private lateinit var newButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    override fun onResume() {
        super.onResume()
        // Tab counts come from the saved session, which the browser updates while it
        // runs; a screen left open behind it would otherwise show stale counts.
        if (::list.isInitialized) renderProfiles()
    }

    private fun render() {
        val supported = PhormiEnvironmentManager.isSupported()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            setBackgroundColor(PhormiUiColors.background(this@TabEnvironmentActivity))
        }
        root.addView(TextView(this).apply {
            // Same wording as the menu entry that opens this screen.
            text = "Browsing environments"
            textSize = 24f
            setTextColor(PhormiUiColors.text(this@TabEnvironmentActivity))
        })
        root.addView(TextView(this).apply {
            text = "Each environment has separate website cookies and storage, so the same website can hold " +
                "different legitimate accounts in different environments. While a tab is using one, its name " +
                "appears at the end of the address bar."
            textSize = 14f
            setTextColor(PhormiUiColors.secondary(this@TabEnvironmentActivity))
            setPadding(0, 10, 0, 10)
        })

        val url = EditText(this).apply {
            hint = "Paste a website, a LAN address, or search"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        root.addView(url, LinearLayout.LayoutParams(-1, -2))
        launchButton = Button(this).apply {
            text = "Open in selected environment"
            setOnClickListener {
                val target = PhormiNetworkPolicy.launchTarget(url.text.toString())
                if (target.isBlank()) {
                    // The old code prefixed https:// to anything, so a LAN box on port
                    // 8080 was asked for TLS and a typed phrase became a dead host.
                    Toast.makeText(
                        this@TabEnvironmentActivity,
                        "That address cannot be opened here. Enter a website address, or a phrase to search for.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@setOnClickListener
                }
                val selected = PhormiEnvironmentManager.selectedEnvironment(this@TabEnvironmentActivity)
                // No ensure()/touch() here: the browser applies the environment to the
                // new tab's WebView and dates it, and says so if that fails. Doing it
                // twice from this side would only hide which step broke.
                startActivity(android.content.Intent(this@TabEnvironmentActivity, MainActivity::class.java).apply {
                    addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra("open_url", target)
                    putExtra("open_profile", selected)
                })
                Toast.makeText(this@TabEnvironmentActivity, "Opening in $selected", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
        root.addView(launchButton, LinearLayout.LayoutParams(-1, -2))
        root.addView(TextView(this).apply {
            text = "An environment that has not been used for 30 days is retired automatically. An environment " +
                "with open tabs never is, and none can be deleted while a tab still uses it."
            textSize = 12f
            setTextColor(PhormiUiColors.secondary(this@TabEnvironmentActivity))
            setPadding(0, 8, 0, 16)
        })

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        newButton = Button(this).apply {
            isEnabled = supported
            alpha = if (supported) 1f else 0.45f
            text = if (supported) "New environment" else "New environment (not supported by this WebView)"
            setOnClickListener { promptNewEnvironment() }
        }
        root.addView(newButton, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        renderProfiles()
    }

    private fun renderProfiles() {
        list.removeAllViews()
        val supported = PhormiEnvironmentManager.isSupported()
        if (!supported) {
            list.addView(TextView(this).apply {
                text = "Separate environments are not supported by this WebView version. Every tab uses the default environment."
                setTextColor(PhormiUiColors.danger(this@TabEnvironmentActivity))
            })
            launchButton.text = "Open in the default environment"
            return
        }
        val now = System.currentTimeMillis()
        val rows = PhormiEnvironmentPolicy.rows(
            names = PhormiEnvironmentManager.list(),
            openTabs = PhormiEnvironmentManager.openProfiles(this),
            lastUsedMillis = PhormiEnvironmentManager.lastUsed(this),
            selected = PhormiEnvironmentManager.selectedEnvironment(this),
            now = now
        )
        rows.filter { it.selected }.forEach { launchButton.text = "Open in ${it.name}" }
        rows.forEach { row ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 10, 0, 10)
            }
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            head.addView(TextView(this).apply {
                text = if (row.selected) "${row.name}  ✓" else row.name
                textSize = 17f
                setTextColor(PhormiUiColors.text(this@TabEnvironmentActivity))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            if (PhormiEnvironmentPolicy.isManaged(row.name)) {
                head.addView(Button(this).apply {
                    text = "Delete"
                    // A disabled-looking Delete would hide the reason; tapping states it.
                    setOnClickListener { confirmDelete(row.name) }
                })
            }
            card.addView(head)
            card.addView(TextView(this).apply {
                text = row.summary
                textSize = 12f
                setTextColor(PhormiUiColors.secondary(this@TabEnvironmentActivity))
                setPadding(0, 2, 0, 0)
            })
            card.setOnClickListener {
                PhormiEnvironmentManager.selectEnvironment(this@TabEnvironmentActivity, row.name)
                Toast.makeText(
                    this@TabEnvironmentActivity,
                    "New tabs and the URL launcher will use ${row.name}",
                    Toast.LENGTH_SHORT
                ).show()
                renderProfiles()
            }
            list.addView(card)
        }
    }

    /**
     * Deleting an environment destroys its cookies and saved logins, so it is refused
     * while tabs still belong to it, and confirmed when it does not.
     *
     * The count is read again here rather than taken from the rendered row: the browser
     * can open a tab in this environment between the render and the tap.
     */
    private fun confirmDelete(name: String) {
        val open = PhormiEnvironmentManager.openProfiles(this)
            .filter { PhormiEnvironmentPolicy.normalize(it.key) == name }
            .values.sum()
        val refusal = PhormiEnvironmentPolicy.refusal(name, open)
        if (refusal != null) {
            Toast.makeText(this, refusal, Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Delete $name?")
            .setMessage(
                "This removes the cookies, saved logins and site data inside $name. Websites in it will sign " +
                    "you out, and it cannot be undone."
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                if (PhormiEnvironmentManager.delete(name)) {
                    // Only move the selection after a delete that actually happened, so
                    // a refusal never silently changes which environment new tabs use.
                    if (PhormiEnvironmentManager.selectedEnvironment(this) == name) {
                        PhormiEnvironmentManager.selectEnvironment(this, PhormiEnvironmentPolicy.DEFAULT)
                    }
                    Toast.makeText(this, "$name deleted", Toast.LENGTH_SHORT).show()
                    renderProfiles()
                } else {
                    Toast.makeText(
                        this,
                        "The WebView still holds $name. Close its tabs and try again.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }.show()
    }

    private fun promptNewEnvironment() {
        val input = EditText(this).apply { hint = "Environment name"; setSingleLine(true) }
        AlertDialog.Builder(this)
            .setTitle("Create environment")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Create") { _, _ ->
                val proposed = input.text.toString()
                val problem = PhormiEnvironmentPolicy.nameProblem(proposed, PhormiEnvironmentManager.list())
                if (problem != null) {
                    Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val name = PhormiEnvironmentPolicy.normalize(proposed)
                if (PhormiEnvironmentManager.ensure(name, this)) {
                    PhormiEnvironmentManager.selectEnvironment(this, name)
                    renderProfiles()
                } else {
                    Toast.makeText(this, "Could not create environment", Toast.LENGTH_SHORT).show()
                }
            }.show()
    }
}
