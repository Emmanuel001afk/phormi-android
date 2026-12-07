package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiDownloadQueuePolicyTest {
    @Test fun `a queued download says so and points at the progress`() {
        val message = PhormiDownloadQueuePolicy.message(PhormiDownloadQueuePolicy.Outcome.Queued)
        assertEquals("Download queued · tap ↓ to follow progress", message)
    }

    @Test fun `a delegated download adds nothing to what its own path already said`() {
        // blob: and data: are saved by the browser's own saver, which reports for itself.
        assertNull(PhormiDownloadQueuePolicy.message(PhormiDownloadQueuePolicy.Outcome.Delegated))
    }

    @Test fun `a file already on its way is not announced as a new download`() {
        val message = PhormiDownloadQueuePolicy.message(
            PhormiDownloadQueuePolicy.Outcome.AlreadyDownloading("phormi-release.apk")
        )
        assertEquals("Already downloading phormi-release.apk · tap ↓ to follow progress", message)
    }

    @Test fun `a refusal and a dead end are spoken in their own words`() {
        assertEquals(
            "This address uses HTTP. Allow it in Browser settings first.",
            PhormiDownloadQueuePolicy.message(
                PhormiDownloadQueuePolicy.Outcome.Refused("This address uses HTTP. Allow it in Browser settings first.")
            )
        )
        assertEquals(
            "Cannot download this link safely",
            PhormiDownloadQueuePolicy.message(
                PhormiDownloadQueuePolicy.Outcome.NotQueued("Cannot download this link safely")
            )
        )
    }

    @Test fun `no outcome except a delegated one is allowed to be silent`() {
        // The bug this policy exists to prevent: a request that produced nothing and said
        // nothing, so the user waited on a download that was never queued.
        val outcomes = listOf(
            PhormiDownloadQueuePolicy.Outcome.Queued,
            PhormiDownloadQueuePolicy.Outcome.AlreadyDownloading("report.pdf"),
            PhormiDownloadQueuePolicy.Outcome.AlreadyDownloading("   "),
            PhormiDownloadQueuePolicy.Outcome.Refused("Blocked by policy"),
            PhormiDownloadQueuePolicy.Outcome.Refused(""),
            PhormiDownloadQueuePolicy.Outcome.NotQueued("Cannot download this link"),
            PhormiDownloadQueuePolicy.Outcome.NotQueued("")
        )
        outcomes.forEach { outcome ->
            val message = PhormiDownloadQueuePolicy.message(outcome)
            assertTrue("$outcome must be explained, was <$message>", !message.isNullOrBlank())
        }
    }

    @Test fun `a blank or missing file name still reads as a sentence`() {
        assertEquals(
            "Already downloading this file · tap ↓ to follow progress",
            PhormiDownloadQueuePolicy.message(PhormiDownloadQueuePolicy.Outcome.AlreadyDownloading("  "))
        )
        assertEquals(
            "This download was blocked by your network settings",
            PhormiDownloadQueuePolicy.message(PhormiDownloadQueuePolicy.Outcome.Refused("   "))
        )
        assertEquals(
            "Cannot download this link",
            PhormiDownloadQueuePolicy.message(PhormiDownloadQueuePolicy.Outcome.NotQueued(""))
        )
    }

    @Test fun `a long file name is shortened at a word boundary, not mid-word`() {
        val limit = PhormiDownloadQueuePolicy.MAX_TITLE_IN_MESSAGE
        assertEquals("short.pdf", PhormiDownloadQueuePolicy.shorten("short.pdf"))
        // 27 characters: inside the budget, so it is repeated back whole.
        assertEquals(
            "at-the-limit-name-check.pdf",
            PhormiDownloadQueuePolicy.shorten("at-the-limit-name-check.pdf")
        )
        val words = PhormiDownloadQueuePolicy.shorten(
            "annual report of the republic of nigeria 2026 final signed.pdf"
        )
        assertTrue("a shortened name is marked as shortened: $words", words.endsWith("…"))
        assertTrue("kept within the toast budget: $words", words.length <= limit)
        assertFalse("never cut inside a word", words.contains("republic of nig"))
        assertTrue("the file is still recognisable", words.startsWith("annual report of the"))

        val oneLongToken = PhormiDownloadQueuePolicy.shorten(
            "aaaaaaaaaabbbbbbbbbbccccccccccddddddddddeeeeeeeeee.pdf"
        )
        assertTrue("a shortened token is marked as shortened: $oneLongToken", oneLongToken.endsWith("…"))
        assertTrue("a single long token is hard-cut: $oneLongToken", oneLongToken.length <= limit)
    }
}
