package com.uong.phormi

/**
 * What a download request turned into, in the words the user is told.
 *
 * The engine used to return nothing at all, so the browser announced "Download queued" for
 * every request - including the addresses its own network policy refused and the files
 * already on their way. That reads as a download that never arrives, and the only way to
 * find out was to open the Downloads screen and see an empty list.
 *
 * The decision and its wording live here, apart from the transport, so both can be tested
 * on the JVM instead of only on a device.
 */
object PhormiDownloadQueuePolicy {
    /** Longest file name repeated back in a toast before it is shortened. */
    const val MAX_TITLE_IN_MESSAGE = 28

    private const val DEFAULT_REFUSAL = "This download was blocked by your network settings"
    private const val DEFAULT_NOT_QUEUED = "Cannot download this link"
    private const val FOLLOW_PROGRESS = "tap \u2193 to follow progress"

    /** The outcome of asking the engine to queue a download. */
    sealed class Outcome {
        /** A new row was created and handed to the transfer service. */
        object Queued : Outcome()

        /** An active row for this same file already exists, so nothing was duplicated. */
        data class AlreadyDownloading(val title: String) : Outcome()

        /** Phormi refused the address. [reason] is already written for the user. */
        data class Refused(val reason: String) : Outcome()

        /** Nothing was queued and the user should be told why. [reason] is user-facing. */
        data class NotQueued(val reason: String) : Outcome()

        /** Another Phormi path took the request over and reports for itself. */
        object Delegated : Outcome()
    }

    /** The toast for an outcome, or null when the outcome needs no words of its own. */
    fun message(outcome: Outcome): String? = when (outcome) {
        Outcome.Queued -> "Download queued \u00b7 $FOLLOW_PROGRESS"
        Outcome.Delegated -> null
        is Outcome.AlreadyDownloading ->
            "Already downloading ${shorten(outcome.title)} \u00b7 $FOLLOW_PROGRESS"
        is Outcome.Refused -> outcome.reason.trim().ifBlank { DEFAULT_REFUSAL }
        is Outcome.NotQueued -> outcome.reason.trim().ifBlank { DEFAULT_NOT_QUEUED }
    }

    /**
     * A file name long enough to push the point off the toast is shortened at a word
     * boundary where one is close enough to the end, so the user still recognises the file.
     */
    fun shorten(title: String): String {
        val name = title.trim()
        if (name.isBlank()) return "this file"
        if (name.length <= MAX_TITLE_IN_MESSAGE) return name
        val cut = name.take(MAX_TITLE_IN_MESSAGE - 1)
        val boundary = cut.lastIndexOf(' ')
        val stem = if (boundary * 2 > MAX_TITLE_IN_MESSAGE) cut.take(boundary) else cut
        return stem.trimEnd('.', ' ') + "\u2026"
    }
}
