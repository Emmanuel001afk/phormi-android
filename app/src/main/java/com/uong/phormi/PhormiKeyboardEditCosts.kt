package com.uong.phormi

import java.text.Normalizer
import kotlin.math.abs

/**
 * Weighted one-edit costs and a frequency-aware confidence score: the keyboard's equivalent of
 * LatinIME's normalized autocorrection score, `frequency × (1 − editDistance / length) ≥ threshold`.
 *
 * Edits are priced by what fingers actually do on the active layout: an adjacent-key slip, a
 * transposition or a missed doubled letter is cheap; an unrelated substitution or a stray letter
 * costs full price. Neighbours are derived from the layout rows themselves, so AZERTY, QWERTZ and
 * Turkish geometry come out right without a hand-written table.
 *
 * Pure Kotlin (no Android imports) so package tests can exercise it directly.
 */
object PhormiKeyboardEditCosts {
    /** Frequency rank beyond which a word is too rare to be autocorrected into. */
    const val MAX_RANK = 6000

    /**
     * A candidate must explain the typo at least this confidently before it may replace the typed
     * word. 0.25 keeps every common correction ("teh"→"the" 0.80, "tomorow"→"tomorrow" 0.78,
     * "occured"→"occurred" 0.53) and rejects rare one-edit neighbours such as "tunde"→"tune" (0.20),
     * which the old rank-only rule silently applied.
     */
    const val MIN_AUTOCORRECT_SCORE = 0.25

    /**
     * Ranking bonus for a candidate the user has typed after the previous word before (learned bigrams
     * and the hand-written seeds). It only re-orders candidates that already clear the threshold on
     * their own; context never lifts a weak candidate over the bar.
     */
    const val CONTEXT_BONUS = 1.25

    const val TRANSPOSITION = 0.6
    const val DOUBLED_LETTER = 0.5
    const val ADJACENT_SUBSTITUTION = 0.8
    const val OTHER_EDIT = 1.0

    // The bottom row carries shift and backspace on both sides at 1.3× a letter key.
    private const val FLANK_KEY_WEIGHT = 1.3
    // Keys whose centres sit within one key width in the row above or below count as neighbours.
    private const val REACH = 1.0

    private val neighbourCache = mutableMapOf<String, Map<Char, Set<Char>>>()

    private data class PlacedKey(val char: Char, val x: Double, val row: Int)

    /** Key neighbours for a language's layout, cached per language. */
    @Synchronized
    fun neighbours(language: String): Map<Char, Set<Char>> =
        neighbourCache.getOrPut(language) { neighbours(PhormiKeyboardLayouts.rows(language)) }

    /**
     * Build the neighbour table from layout rows. Rows are centred like the real keyboard: every
     * letter key is one unit wide, the last row is flanked by the two 1.3-unit keys, and a key in
     * the row above or below is a neighbour when its centre is within one key width.
     */
    fun neighbours(rows: List<String>): Map<Char, Set<Char>> {
        val last = rows.lastIndex
        if (last < 0) return emptyMap()
        val widths = rows.mapIndexed { i, row ->
            row.length + if (i == last && last > 0) 2 * FLANK_KEY_WEIGHT else 0.0
        }
        val widest = widths.max()
        val keys = mutableListOf<PlacedKey>()
        rows.forEachIndexed { i, row ->
            val start = (widest - widths[i]) / 2 + if (i == last && last > 0) FLANK_KEY_WEIGHT else 0.0
            row.forEachIndexed { j, ch -> keys += PlacedKey(ch, start + j + 0.5, i) }
        }
        val result = mutableMapOf<Char, MutableSet<Char>>()
        for (a in keys) for (b in keys) {
            if (a === b) continue
            val sameRow = a.row == b.row && abs(abs(a.x - b.x) - 1.0) < 1e-6
            val crossRow = abs(a.row - b.row) == 1 && abs(a.x - b.x) <= REACH + 1e-9
            if (sameRow || crossRow) result.getOrPut(a.char) { mutableSetOf() } += b.char
        }
        return result
    }

    /** Strip diacritics so "é" scores as the "e" key it is long-pressed from. */
    fun baseLetter(ch: Char): Char = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD).first()

    private fun adjacent(from: Char, to: Char, neighbours: Map<Char, Set<Char>>): Boolean {
        if (from == to || baseLetter(from) == baseLetter(to)) return true // same key, wrong accent
        val near = neighbours[from] ?: neighbours[baseLetter(from)] ?: return false
        return to in near || baseLetter(to) in near
    }

    /**
     * Cost of the single edit turning [typed] into [candidate], or null when they are not exactly
     * one edit apart. Insertions and deletions of a repeated letter are the "missed double tap".
     */
    fun cost(typed: String, candidate: String, neighbours: Map<Char, Set<Char>>): Double? {
        if (typed == candidate || abs(typed.length - candidate.length) > 1) return null
        if (typed.length == candidate.length) {
            val diffs = typed.indices.filter { typed[it] != candidate[it] }
            if (diffs.size == 1) {
                return if (adjacent(typed[diffs[0]], candidate[diffs[0]], neighbours)) ADJACENT_SUBSTITUTION else OTHER_EDIT
            }
            val swapped = diffs.size == 2 && diffs[1] == diffs[0] + 1 &&
                typed[diffs[0]] == candidate[diffs[1]] && typed[diffs[1]] == candidate[diffs[0]]
            return if (swapped) TRANSPOSITION else null
        }
        val (short, long) = if (typed.length < candidate.length) typed to candidate else candidate to typed
        val index = (0 until long.length).firstOrNull { long.removeRange(it, it + 1) == short } ?: return null
        val repeated = (index > 0 && long[index - 1] == long[index]) ||
            (index + 1 < long.length && long[index + 1] == long[index])
        return if (repeated) DOUBLED_LETTER else OTHER_EDIT
    }

    /** Linear in frequency rank: the most common word weighs 1, rank [MAX_RANK] and beyond weigh 0. */
    fun frequencyWeight(rank: Int): Double = (1.0 - rank / MAX_RANK.toDouble()).coerceAtLeast(0.0)

    /**
     * Confidence that [candidate] is what the user meant by [typed]: 0 unless a single edit apart,
     * otherwise `frequency × (1 − editCost / length)`. Compare with [MIN_AUTOCORRECT_SCORE].
     */
    fun score(typed: String, candidate: String, rank: Int, neighbours: Map<Char, Set<Char>>): Double {
        val edit = cost(typed, candidate, neighbours) ?: return 0.0
        val length = maxOf(typed.length, candidate.length).coerceAtLeast(1)
        return frequencyWeight(rank) * (1.0 - edit / length).coerceAtLeast(0.0)
    }
}
