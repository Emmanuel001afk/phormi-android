package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiDownloadResumePolicyTest {
    @Test fun `resume offset follows the bytes on disk instead of stale progress`() {
        assertEquals(64L, PhormiDownloadResumePolicy.resumeOffset(
            persistedProgress = 128L, actualFileLength = 64L, hasPartialFile = true
        ))
        assertEquals(128L, PhormiDownloadResumePolicy.resumeOffset(
            persistedProgress = 64L, actualFileLength = 128L, hasPartialFile = true
        ))
        assertEquals(0L, PhormiDownloadResumePolicy.resumeOffset(
            persistedProgress = 128L, actualFileLength = 128L, hasPartialFile = false
        ))
        assertEquals(0L, PhormiDownloadResumePolicy.resumeOffset(
            persistedProgress = 0L, actualFileLength = -1L, hasPartialFile = true
        ))
    }

    @Test fun `416 clears a real partial once and cannot recurse after the reset`() {
        assertEquals(
            PhormiDownloadResumePolicy.ResponseAction.CLEAN_RESTART,
            PhormiDownloadResumePolicy.responseAction(
                existingBytes = 128L,
                statusCode = 416,
                rangeStart = null,
                cleanRestartsUsed = 0
            )
        )
        assertEquals(
            PhormiDownloadResumePolicy.ResponseAction.FAIL,
            PhormiDownloadResumePolicy.responseAction(
                existingBytes = 0L,
                statusCode = 416,
                rangeStart = null,
                cleanRestartsUsed = 1
            )
        )
        assertFalse(PhormiDownloadResumePolicy.mayRestart(PhormiDownloadResumePolicy.MAX_CLEAN_RESTARTS))
    }

    @Test fun `mismatched 206 restarts cleanly once then fails closed`() {
        assertEquals(
            PhormiDownloadResumePolicy.ResponseAction.CLEAN_RESTART,
            PhormiDownloadResumePolicy.responseAction(64L, 206, 12L, 0)
        )
        assertEquals(
            PhormiDownloadResumePolicy.ResponseAction.FAIL,
            PhormiDownloadResumePolicy.responseAction(0L, 206, 12L, 1)
        )
        assertEquals(
            PhormiDownloadResumePolicy.ResponseAction.FAIL,
            PhormiDownloadResumePolicy.responseAction(64L, 206, null, 1)
        )
    }

    @Test fun `a record left active by a dead process is stranded`() {
        // Android does not always restart the sticky transfer service after the process
        // dies. A record still claiming QUEUED/RUNNING then has no worker behind it, and
        // would sit on the Downloads screen as a progress bar that never moves while the
        // browser badge keeps counting a download that is not happening.
        assertTrue(PhormiDownloadResumePolicy.isStranded("RUNNING", serviceLive = false))
        assertTrue(PhormiDownloadResumePolicy.isStranded("QUEUED", serviceLive = false))
        assertFalse("a live service owns the queue and its states are the truth",
            PhormiDownloadResumePolicy.isStranded("RUNNING", serviceLive = true))
        assertFalse(PhormiDownloadResumePolicy.isStranded("QUEUED", serviceLive = true))
        assertFalse("a paused download waits for the user, not for a worker",
            PhormiDownloadResumePolicy.isStranded("PAUSED", serviceLive = false))
        listOf("COMPLETED", "FAILED", "CANCELLED").forEach {
            assertFalse("$it is not a promise of a transfer",
                PhormiDownloadResumePolicy.isStranded(it, serviceLive = false))
        }
        assertFalse("an unreadable state is not a promise of a transfer",
            PhormiDownloadResumePolicy.isStranded("", serviceLive = false))
    }

    @Test fun `matching partial ranges continue and fresh 206 must begin at zero`() {
        assertEquals(
            PhormiDownloadResumePolicy.ResponseAction.ACCEPT,
            PhormiDownloadResumePolicy.responseAction(64L, 206, 64L, 0)
        )
        assertEquals(
            PhormiDownloadResumePolicy.ResponseAction.ACCEPT,
            PhormiDownloadResumePolicy.responseAction(0L, 206, 0L, 0)
        )
        assertEquals(
            PhormiDownloadResumePolicy.ResponseAction.FAIL,
            PhormiDownloadResumePolicy.responseAction(0L, 206, null, 0)
        )
    }
}
