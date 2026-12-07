package com.uong.phormi

import java.util.Locale

/**
 * File names for the public Downloads folder.
 *
 * From Android 10 the destination is a MediaStore row and the provider resolves a name
 * collision itself. On Android 8 and 9 the engine writes straight into the public folder,
 * where a second download of the same name truncated the first one: a file the user already
 * had was destroyed by a file they never asked to replace, and nothing in the browser said
 * so - the row simply showed the same title twice.
 *
 * The suffix shape is MediaStore's own (`report (1).pdf`), so a phone upgraded from 9 keeps
 * producing the names the user has always seen in Downloads.
 */
object PhormiDownloadNamingPolicy {
    /** Longest name produced here, so a suffix cannot push a name past a filesystem limit. */
    const val MAX_NAME_LENGTH = 200

    /** Highest ` (n)` suffix tried. Past that the download fails instead of overwriting. */
    const val MAX_SUFFIX = 999

    private const val FALLBACK_STEM = "phormi_download"

    /**
     * The first free form of [candidate]: the name itself when nothing has it, otherwise
     * `name (1).ext`, `name (2).ext` and so on.
     *
     * @param isTaken whether a name is already in the destination folder, comparing names
     *   the way [takenAmong] does
     * @return null when every suffix up to [maxSuffix] is taken. Failing the download is the
     *   honest answer there; writing over a file the user already has is not.
     */
    fun uniqueFileName(
        candidate: String,
        isTaken: (String) -> Boolean,
        maxSuffix: Int = MAX_SUFFIX
    ): String? {
        val name = candidate.trim().ifBlank { FALLBACK_STEM }
        if (!isTaken(name)) return name
        val (base, extension) = splitExtension(name)
        var suffix = 1
        while (suffix <= maxSuffix) {
            val proposal = withSuffix(base, extension, suffix)
            if (!isTaken(proposal)) return proposal
            suffix++
        }
        return null
    }

    /**
     * A predicate over a snapshot of the destination folder.
     *
     * Names are compared case-folded and trimmed on purpose: the public folder can sit on a
     * case-insensitive filesystem (removable storage, and the older FUSE layers), where
     * "Report.pdf" really would replace "report.pdf". Being conservative here costs an
     * occasional extra " (1)" and never costs a file.
     */
    fun takenAmong(existing: Collection<String>): (String) -> Boolean {
        val folded = existing.map(::foldsTo).toSet()
        return { name -> foldsTo(name) in folded }
    }

    /** How two names are compared when deciding whether one is already taken. */
    fun foldsTo(name: String): String = name.trim().lowercase(Locale.US)

    /**
     * `archive.tar.gz` splits into `archive.tar` and `.gz`, so the suffix lands where the
     * user reads it. A leading dot is not an extension - `.gitignore` has no stem to keep.
     */
    fun splitExtension(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return name to ""
        return name.substring(0, dot) to name.substring(dot)
    }

    private fun withSuffix(base: String, extension: String, suffix: Int): String {
        val suffixText = " ($suffix)"
        val room = (MAX_NAME_LENGTH - extension.length - suffixText.length).coerceAtLeast(1)
        val stem = if (base.length > room) base.take(room).trimEnd() else base
        return stem.ifBlank { FALLBACK_STEM } + suffixText + extension
    }
}
