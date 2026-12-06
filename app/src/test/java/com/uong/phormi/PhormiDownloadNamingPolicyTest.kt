package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiDownloadNamingPolicyTest {
    private fun name(candidate: String, vararg taken: String, maxSuffix: Int = PhormiDownloadNamingPolicy.MAX_SUFFIX): String? =
        PhormiDownloadNamingPolicy.uniqueFileName(
            candidate,
            PhormiDownloadNamingPolicy.takenAmong(taken.toList()),
            maxSuffix
        )

    @Test fun `a free name is used exactly as the server gave it`() {
        assertEquals("report.pdf", name("report.pdf"))
        assertEquals("report.pdf", name("report.pdf", "other.pdf"))
        assertEquals("a candidate is trimmed before it is compared", "report.pdf", name("  report.pdf  "))
    }

    @Test fun `a taken name takes MediaStore's own suffix shape`() {
        assertEquals("report (1).pdf", name("report.pdf", "report.pdf"))
        assertEquals(
            "report (2).pdf",
            name("report.pdf", "report.pdf", "report (1).pdf")
        )
        assertEquals(
            "report (3).pdf",
            name("report.pdf", "report.pdf", "report (1).pdf", "report (2).pdf")
        )
    }

    @Test fun `names without a usable extension still read correctly`() {
        assertEquals("notes (1)", name("notes", "notes"))
        // A leading dot is part of the name, not an extension with an empty stem.
        assertEquals(".gitignore (1)", name(".gitignore", ".gitignore"))
        assertEquals("archive.tar (1).gz", name("archive.tar.gz", "archive.tar.gz"))
    }

    @Test fun `a name that differs only by case is still a collision`() {
        // Removable storage and the older FUSE layers are case-insensitive, where
        // "Report.pdf" really would replace "report.pdf".
        assertEquals("report (1).pdf", name("report.pdf", "Report.PDF"))
        assertEquals("Report (1).PDF", name("Report.PDF", "report.pdf"))
        assertEquals("report (1).pdf", name("report.pdf", "  REPORT.PDF  "))
    }

    @Test fun `a blank name falls back instead of writing a hidden file`() {
        assertEquals("phormi_download", name(""))
        assertEquals("phormi_download", name("   "))
        assertEquals("phormi_download (1)", name("", "phormi_download"))
    }

    @Test fun `a long name leaves room for the suffix`() {
        val long = "x".repeat(250) + ".pdf"
        val result = name(long, long)
        assertNotNull("a long name still gets a destination", result)
        assertTrue(
            "fits the limit: ${result!!.length}",
            result.length <= PhormiDownloadNamingPolicy.MAX_NAME_LENGTH
        )
        assertTrue("the extension survives: ${result.takeLast(12)}", result.endsWith(" (1).pdf"))
    }

    @Test fun `every suffix taken fails rather than overwriting a file the user has`() {
        assertNull(name("a.pdf", "a.pdf", "a (1).pdf", "a (2).pdf", maxSuffix = 2))
        // One free slot anywhere in the range is enough.
        assertEquals("a (2).pdf", name("a.pdf", "a.pdf", "a (1).pdf", maxSuffix = 2))
    }

    @Test fun `the extension is split where the user reads it`() {
        assertEquals("report" to ".pdf", PhormiDownloadNamingPolicy.splitExtension("report.pdf"))
        assertEquals("archive.tar" to ".gz", PhormiDownloadNamingPolicy.splitExtension("archive.tar.gz"))
        assertEquals(".gitignore" to "", PhormiDownloadNamingPolicy.splitExtension(".gitignore"))
        assertEquals("notes" to "", PhormiDownloadNamingPolicy.splitExtension("notes"))
        assertEquals("trailing." to "", PhormiDownloadNamingPolicy.splitExtension("trailing."))
    }

    @Test fun `a folder snapshot is compared trimmed and case-folded`() {
        val taken = PhormiDownloadNamingPolicy.takenAmong(listOf("  Report.PDF ", "notes"))
        assertTrue(taken("report.pdf"))
        assertTrue(taken("REPORT.PDF"))
        assertTrue(taken(" notes "))
        assertFalse(taken("other.pdf"))
        assertFalse("an empty folder takes nothing", PhormiDownloadNamingPolicy.takenAmong(emptyList())("report.pdf"))
    }
}
