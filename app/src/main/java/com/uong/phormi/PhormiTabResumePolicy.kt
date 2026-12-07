package com.uong.phormi

/**
 * Pure decisions for bringing a suspended tab back.
 *
 * A suspended tab is metadata plus a navigation snapshot: an address, a title, the search it
 * was showing, and the state needed to put the page back. Bringing it back needs a renderer
 * and a page request, and either can be refused - the user cancels the cleartext warning, the
 * network policy will not route the address, or a site lock stays locked.
 *
 * A refusal used to blank the tab. The address became the New tab address, the title became
 * "New tab", the search and its rendered results were dropped, and because the tab then looked
 * live and empty the next save captured that emptiness over the navigation snapshot - so the
 * page was lost twice over, and asking again was impossible because there was no address left
 * to ask about. A suspended tab stays suspended instead: refusing a page is not the same as
 * closing a tab, and only the user closes a tab.
 */
object PhormiTabResumePolicy {
    /** Why a tab is still suspended, in the words the tab list and diagnostics show. */
    const val REASON_REFUSED = "Suspended: this address was not opened"

    /** What the user is told when a resume they asked for does not happen. */
    const val MESSAGE_REFUSED = "Address not opened. Tab kept suspended."

    /** What a refused navigation leaves behind. */
    sealed interface Refusal {
        /** The tab stays suspended on this address, with its title, search and snapshot intact. */
        data class KeepSuspended(val address: String) : Refusal

        /** Nothing was behind the address, so the tab is a New tab. */
        object NewTab : Refusal
    }

    /**
     * What a refused navigation leaves behind.
     *
     * Only a resume in progress has a page to go back to. A navigation that was never a resume
     * - an address typed into a live tab, a link the user clicked - has nothing behind it, and
     * blanking that tab is what the browser has always done.
     *
     * @param resumingAddress the address the tab was being brought back to, or null when this
     *   navigation has nothing to do with a suspended tab
     * @param refusedAddress the address that was not opened
     */
    fun afterRefusal(resumingAddress: String?, refusedAddress: String?): Refusal {
        val resuming = resumingAddress?.trim().orEmpty()
        val refused = refusedAddress?.trim().orEmpty()
        return if (resuming.isNotBlank() && resuming.equals(refused, ignoreCase = true)) {
            Refusal.KeepSuspended(resuming)
        } else {
            Refusal.NewTab
        }
    }

    /**
     * Whether a page starting on a tab ends its resume.
     *
     * A blocked main-frame request is answered with an empty local response, so WebView reports
     * a page start for an address that was never fetched. While the user is still deciding, that
     * start must not end the resume: the tab is suspended, and its snapshot is the way back to
     * the page. Any other start - the address itself, or a redirect away from it - means the
     * page really arrived and the tab is live.
     *
     * @param resumingAddress the address a resume is in progress for, or null
     * @param awaitingTheUsersDecision whether the address that started is blocked and unanswered
     */
    fun endsTheResume(resumingAddress: String?, awaitingTheUsersDecision: Boolean): Boolean =
        !awaitingTheUsersDecision && !resumingAddress.isNullOrBlank()
}
