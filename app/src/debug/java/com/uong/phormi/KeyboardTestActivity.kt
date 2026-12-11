package com.uong.phormi

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatEditText

/** Debug-only editor fixture. Not part of the release APK. */
class KeyboardTestActivity : Activity() {
    lateinit var editor: EditText
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        editor = ComposerEditText(this).apply {
            contentDescription = "Typing test field"
            // The extras let a test build the field it needs to ask about: a single-line field
            // that declares Done (the default, and what the sizing test has always used), or a
            // multi-line message box that declares an action - the field that needs a line break
            // *and* the action on the keyboard at the same time.
            val multiline = intent.getBooleanExtra("multiline", false)
            intentMultiLine = multiline
            val type = intent.getIntExtra("input_type", InputType.TYPE_CLASS_TEXT)
            setSingleLine(!multiline)
            // A multi-line box does not need setHorizontallyScrolling(false) - and TextView has
            // no getter for it, so the property form does not compile: the setter is one-way.
            if (multiline) maxLines = 4
            // Set last: setSingleLine rewrites the input type, and the keyboard reads this one.
            inputType = if (multiline) type or InputType.TYPE_TEXT_FLAG_MULTI_LINE else type
            imeOptions = intent.getIntExtra("ime_action", EditorInfo.IME_ACTION_DONE)
        }
        setContentView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(editor) })
        editor.requestFocus()
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) editor.post {
            editor.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    /**
     * A multi-line editor that declares an action the way a composer does.
     *
     * `TextView` adds `IME_FLAG_NO_ENTER_ACTION` to every multi-line field's `EditorInfo`: the
     * platform telling a keyboard that Enter breaks a line here and the declared action is not
     * the keyboard's to perform. That is why the two keys never appeared together - the flag
     * answered the question before the keyboard was asked it. A field that wants both, Compose's
     * `imeAction = Send` on a multi-line field or a page's `<textarea enterkeyhint="send">`,
     * reports the action without that flag, and a fixture that cannot be such a field cannot
     * show both keys on a device however right the keyboard's rule is. So the multi-line
     * fixture clears the flag; the single-line fixture every existing test uses is untouched.
     *
     * An `AppCompatEditText` because the app's theme is MaterialComponents and lint holds every
     * custom view to the AppCompat base: this one is debug-only and never inflated into the
     * browser's UI, but the rule is not about where a view ends up.
     */
    class ComposerEditText(context: Context) : AppCompatEditText(context) {
        /** Set by the activity before the field is ever focused, so the connection knows. */
        var intentMultiLine = false

        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
            val connection = super.onCreateInputConnection(outAttrs)
            if (intentMultiLine) {
                outAttrs.imeOptions = outAttrs.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION.inv()
            }
            return connection
        }
    }
}
