package com.uong.phormi

/**
 * What the bottom-right of the keyboard holds: the line break, the editor action, or both.
 *
 * One key used to do both jobs. It showed the action the field declared — `Send`, `Go`,
 * `Search`, `Done` — and performed it, and it only ever committed a line break when there was
 * no action to perform. So in the one field that needs both, a multi-line message box that also
 * declares `Send`, the paragraph key and the send key could not exist at the same time: the
 * user either sent the message or gave up the line break, and the only way to write two
 * paragraphs was to type them somewhere else and paste.
 *
 * The two are not alternatives and never were. A line break is *text*; an action is a command
 * to the app. Whether each one belongs on the keyboard is a separate question with a separate
 * answer:
 *
 * - a line break belongs when the field can hold one, which is what `TYPE_TEXT_FLAG_MULTI_LINE`
 *   declares — offering it in a single-line field would commit a character the field strips;
 * - an action belongs when tapping it would actually do something, which is what the field's
 *   `imeOptions` and `actionLabel` declare — offering one that the keyboard cannot perform is a
 *   button that lies.
 *
 * Both answers can be yes, so [cluster] returns both keys, and takes the width from the space
 * key rather than from either of them: the space key is the widest thing in the row and the only
 * one that stays usable a little narrower.
 *
 * Pure Kotlin with no Android imports, so the whole rule runs on a plain JVM and a regression is
 * caught before it reaches a device.
 */
object PhormiKeyboardEnterKeys {

    /** The line break's glyph, and the label the action key falls back to when there is none. */
    const val NEWLINE_LABEL = "↵"

    /** What the line break key is called out loud: the glyph on its own is not a description. */
    const val NEWLINE_DESCRIPTION = "New line"

    /** Commits `"\n"`: text, and never a command to the app. */
    const val KIND_NEWLINE = "newline"

    /** Performs the action the field declared — `Send`, `Go`, `Search`, `Done`, `Next`. */
    const val KIND_ACTION = "action"

    /**
     * Sends `KEYCODE_ENTER`: a single-line field with no action declared. There is no line
     * break to commit and no command to perform, but Enter still has to reach the app, because
     * that is what a hardware keyboard would have sent.
     */
    const val KIND_ENTER = "enter"

    /** One key of the cluster: what it says, what it does, how much of the row it takes. */
    data class Key(val label: String, val weight: Float, val kind: String)

    /** The cluster, and what the space key gives up so that it fits. */
    data class Cluster(val keys: List<Key>, val spaceWeight: Float) {
        /** The line break key, or null when the field cannot hold one. */
        val newline: Key? get() = keys.firstOrNull { it.kind == KIND_NEWLINE }

        /** The key that reaches the app: the action, or Enter when there is no action. */
        val command: Key? get() = keys.firstOrNull { it.kind != KIND_NEWLINE }

        val hasNewline: Boolean get() = newline != null

        /** Both keys at once — the case that used to be impossible. */
        val hasBoth: Boolean get() = hasNewline && command?.kind == KIND_ACTION
    }

    /** The space key's weight when it has the row to itself. */
    const val SPACE_LETTERS = 3.2f
    const val SPACE_OTHER_PAGES = 4f

    /**
     * The space key's weight when the cluster needs two keys.
     *
     * The row's other keys are not touched: they are how the user changes page, punctuates and
     * deletes, and shrinking a letter-size key to make room for a second command key would cost
     * more than it buys. The space key is the widest thing in the row by a factor of three and
     * stays comfortably wider than any other key after giving up this much.
     */
    const val SPACE_LETTERS_SHARED = 2.7f
    const val SPACE_OTHER_PAGES_SHARED = 3.2f

    /** One command key's weight, when it is the only thing in the cluster. */
    const val SINGLE_WEIGHT = 1.4f

    /**
     * The action key gets a little more room when it shares the row on the letter page: its
     * label is a word, and that page has no backspace key in the bottom row to compete with.
     */
    const val ACTION_BESIDE_NEWLINE = 1.5f
    const val ACTION_BESIDE_NEWLINE_OTHER = 1.4f

    /**
     * The line break is a glyph, so it needs less width than a word does - but not less than a
     * letter key, because it is tapped as often as one in a message. The other pages carry a
     * backspace key in the same row, so they give the glyph a little more of a smaller budget.
     */
    const val NEWLINE_WEIGHT = 1f
    const val NEWLINE_WEIGHT_OTHER = 1.2f

    /**
     * Labels that are function keys rather than letters.
     *
     * One list, because two copies had already drifted — the keyboard named `=\<`, `123` and
     * `Previous` and the lettering rule did not — and because neither copy named `↵`, so the
     * line break key was drawn as though it were a letter and lettered larger than the backspace
     * key beside it. The disagreement about the words was latent, since a three-character label
     * is lettered the same either way; the disagreement about the glyph was on screen.
     */
    private val FUNCTION_LABELS = setOf(
        "Space", "⌫", NEWLINE_LABEL, "?123", "=\\<", "ABC", "123", "Symbols",
        "Enter", "Go", "Search", "Send", "Next", "Done", "Previous"
    )

    /**
     * Whether [label] is a function key rather than a character.
     *
     * Word labels are matched without regard to case, because the app writes them: a field may
     * hand the keyboard `send` in lower case, and a key that says `send` still has to fit its
     * word rather than be lettered like a letter. Casing is only relaxed for labels longer than
     * one character, so it can never collide with a letter key.
     */
    fun isFunctionKey(label: String): Boolean {
        val trimmed = label.trim()
        if (trimmed in FUNCTION_LABELS) return true
        return trimmed.length > 1 &&
            FUNCTION_LABELS.any { it.length > 1 && it.equals(trimmed, ignoreCase = true) }
    }

    /**
     * What the bottom-right of the keyboard holds for this field, on this page.
     *
     * @param actionText the label the field's action would carry (`Send`, `Go`, …) or [NEWLINE_LABEL]
     * @param canPerformAction whether tapping an action key would actually reach the app
     * @param multiLine whether the field can hold a line break at all
     * @param letterPage whether the row also carries the page keys of the letter layout, which
     *   are wider than the other pages' and leave the space key less to give
     */
    fun cluster(
        actionText: String,
        canPerformAction: Boolean,
        multiLine: Boolean,
        letterPage: Boolean
    ): Cluster {
        val label = actionText.trim().ifBlank { NEWLINE_LABEL }
        val both = canPerformAction && multiLine
        val space = when {
            both && letterPage -> SPACE_LETTERS_SHARED
            both -> SPACE_OTHER_PAGES_SHARED
            letterPage -> SPACE_LETTERS
            else -> SPACE_OTHER_PAGES
        }
        val keys = when {
            // The case that used to be impossible: a message box that declares Send needs a
            // line break to write the message and the action to send it.
            both && letterPage -> listOf(
                Key(NEWLINE_LABEL, NEWLINE_WEIGHT, KIND_NEWLINE),
                Key(label, ACTION_BESIDE_NEWLINE, KIND_ACTION)
            )
            both -> listOf(
                Key(NEWLINE_LABEL, NEWLINE_WEIGHT_OTHER, KIND_NEWLINE),
                Key(label, ACTION_BESIDE_NEWLINE_OTHER, KIND_ACTION)
            )
            canPerformAction -> listOf(Key(label, SINGLE_WEIGHT, KIND_ACTION))
            multiLine -> listOf(Key(NEWLINE_LABEL, SINGLE_WEIGHT, KIND_NEWLINE))
            else -> listOf(Key(NEWLINE_LABEL, SINGLE_WEIGHT, KIND_ENTER))
        }
        return Cluster(keys, space)
    }
}
