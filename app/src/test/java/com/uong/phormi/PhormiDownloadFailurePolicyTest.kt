package com.uong.phormi

import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.*
import org.junit.Test

class PhormiDownloadFailurePolicyTest {
    private fun reason(failure: Throwable): String? =
        PhormiDownloadFailurePolicy.classify(failure)?.reason

    @Test fun `a full disk is not a dropped connection`() {
        // The errno usually arrives on the message of a plain IOException, or on its cause.
        assertEquals(
            PhormiDownloadFailurePolicy.NO_SPACE,
            reason(IOException("write failed: ENOSPC (No space left on device)"))
        )
        assertEquals(PhormiDownloadFailurePolicy.NO_SPACE, reason(IOException("No space left on device")))
        assertEquals(
            PhormiDownloadFailurePolicy.NO_SPACE,
            reason(IOException("Could not write", IllegalStateException("ENOSPC")))
        )
        assertEquals(PhormiDownloadFailurePolicy.NO_SPACE, reason(IOException("Disk quota exceeded")))
        // Storage beats a network-shaped wrapper: the bytes have nowhere to go either way.
        assertEquals(
            PhormiDownloadFailurePolicy.NO_SPACE,
            reason(SocketException("write failed: ENOSPC (No space left on device)"))
        )
    }

    @Test fun `an unwritable downloads folder is permanent`() {
        assertEquals(
            PhormiDownloadFailurePolicy.CANNOT_WRITE,
            reason(IOException("open failed: EROFS (Read-only file system)"))
        )
        assertEquals(PhormiDownloadFailurePolicy.CANNOT_WRITE, reason(IOException("Permission denied")))
        assertEquals(
            PhormiDownloadFailurePolicy.CANNOT_WRITE,
            reason(FileNotFoundException("/storage/emulated/0/Download/report.pdf (Permission denied)"))
        )
        assertEquals(PhormiDownloadFailurePolicy.CANNOT_WRITE, reason(IOException("Could not open download")))
        assertEquals(PhormiDownloadFailurePolicy.CANNOT_WRITE, reason(IOException("Invalid download path")))
    }

    @Test fun `the engine's own dead ends are reported in the user's words`() {
        assertEquals(
            PhormiDownloadFailurePolicy.CANNOT_CREATE,
            reason(IOException("Could not create the Downloads file"))
        )
        assertEquals(
            PhormiDownloadFailurePolicy.REDIRECT_LOOP,
            reason(IOException("Too many download redirects"))
        )
        assertEquals(
            PhormiDownloadFailurePolicy.UNREADABLE_RESPONSE,
            reason(ProtocolException("Unexpected status line: bad gateway"))
        )
    }

    @Test fun `a dropped connection is still worth waiting for`() {
        assertNull(reason(SocketTimeoutException("Read timed out")))
        assertNull(reason(UnknownHostException("example.com")))
        assertNull(reason(ConnectException("Failed to connect to example.com/1.2.3.4:443")))
        assertNull(reason(SocketException("Connection reset")))
        assertNull(reason(EOFException("stream was reset: CANCEL")))
        assertNull(reason(SSLHandshakeException("handshake failed")))
        assertNull(reason(IOException("Connection ended before the file was complete")))
        assertNull(reason(IOException("Server returned an empty download")))
        assertNull("a failure with nothing to go on is not diagnosed", reason(IOException()))
        // A refused connection is a network problem, not an unwritable Downloads folder.
        assertNull(reason(SocketException("EACCES (Permission denied)")))
    }

    @Test fun `a cause chain is followed but not forever`() {
        val wrapped = IOException("outer", IOException("middle", IOException("ENOSPC")))
        assertEquals(PhormiDownloadFailurePolicy.NO_SPACE, reason(wrapped))
        assertEquals(3, PhormiDownloadFailurePolicy.chainOf(wrapped).size)

        var deep: Throwable = IOException("bottom")
        repeat(PhormiDownloadFailurePolicy.MAX_CAUSE_DEPTH + 4) { index ->
            deep = IOException("wrapper $index", deep)
        }
        assertEquals(
            "the chain is capped",
            PhormiDownloadFailurePolicy.MAX_CAUSE_DEPTH,
            PhormiDownloadFailurePolicy.chainOf(deep).size
        )
    }

    @Test fun `every permanent reason is a sentence the user can act on`() {
        val reasons = listOf(
            PhormiDownloadFailurePolicy.NO_SPACE,
            PhormiDownloadFailurePolicy.CANNOT_WRITE,
            PhormiDownloadFailurePolicy.CANNOT_CREATE,
            PhormiDownloadFailurePolicy.REDIRECT_LOOP,
            PhormiDownloadFailurePolicy.UNREADABLE_RESPONSE
        )
        reasons.forEach { message ->
            assertTrue("$message should be a sentence", message.length > 20 && message.first().isUpperCase())
            assertFalse("$message should not leak an errno", message.contains("ENOSPC") || message.contains("EROFS"))
            assertFalse("$message should not name a Java type", message.contains("Exception"))
        }
        assertEquals("no two failures may share one wording", reasons.size, reasons.distinct().size)
    }
}
