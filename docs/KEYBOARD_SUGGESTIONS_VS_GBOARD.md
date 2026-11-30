# Phormi vs Gboard: how suggestions and autocorrect actually work

_Date: 2026-11-29._

Sources:
- Phormi: `PhormiKeyboardTextEngine.kt`, `PhormiKeyboardDictionary.kt`, `PhormiKeyboardSystemSpellChecker.kt`, `PhormiKeyboardDictionaryApi.kt`, `PhormiKeyboardServiceV2.kt`, `app/src/main/assets/keyboard/words_*.txt`.
- Gboard: closed-source. Evidence is (a) its open-source ancestor AOSP LatinIME (`Suggest.java`, `AutoCorrectionUtils.java`, `autocorrection_threshold_utils.cpp`), and (b) Google's published research (Hard et al. 2018, arXiv:1811.03604) and Gboard Help.

## TL;DR

Phormi = **bundled word list + hand-written typo table + a scored one-edit search**: each candidate's confidence is `frequency × (1 − editCost / length)`, where the edit is cheap when it is something fingers do on the layout (adjacent-key slip, transposition, missed doubled letter). A candidate only replaces the typed word if that confidence clears 0.25.

Gboard = **one unified, scored pipeline**: a neural language model, real touch-point geometry, word frequency and n-gram context all feed a single ranking; "autocorrect" simply means *the top-ranked candidate that isn't what you typed is strong enough to replace it*.

What is still missing after this change: two-edit typos ("tommorow") are out of reach, there is no real touch geometry (only key adjacency), and context (the previous word) does not yet influence which correction wins.

_History:_ until this PR Phormi used a binary rule — any dictionary word exactly one edit away and ranked under 6000 could replace what you typed, ties broken by edit type then frequency. That made it simultaneously too timid (two-edit typos never fixed; three-letter typos like "teh" never reached the search at all) and too bold (it silently turned the names "tunde"→"tune", "bola"→"bold", "gradle"→"grade").

## 1. Phormi: how the suggestion strip is built

`PhormiKeyboardTextEngine.suggestions(prefix)` merges five sources into one `LinkedHashSet`, capped at 5 slots, in this fixed priority order:

| # | Source | Notes |
|---|---|---|
| 1 | Learned user words starting with the prefix | max 3 shown; SharedPreferences JSON, cap 2,000 |
| 2 | Dictionary prefix completions | bundled `words_en.txt` = 20,000 words (fr/es/pt/de/it 8,000 each; id/tr 5,000), each with a frequency `rank`; bucketed by first / first-two letters |
| 3 | Online completions (cache only) | Datamuse `api.datamuse.com/words?sp=<prefix>*`; only if `online_suggestions` pref is on; English only; disk-cached |
| 4 | Hand-written typo table | `correctionsByLanguage[lang][prefix]` |
| 5 | Cached system spell-checker results | from earlier async lookups |

It then fires two **asynchronous** requests that refresh the strip when they land: `SystemSpellChecker.request` (140 ms debounce, per-locale cache) and `DictionaryApi.request` (2.5 s timeouts, 60 s back-off after failure).

**Next-word suggestions** (`nextWordSuggestions(previous)`) = a handful of hand-written bigram "seeds" per language + bigrams learned from the user's own typing (cap 4,000 keys, last 10 pairs per key), capped at 4 slots.

## 2. Phormi: how autocorrect works

**Trigger:** in `commitTextToEditor` when you type `. , ! ? ; :`, and in `commitSpace` right before the space is inserted.

**Guards — any of these and nothing happens:**
- `autocorrect` preference off
- `shouldUsePredictions(editorInfo)` false (password / URI / email fields, `NO_SUGGESTIONS`, `NO_PERSONALIZED_LEARNING`)
- `suppressAutoCorrectOnce` set (you just tapped a suggestion, so it is not re-corrected)
- word is < 2 chars, or contains non-letters
- the spelling is on the ignore list (you reverted it before, or re-typed it after a correction)
- the word is a learned user word
- the word looks like an acronym or a name (uppercase after the first letter)
- the word is already a real dictionary word

**Candidate resolution** (`correctionFor(word)`), first match wins:
1. Hand-written typo table
2. Learned corrections (corrections you accepted by tapping)
3. A system spell-checker proposal whose confidence (`PhormiKeyboardDictionary.confidence`) clears the same 0.25 bar as our own candidates
4. `Dictionary.closestWord`: brute-force generate **every** one-edit variant (transpose / delete / substitute / insert over the locale alphabet), keep those in the lexicon with `rank < 6000`, score each (`PhormiKeyboardEditCosts.score`) and return the best if it clears 0.25

**Scoring** (`PhormiKeyboardEditCosts.kt`):

```
confidence = frequencyWeight(rank) × (1 − editCost / maxLength)
frequencyWeight(rank) = 1 − rank / 6000          (rank 0 = most common word)
editCost: missed doubled letter 0.5 · transposition 0.6 · adjacent-key slip 0.8 · anything else 1.0
autocorrect only if confidence ≥ 0.25
```

Key adjacency is derived from the layout rows themselves (`PhormiKeyboardLayouts.rows`), so AZERTY (fr), QWERTZ (de/cs) and Turkish geometry are right without a hand-written table; accented letters count as the base key they are long-pressed from (`é` ≈ `e`). Worked examples with the bundled English list: "teh"→"the" 0.80, "tomorow"→"tomorrow" 0.78, "occured"→"occurred" 0.53, "tunde"→"tune" 0.20 (rejected), "bola"→"bold" 0.18 (rejected).

Three-letter words now enter the search (previously ≥ 4), which is what makes "teh", "adn", "tge" and "yuo" correctable without relying on the hand-written table.

Case is preserved (UPPER / Title / lower).

**Applying it:** `beginBatchEdit; finishComposingText; deleteSurroundingText(len); commitText(correction)`, and an `AutoCorrection(original, corrected, time)` record is stored.

**Undo:** backspace within 15 s while the text ends with `corrected + " "` → deletes the correction and the space, re-inserts the original, and **permanently** adds that spelling to the ignore list (cap 500). Re-typing the same misspelling later also adds it to the ignore list.

**Learning:** `commitSpace` also calls `learn(word)` (2–64 chars, no digits) and `learnPair(previous, word)`.

## 3. Gboard / LatinIME: how it works

**One scored pipeline.** In LatinIME every candidate receives a single score built from several signals:

- **Word frequency** from the main dictionary — a multi-megabyte binary trie with probabilities, shortcut and "whitelist" entries, and a built-in n-gram model.
- **Touch-point geometry** (`ProximityInfo`): every tap is compared against the key grid. Substituting an *adjacent* key is cheap, a distant key is expensive. This is why "teh"→"the" is nearly free and why an intentional far-key press is not "corrected".
- **Weighted Damerau–Levenshtein edit distance**, then
  `normalizedScore = (freq / MAX) × (1 − editDistance / wordLength)`
  (from `autocorrection_threshold_utils.cpp`).
- **N-gram context**: the previous one or two words shift a candidate's probability. Context is therefore part of the autocorrect *decision*, not just the next-word row.
- **Dictionaries**: main, user-history (learned on device), contacts, and a dynamic extension for learned n-grams.

**The autocorrect decision** (`Suggest.java` → `AutoCorrectionUtils.suggestionExceedsThreshold`): the top-ranked non-typed candidate auto-corrects only if its `normalizedScore ≥ threshold` (≈0.185–0.2 by default; FUTO's analysis of Gboard's production model uses the same default). Hard refusals also exist: corrections disabled, prediction mode, contains digits, mostly caps, resumed composition, no main dictionary loaded, shortcut-only entry, and a per-language max length for multi-word corrections (German ≤ 12).

Net effect: **a very common word two edits away can still be corrected; a rare word one edit away will not be.**

**Undo:** backspace right after a correction restores the original ("Undo auto-correct on backspace", default on; Gboard Help: "To undo any corrections that may have been made automatically, tap Backspace").

**Neural next-word model:** a CIFG-LSTM with ~1.4M parameters running on device, trained with federated learning (Hard et al. 2018). Top-1 recall 16.4% vs 13.0% for the n-gram baseline. Important nuance: this model fills the *suggestion strip after a space*; it is not the thing that picks autocorrections.

**Strip layout:** the left slot is always what you typed (tap it to keep it and teach Gboard that), the middle slot is the autocorrect target, and "Smart Compose" can suggest the rest of a sentence.

**Personalization:** user dictionary, contact names, learned n-gram history ("Personalize for you"), plus federated learning ("Improve for everyone") which sends model updates, never text.

## 4. Side by side

| Aspect | Phormi | Gboard / LatinIME |
|---|---|---|
| Dictionary | Flat text lists: 20k words (en), 5–8k (others), frequency rank only | Multi-MB binary trie: probabilities, n-grams, shortcuts, whitelist |
| Correction scoring | Confidence = frequency × (1 − weighted edit cost / length), threshold 0.25 | Normalized score = frequency × (1 − editDistance / length), threshold ≈0.2 |
| Two-edit typos ("tommorow") | Never corrected | Corrected when the target word is common enough |
| Touch geometry | Key adjacency derived from the layout rows (no tap coordinates) | Key-adjacency costs from real tap coordinates |
| Edit types | Missed double 0.5 < transposition 0.6 < adjacent slip 0.8 < other 1.0 | Weighted Damerau–Levenshtein with neighbour-aware costs |
| Context sensitivity | None for corrections (context only feeds next-word) | Previous words change which correction wins |
| Real-word errors ("form" → "from") | Never — real words are off-limits | Can be fixed when context makes the other word far more likely |
| "Intentional input" detection | ALL-CAPS, names, learned words, ignore list | ALL-CAPS, digits, resumed composing, shortcuts, per-language length limits |
| Undo | Backspace ≤15 s → revert + permanent ignore | Backspace immediately → revert + learns |
| Next-word model | Hand-written seeds + user bigrams (≤4k keys) | On-device CIFG-LSTM (~1.4M params), federated-trained |
| Learning | User words (2k), pairs (4k), corrections (800) | User dict, contacts, n-gram history, federated global model |
| Online | Optional Datamuse completions (en only, opt-in) | None needed for basic typing |
| Multi-word candidates | Not supported | Yes, with per-language length filter |
| Multilingual | Per-language tables; one locale at a time | Simultaneous multilingual typing and prediction |

## 5. Improvements for Phormi, ranked by impact ÷ effort

1. **✅ Done — replace the binary one-edit rule with a confidence score + threshold.** `PhormiKeyboardEditCosts.score` = `frequency × (1 − edit cost / length)`; autocorrect only at ≥ 0.25. "teh"→"the" still fires (0.80), a rare one-edit neighbour no longer hijacks a name. The minimum word length dropped from 4 to 3 because the threshold now guards short words.
2. **✅ Done — weight the edit types and derive key adjacency from the layout.** Costs: missed doubled letter 0.5, transposition 0.6, adjacent-key slip 0.8, other 1.0. Neighbours come from the layout rows, so AZERTY/QWERTZ/Turkish are correct for free; accented letters score as their base key.
3. **✅ Done — vet the system spell-checker's proposals with the same score** (`PhormiKeyboardDictionary.confidence`) instead of accepting any one-edit dictionary word.
4. **Allow distance-2 candidates only for very common words** (e.g. `rank < 500`, length ≥ 5) and only when no distance-1 candidate exists. Catches "tommorow", "goverment"-class slips without opening the floodgates.
5. **Treat a capitalised word mid-sentence as a name.** The remaining name failures ("femi"→"semi" 0.38, "dayo"→"day" 0.74, "musa"→"must" 0.73) are lowercase one-edit neighbours of common words; a capital letter that is not at the start of a sentence is the strongest available signal that the word is intentional.
6. **Use the previous word as a tie-breaker in corrections.** You already have learned bigrams; if two candidates score similarly, prefer the one that forms a known pair with the previous word. This is a poor-man's n-gram context and costs nothing.
7. **Make undo non-permanent at first.** Currently one backspace permanently blocks that spelling (until 500 entries evict it). Gboard only learns after the pattern repeats. Consider: first undo = revert only; second undo of the same pair = add to ignore list.
8. **Bigger lexicon.** 20k English words is small; Gboard's main dictionary is in the hundreds of thousands. Even moving to ~50k common words + proper nouns would sharply reduce "unknown word left alone" cases. Watch APK size (currently ~9.5 MB).
9. **Later / larger:** a tiny quantized n-gram or character-LM next-word model (TFLite) to replace `nextSeeds`, and simultaneous multilingual prediction.
