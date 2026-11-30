package com.uong.phormi

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Offline-first multilingual text engine with learning and system spellchecker fallback. */
object PhormiKeyboardTextEngine {
    private const val PREFS = "phormi_keyboard_text"
    private const val KEY_LEARNED = "learned_words"
    private const val KEY_BIGRAMS = "next_words"
    private const val KEY_CORRECTIONS = "learned_corrections"
    private const val KEY_IGNORED = "ignored_corrections"
    private const val MAX_LEARNED = 2000
    private const val MAX_BIGRAMS = 4000
    private const val MAX_CORRECTIONS = 800

    private val correctionsByLanguage = mapOf(
        "en" to mapOf("teh" to "the", "taht" to "that", "adn" to "and", "hte" to "the", "recieve" to "receive", "seperate" to "separate", "definately" to "definitely", "becuase" to "because", "adress" to "address", "thier" to "their", "wierd" to "weird", "untill" to "until", "tomorow" to "tomorrow", "dont" to "don't", "cant" to "can't", "wont" to "won't", "im" to "I'm", "ive" to "I've", "youre" to "you're", "thats" to "that's"),
        "fr" to mapOf("bonjou" to "bonjour", "merc" to "merci", "commen" to "comment", "beaucou" to "beaucoup", "parceque" to "parce que", "vraimen" to "vraiment", "desole" to "désolé"),
        "es" to mapOf("gracis" to "gracias", "holaa" to "hola", "tambien" to "también", "manana" to "mañana"),
        "pt" to mapOf("obrigao" to "obrigado", "tambem" to "também", "amanha" to "amanhã", "voce" to "você"),
        "de" to mapOf("uber" to "über", "fur" to "für", "schon" to "schön"),
        "it" to mapOf("perche" to "perché", "piu" to "più", "cosi" to "così"),
        "tr" to mapOf("tesekkur" to "teşekkür", "cok" to "çok", "bugun" to "bugün", "yarin" to "yarın"),
        "yo" to mapOf("bawo" to "báwo", "bee ni" to "bẹ́ẹ̀ni", "dada" to "dáadáa", "mo dupe" to "mo dúpẹ́", "ola" to "ọ̀la", "ore" to "ọ̀rẹ́", "ife" to "ìfẹ́", "ayo" to "ayọ̀", "pele" to "pẹ̀lẹ́"),
        "ig" to mapOf("daalu" to "daalụ"),
        "sw" to mapOf("asante" to "asante")
    )

    private val nextSeeds = mapOf(
        "en" to mapOf("good" to listOf("morning", "afternoon", "evening", "luck"), "how" to listOf("are", "is", "was", "do"), "thank" to listOf("you"), "happy" to listOf("birthday", "to", "for"), "i" to listOf("am", "will", "can", "want", "need"), "we" to listOf("are", "can", "will", "should")),
        "fr" to mapOf("bonjour" to listOf("à", "tout", "comment"), "merci" to listOf("beaucoup", "pour"), "je" to listOf("suis", "vais", "peux", "veux")),
        "es" to mapOf("hola" to listOf("a", "todos", "cómo"), "gracias" to listOf("por", "mucho"), "yo" to listOf("soy", "quiero", "puedo")),
        "pt" to mapOf("olá" to listOf("amigo", "a", "todos"), "obrigado" to listOf("por", "muito"), "eu" to listOf("sou", "vou", "posso", "quero")),
        "de" to mapOf("hallo" to listOf("zusammen", "wie", "mein"), "danke" to listOf("dir", "sehr"), "ich" to listOf("bin", "habe", "will", "kann")),
        "it" to mapOf("ciao" to listOf("come", "amico", "a"), "grazie" to listOf("mille", "per"), "io" to listOf("sono", "voglio", "posso")),
        "id" to mapOf("selamat" to listOf("pagi", "siang", "malam"), "terima" to listOf("kasih"), "saya" to listOf("mau", "akan", "bisa")),
        "tr" to mapOf("merhaba" to listOf("nasılsın", "arkadaş"), "teşekkür" to listOf("ederim", "çok"), "ben" to listOf("bir", "de", "çok")),
        "yo" to mapOf("báwo" to listOf("ni", "ni o ṣe"), "mo" to listOf("fẹ́", "wà", "dúpẹ́", "mọ̀"), "ẹ" to listOf("ṣe", "gan")),
        "ig" to mapOf("kedu" to listOf("ka", "ị", "mere"), "daalụ" to listOf("nke ukwuu"), "anyị" to listOf("ga", "nwere", "chọrọ")),
        "ha" to mapOf("sannu" to listOf("da", "lafiya")),
        "sw" to mapOf("habari" to listOf("ya", "za"), "asante" to listOf("sana", "kwa")),
        "ar" to mapOf("مرحبا" to listOf("بكم", "كيف"), "شكرا" to listOf("لك", "جزيلا")),
        "hi" to mapOf("नमस्ते" to listOf("आप", "कैसे"), "धन्यवाद" to listOf("आपको")),
        "bn" to mapOf("হ্যালো" to listOf("আপনি", "কেমন"), "ধন্যবাদ" to listOf("আপনাকে")),
        "ur" to mapOf("سلام" to listOf("آپ", "کیسے"), "شکریہ" to listOf("آپ", "بہت")),
        "zh" to mapOf("你好" to listOf("吗", "朋友"), "谢谢" to listOf("你", "大家")),
        "ja" to mapOf("こんにちは" to listOf("皆さん", "元気"), "ありがとう" to listOf("ございます")),
        "ko" to mapOf("안녕하세요" to listOf("여러분", "어떻게"), "감사합니다" to listOf("정말")),
        "ru" to mapOf("привет" to listOf("всем", "как"), "спасибо" to listOf("вам", "большое"))
    )

    fun isPassword(info: EditorInfo?): Boolean {
        val input = info?.inputType ?: return false
        val kind = input and InputType.TYPE_MASK_CLASS
        return if (kind == InputType.TYPE_CLASS_NUMBER)
            variation(info) == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else kind == InputType.TYPE_CLASS_TEXT && variation(info) in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
    }
    fun isUriLike(info: EditorInfo?): Boolean { val v = variation(info); return v == InputType.TYPE_TEXT_VARIATION_URI || v == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || v == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS }
    fun isNoPersonalizedLearning(info: EditorInfo?): Boolean = ((info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
    fun isPrivateEditor(info: EditorInfo?): Boolean = isPassword(info) || isNoPersonalizedLearning(info)
    fun allowsPersonalizedLearning(info: EditorInfo?): Boolean = info != null && !isPassword(info) && !isUriLike(info) && !isNoPersonalizedLearning(info)
    fun allowsAiEmoji(info: EditorInfo?): Boolean = info != null && !isPassword(info) && !isUriLike(info) && !isNoPersonalizedLearning(info)
    fun shouldUsePredictions(info: EditorInfo?): Boolean = info != null && !isPrivateEditor(info) && !isUriLike(info) && (info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) == 0 && (info.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT

    fun localeFor(info: EditorInfo?): Locale {
        currentService()?.let { service ->
            PhormiKeyboardPreferences.language(service).takeIf { it.isNotBlank() }?.let { return Locale.forLanguageTag(it) }
        }
        val subtype = currentSubtype()
        val tag = subtype?.locale?.replace('_', '-')?.takeIf { it.isNotBlank() }
        return if (tag != null) Locale.forLanguageTag(tag) else info?.hintLocales?.get(0) ?: Locale.getDefault()
    }

    private fun currentSubtype() = PhormiKeyboardServiceV2.activeInstance()
        ?.getSystemService(InputMethodManager::class.java)?.currentInputMethodSubtype

    private fun currentService(): PhormiKeyboardServiceV2? = PhormiKeyboardServiceV2.activeInstance()

    fun currentWord(ic: InputConnection?): String =
        PhormiKeyboardInputRules.currentWord(ic?.getTextBeforeCursor(192, 0)?.toString().orEmpty())

    fun previousWord(ic: InputConnection?, locale: Locale = Locale.getDefault()): String =
        previousWord(ic?.getTextBeforeCursor(180, 0)?.toString().orEmpty(), locale)

    fun previousWord(before: String, locale: Locale): String {
        val words = before.split(Regex("[^\\p{L}\\p{M}'’]+" )).filter(String::isNotBlank)
        val currentIsWord = before.lastOrNull()?.let { PhormiKeyboardInputRules.isWordPart(it) } == true
        return (if (currentIsWord) words.dropLast(1).lastOrNull() else words.lastOrNull())
            .orEmpty().lowercase(locale)
    }
    fun supportedLanguageLabels(): List<String> = PhormiKeyboardLayouts.supported.map { Locale(it).getDisplayLanguage(Locale.getDefault()).ifBlank { it } }
    fun languageName(locale: Locale): String = Locale(locale.language).getDisplayLanguage(Locale.getDefault()).ifBlank { locale.language }

    fun suggestions(context: Context, prefix: String, locale: Locale = activeLocale(context)): List<String> {
        val p = prefix.trim().lowercase(locale); if (p.isBlank()) return emptyList()
        val result = LinkedHashSet<String>()
        loadLearned(context).asSequence().filter { it.startsWith(p, true) && !it.equals(p, true) }.take(3).forEach(result::add)
        // Names one slip away from a word are never corrected, so offer them: "fem" -> Femi.
        PhormiKeyboardNames.startingWith(p).forEach { result.add(it.replaceFirstChar { c -> c.titlecase(locale) }) }
        PhormiKeyboardDictionary.completions(context, locale, p).forEach(result::add)
        // fruit/common dictionary API boost (offline + remote cache)
        PhormiKeyboardDictionaryApi.suggestionsFor(p, locale).filter { !it.equals(p, true) }.forEach(result::add)
        (if (PhormiKeyboardPreferences.onlineSuggestions(context)) PhormiKeyboardDictionaryApi.loadDisk(context, p, locale) else emptyList()).filter { !it.equals(p, true) }.forEach(result::add)
        correctionsByLanguage[locale.language]?.get(p)?.takeIf { it.isNotBlank() && !it.equals(p, true) }?.let(result::add)
        PhormiKeyboardSystemSpellChecker.cached(p, locale).filter { it.isNotBlank() && !it.equals(p, true) }.forEach(result::add)
        PhormiKeyboardSystemSpellChecker.request(context, p, locale)
        PhormiKeyboardDictionaryApi.request(context, p, locale)
        return result.take(5)
    }

    fun nextWordSuggestions(context: Context, previous: String, locale: Locale = activeLocale(context)): List<String> {
        val key = previous.lowercase(locale).trim(); if (key.isBlank()) return emptyList()
        val result = LinkedHashSet<String>()
        nextSeeds[locale.language]?.get(key).orEmpty().forEach(result::add)
        loadAllNextWords(context)[key].orEmpty().forEach(result::add)
        return result.take(4)
    }

    /**
     * The correction to apply to [word], or null to leave it alone. [previous] is the word before it
     * (lower-case) and biases close races towards words the user types after it. [atSentenceStart]
     * tells whether a capital first letter is expected here; anywhere else it marks a name.
     */
    fun correctionFor(context: Context, word: String, locale: Locale = activeLocale(context),
                      previous: String = "", atSentenceStart: Boolean = true): String? {
        val original = word.trim()
        val lower = original.lowercase(locale)
        if (lower.length < 2 || lower.any { !it.isLetter() && it != '\'' && it != '’' }) return null
        // Retyped/undone corrections and personalized words take precedence over the dictionary.
        if ("${locale.language}|$lower" in ignoredCorrections(context) ||
            loadLearned(context).any { it.equals(original, true) }) return null
        if (original.drop(1).any(Char::isUpperCase)) return null // don't rewrite acronyms/names
        if (!atSentenceStart && original.first().isUpperCase()) return null // capitalised mid-sentence: a name
        if (PhormiKeyboardDictionary.contains(context, locale, lower)) return null
        val candidate = loadLearnedCorrections(context)[lower]
            ?: run {
                if (PhormiKeyboardNames.isName(lower)) return null
                correctionsByLanguage[locale.language]?.get(lower)
                // The spell-checker's proposal must clear the same confidence bar as our own candidates.
                ?: PhormiKeyboardSystemSpellChecker.cached(lower, locale).firstOrNull {
                    PhormiKeyboardDictionary.confidence(context, locale, lower, it) >= PhormiKeyboardEditCosts.MIN_AUTOCORRECT_SCORE
                }
                ?: PhormiKeyboardDictionary.closestWord(context, locale, lower, followersOf(context, previous, locale))
            }
        if (candidate.isNullOrBlank() || candidate.equals(original, true)) return null
        return when {
            original == original.uppercase(locale) -> candidate.uppercase(locale)
            original.first().isUpperCase() -> candidate.replaceFirstChar { it.titlecase(locale) }
            else -> candidate
        }
    }

    /** Words that follow [previous]: hand-written seeds plus the user's own learned bigrams, lower-case. */
    private fun followersOf(context: Context, previous: String, locale: Locale): Set<String> {
        val key = previous.lowercase(locale).trim(); if (key.isBlank()) return emptySet()
        return (nextSeeds[locale.language]?.get(key).orEmpty() + loadAllNextWords(context)[key].orEmpty())
            .map { it.lowercase(locale) }.toSet()
    }

    /** When a spelling is re-entered after its correction was undone, respect it permanently; a single undo only reverts. */
    fun ignoreCorrection(context: Context, word: String, locale: Locale = activeLocale(context)) {
        val key = "${locale.language}|${word.lowercase(locale)}"
        val ignored = ignoredCorrections(context).filterNot { it == key }.toMutableList()
        ignored.add(key)
        val array = JSONArray()
        ignored.takeLast(500).forEach(array::put)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_IGNORED, array.toString()).apply()
    }

    private fun ignoredCorrections(context: Context): List<String> = runCatching {
        val arr = JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_IGNORED, "[]"))
        (0 until arr.length()).map { arr.optString(it) }
    }.getOrDefault(emptyList())

    fun learn(context: Context, word: String, info: EditorInfo?) {
        if (!allowsPersonalizedLearning(info)) return
        val value = word.trim(); if (value.length !in 2..64 || value.any(Char::isDigit)) return
        val all = loadLearned(context).toMutableList(); all.removeAll { it.equals(value, true) }; all.add(0, value); saveLearned(context, all)
    }

    fun learnPair(context: Context, previous: String, current: String, info: EditorInfo?) {
        if (!allowsPersonalizedLearning(info) || previous.isBlank() || current.isBlank()) return
        val key = previous.lowercase(localeFor(info)); val map = loadAllNextWords(context).toMutableMap()
        map[key] = (map[key].orEmpty().filterNot { it.equals(current, true) } + current.take(64)).takeLast(10); saveAllNextWords(context, map)
    }

    fun learnCorrection(context: Context, original: String, accepted: String, info: EditorInfo?) {
        if (!allowsPersonalizedLearning(info)) return
        val a = original.trim(); val b = accepted.trim(); if (a.length !in 2..64 || b.isBlank() || a.equals(b, true)) return
        val map = loadLearnedCorrections(context).toMutableMap(); map[a.lowercase(localeFor(info))] = b; saveLearnedCorrections(context, map)
    }

    fun forgetPersonalizedSuggestion(context: Context, value: String, previous: String = "", locale: Locale = activeLocale(context)): Boolean {
        if (value.isBlank()) return false
        val target = value.trim().lowercase(locale)
        var changed = false

        val learned = loadLearned(context).toMutableList()
        val beforeWords = learned.size
        learned.removeAll { it.trim().lowercase(locale) == target }
        if (learned.size != beforeWords) {
            saveLearned(context, learned)
            changed = true
        }

        val next = loadAllNextWords(context).toMutableMap()
        val previousKey = previous.trim().lowercase(locale)
        val keys = if (previousKey.isNotBlank()) listOf(previousKey) else next.keys.toList()
        keys.forEach { key ->
            val values = next[key].orEmpty()
            val filtered = values.filterNot { it.trim().lowercase(locale) == target }
            if (filtered.size != values.size) {
                changed = true
                if (filtered.isEmpty()) next.remove(key) else next[key] = filtered
            }
        }
        if (previousKey.isBlank()) {
            next.entries.removeIf { (_, values) -> values.isEmpty() }
        }
        if (changed) saveAllNextWords(context, next)

        val corrections = loadLearnedCorrections(context).toMutableMap()
        val correctionKeys = corrections.keys.toList()
        correctionKeys.forEach { key ->
            val accepted = corrections[key].orEmpty().trim().lowercase(locale)
            if (key.lowercase(locale) == target || accepted == target) {
                corrections.remove(key)
                changed = true
            }
        }
        if (changed) saveLearnedCorrections(context, corrections)
        return changed
    }

    fun autoCapitalize(ic: InputConnection?, info: EditorInfo?): Boolean {
        if (ic == null || info == null || isPrivateEditor(info) || isUriLike(info)) return false
        val modes = info.inputType and (InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
            InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        return modes != 0 && ic.getCursorCapsMode(modes) != 0
    }

    fun contextBeforeCursor(ic: InputConnection?): String {
        val service = currentService() ?: return ""
        if (!allowsAiEmoji(service.currentInputEditorInfo)) return ""
        return ic?.getTextBeforeCursor(240, 0)?.toString().orEmpty()
    }

    private fun activeLocale(context: Context): Locale = if (context is PhormiKeyboardServiceV2) localeFor(context.currentInputEditorInfo) else Locale.getDefault()

    /**
     * Raw-JSON → parsed cache. SharedPreferences hands back the same String instance until the
     * value is rewritten, so a parsed structure is reused instead of being re-decoded on every
     * keystroke (learned words alone can be 2,000 entries). Synchronized because the warm-up
     * worker may fill it first.
     */
    private class ParsedCache<T> {
        private var raw: String? = null
        private var value: T? = null
        @Synchronized fun get(rawJson: String, parse: (String) -> T): T {
            val cached = value
            if (cached != null && raw == rawJson) return cached
            return parse(rawJson).also { raw = rawJson; value = it }
        }
    }
    private val learnedCache = ParsedCache<List<String>>()
    private val nextWordsCache = ParsedCache<Map<String, List<String>>>()
    private val correctionsCache = ParsedCache<Map<String, String>>()

    /** Decode the persisted learning tables now (worker thread) instead of on the first keystroke. */
    fun warm(context: Context) { runCatching { val app = context.applicationContext; loadLearned(app); loadAllNextWords(app); loadLearnedCorrections(app) } }

    private fun loadLearned(context: Context): List<String> = learnedCache.get(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LEARNED, "[]") ?: "[]") { raw ->
        runCatching {
            val array = JSONArray(raw)
            buildList { for (i in 0 until array.length()) array.optString(i).takeIf { it.isNotBlank() }?.let(::add) }
        }.getOrDefault(emptyList())
    }

    private fun saveLearned(context: Context, words: List<String>) {
        val array = JSONArray(); words.take(MAX_LEARNED).forEach(array::put); context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LEARNED, array.toString()).apply()
    }

    private fun loadAllNextWords(context: Context): Map<String, List<String>> = nextWordsCache.get(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_BIGRAMS, "{}") ?: "{}") { raw ->
        runCatching {
            val obj = JSONObject(raw)
            buildMap { obj.keys().forEach { key -> val array = obj.optJSONArray(key) ?: return@forEach; put(key, buildList { for (i in 0 until array.length()) array.optString(i).takeIf { it.isNotBlank() }?.let(::add) }) } }
        }.getOrDefault(emptyMap())
    }

    private fun saveAllNextWords(context: Context, map: Map<String, List<String>>) {
        val obj = JSONObject(); map.entries.take(MAX_BIGRAMS).forEach { (key, values) -> obj.put(key, JSONArray(values.take(10))) }; context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_BIGRAMS, obj.toString()).apply()
    }

    private fun loadLearnedCorrections(context: Context): Map<String, String> = correctionsCache.get(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CORRECTIONS, "{}") ?: "{}") { raw ->
        runCatching {
            val obj = JSONObject(raw)
            buildMap { obj.keys().forEach { key -> obj.optString(key).takeIf { it.isNotBlank() }?.let { put(key, it) } } }
        }.getOrDefault(emptyMap())
    }

    private fun saveLearnedCorrections(context: Context, map: Map<String, String>) {
        val obj = JSONObject(); map.entries.take(MAX_CORRECTIONS).forEach { (key, value) -> obj.put(key, value) }; context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_CORRECTIONS, obj.toString()).apply()
    }

    private fun variation(info: EditorInfo?): Int = (info?.inputType ?: 0) and InputType.TYPE_MASK_VARIATION
}
