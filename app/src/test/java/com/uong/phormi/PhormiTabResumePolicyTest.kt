package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiTabResumePolicyTest {
    private val policy = PhormiTabResumePolicy

    private fun keeps(resuming: String?, refused: String?): String? =
        (policy.afterRefusal(resuming, refused) as? PhormiTabResumePolicy.Refusal.KeepSuspended)?.address

    private fun blanks(resuming: String?, refused: String?): Boolean =
        policy.afterRefusal(resuming, refused) === PhormiTabResumePolicy.Refusal.NewTab

    @Test fun `a refused resume keeps the tab suspended on its address`() {
        assertEquals(
            "https://example.test/report",
            keeps("https://example.test/report", "https://example.test/report")
        )
        // The address comes back exactly as the tab held it, not as the refusal reported it.
        assertEquals(
            "http://192.168.1.20/page",
            keeps("http://192.168.1.20/page", " http://192.168.1.20/page ")
        )
        assertEquals("http://phormi.test/a", keeps("http://phormi.test/a", "HTTP://phormi.test/a"))
    }

    @Test fun `a navigation that was never a resume still blanks the tab`() {
        // An address typed into a live tab, or a link the user clicked, has no page behind it.
        assertTrue("no resume in progress", blanks(null, "https://example.test/report"))
        assertTrue("a resume of another address", blanks("https://other.test/page", "https://example.test/report"))
        assertTrue("a resume that was already over", blanks("", "https://example.test/report"))
        assertTrue("a resume with no address", blanks("   ", "https://example.test/report"))
        assertTrue("nothing refused either", blanks(null, null))
    }

    @Test fun `a page that arrives ends the resume`() {
        assertTrue(
            "the resumed page starting means the tab is live",
            policy.endsTheResume("https://example.test/report", awaitingTheUsersDecision = false)
        )
        assertTrue(
            "a redirect away from it also means the tab is live",
            policy.endsTheResume("http://phormi.test/a", awaitingTheUsersDecision = false)
        )
    }

    @Test fun `a page start the user is still deciding about does not end the resume`() {
        // A blocked main-frame request answers with an empty local response, so WebView reports
        // a start for an address that was never fetched. Ending the resume there is what let the
        // navigation snapshot be captured over by an empty page.
        assertFalse(
            "an unanswered cleartext warning keeps the tab suspended",
            policy.endsTheResume("http://example.test/report", awaitingTheUsersDecision = true)
        )
    }

    @Test fun `a tab that is not resuming has no resume to end`() {
        assertFalse("nothing in progress", policy.endsTheResume(null, awaitingTheUsersDecision = false))
        assertFalse("nothing in progress", policy.endsTheResume("", awaitingTheUsersDecision = false))
        assertFalse("nothing in progress", policy.endsTheResume("   ", awaitingTheUsersDecision = false))
    }

    @Test fun `the user is told the tab was kept, not blanked`() {
        assertTrue(
            "the message must say the tab was kept",
            policy.MESSAGE_REFUSED.contains("kept suspended", ignoreCase = true)
        )
        assertFalse(
            "the message must not claim a new tab",
            policy.MESSAGE_REFUSED.contains("new tab", ignoreCase = true)
        )
        assertTrue(
            "the reason must use the same vocabulary as the other suspend reasons",
            policy.REASON_REFUSED.startsWith("Suspended")
        )
        assertTrue(
            "the reason must say the address was not opened",
            policy.REASON_REFUSED.contains("not opened", ignoreCase = true)
        )
    }
}
