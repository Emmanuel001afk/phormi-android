package com.uong.phormi

import android.text.InputType

/** Pure text rules shared by the IME and regression tests. Offsets are UTF-16 offsets. */
object PhormiKeyboardInputRules {
    /**
     * Secret fields, from the raw inputType bits: text and numeric passwords, including the
     * visible and web variants. Nothing is ever *learned* in them, and draft rescue, recent
     * emoji, clipboard capture, AI context and voice typing all stay away. Suggestions still
     * run in the visible variant — see [isSecretInput] for the masked-only gate.
     */
    fun isPasswordInput(inputType: Int): Boolean {
        val kind = inputType and InputType.TYPE_MASK_CLASS
        return if (kind == InputType.TYPE_CLASS_NUMBER)
            inputType and InputType.TYPE_MASK_VARIATION == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else kind == InputType.TYPE_CLASS_TEXT && inputType and InputType.TYPE_MASK_VARIATION in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
    }

    /** Address fields (URI, e-mail): kept out of personalized learning, never out of function. */
    fun isUriLikeInput(inputType: Int): Boolean =
        inputType and InputType.TYPE_MASK_VARIATION in setOf(
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)

    /**
     * Masked secret fields only (text/web/number passwords). These are the one declaration that
     * keeps predictions off: autocorrecting a hidden password can silently change it. Visible
     * passwords, search boxes that beg for no suggestions, address bars — all still get function;
     * only what they may *remember* stays restricted.
     */
    fun isSecretInput(inputType: Int): Boolean {
        val kind = inputType and InputType.TYPE_MASK_CLASS
        return if (kind == InputType.TYPE_CLASS_NUMBER)
            inputType and InputType.TYPE_MASK_VARIATION == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else kind == InputType.TYPE_CLASS_TEXT && inputType and InputType.TYPE_MASK_VARIATION in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
    }

    /**
     * Whether suggestions and autocorrect run in a field of this input type. They are function,
     * not memory: they read nothing about the user, so they also run in fields that forbid
     * personalized learning (search boxes, incognito, banking) — exactly like Gboard, which keeps
     * correcting there while writing nothing. Only **masked** secrets (see [isSecretInput]) and
     * non-text classes switch them off: an address bar, a search box that asks for no
     * suggestions and a visible password field are all function, not memory. Every *write* path
     * stays gated separately on `PhormiKeyboardTextEngine.allowsPersonalizedLearning`, which
     * still refuses passwords, address fields and the no-personalized-learning flag.
     */
    fun predictsForInput(inputType: Int): Boolean = predictionBlockerFor(inputType) == null

    /**
     * Why predictions are off for a field of this input type, or null when they are on.
     * The suggestion strip surfaces this so "off" is always explained, never mysterious.
     * Product rule: every text field gets suggestions and autocorrect — including search boxes
     * that beg for no suggestions, visible passwords and address bars — except masked secret
     * fields (where a "correction" could silently change a password) and non-text classes
     * (numbers, phone, dates), where word predictions are meaningless.
     */
    fun predictionBlockerFor(inputType: Int): String? = when {
        isSecretInput(inputType) -> "password field"
        (inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT -> "not a text field"
        else -> null
    }
    fun isWordPart(c: Char): Boolean = c.isLetter() || c == '\'' || c == '’' ||
        Character.getType(c) in setOf(Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt())

    fun currentWord(before: String): String = before.takeLastWhile(::isWordPart).takeLast(96)

    /**
     * True when the word being typed opens a sentence, a line or the whole field, so a capital letter
     * is expected there. A capitalised word anywhere else is a name, not a typo ("Meet Femi" vs "Femi is here").
     */
    fun startsSentence(before: String): Boolean {
        val prior = before.dropLast(currentWord(before).length)
        val line = prior.substringAfterLast('\n').substringAfterLast('\r')
            .trimEnd { it.isWhitespace() || it in "\"'”’)]»" }
        return line.isEmpty() || line.last() in ".!?…"
    }

    /** Delete one extended emoji/marked-letter cluster, not half a surrogate pair. */
    fun deletionLength(before: String): Int {
        if (before.isEmpty()) return 0
        fun previous(index: Int) = index - Character.charCount(before.codePointBefore(index))
        fun extender(cp: Int) = Character.getType(cp) in setOf(Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt()) ||
            cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F || cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF
        var start = previous(before.length)
        val last = before.codePointAt(start)
        if (last == 10 && start > 0 && before[start - 1] == '\r') return 2
        if (last in 0x1F1E6..0x1F1FF) {
            var count = 1
            var i = start
            while (i > 0 && before.codePointBefore(i) in 0x1F1E6..0x1F1FF) { count++; i = previous(i) }
            return if (count % 2 == 0) before.length - previous(start) else before.length - start
        }
        while (start > 0 && extender(before.codePointAt(start))) start = previous(start)
        while (start > 0 && before.codePointBefore(start) == 0x200D) {
            start = previous(start)
            if (start > 0) start = previous(start)
            while (start > 0 && extender(before.codePointAt(start))) start = previous(start)
        }
        return before.length - start
    }
}
