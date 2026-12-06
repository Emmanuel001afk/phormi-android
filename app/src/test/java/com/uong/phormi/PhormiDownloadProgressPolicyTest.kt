package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiDownloadProgressPolicyTest {
    private val progress = PhormiDownloadProgressPolicy.Change.PROGRESS
    private val outcome = PhormiDownloadProgressPolicy.Change.OUTCOME

    @Test fun `a change the browser would act on is written when it happens`() {
        // A state change, a destination or a validator decides what a restarted browser does,
        // so none of them may wait for a heartbeat - even one millisecond after the last write.
        val justWritten = 10_000L
        assertTrue(
            "an outcome change must be written straight away",
            PhormiDownloadProgressPolicy.mustWriteNow(outcome, justWritten, justWritten + 1L)
        )
        PhormiDownloadProgressPolicy.Change.values().forEach { change ->
            if (change != progress) {
                assertTrue(
                    "$change must never be throttled",
                    PhormiDownloadProgressPolicy.mustWriteNow(change, justWritten, justWritten)
                )
            }
        }
    }

    @Test fun `progress is the only change disk can wait for`() {
        val lastWrite = 10_000L
        val aMomentLater = lastWrite + PhormiDownloadProgressPolicy.TICK_MS
        assertFalse(
            "a progress report inside the interval must wait",
            PhormiDownloadProgressPolicy.mustWriteNow(progress, lastWrite, aMomentLater)
        )
        assertTrue(
            "the same moment must still write an outcome change",
            PhormiDownloadProgressPolicy.mustWriteNow(outcome, lastWrite, aMomentLater)
        )
    }

    @Test fun `the first report of the process is written`() {
        // Nothing has been snapshotted yet, so waiting would leave a transfer with no record at
        // all if the process died inside the first interval.
        assertTrue(
            "an unwritten snapshot is always due",
            PhormiDownloadProgressPolicy.heartbeatDue(0L, 0L)
        )
        assertTrue(
            "an unwritten snapshot is always due",
            PhormiDownloadProgressPolicy.mustWriteNow(progress, 0L, PhormiDownloadProgressPolicy.TICK_MS)
        )
    }

    @Test fun `the heartbeat fires at the interval and not before it`() {
        val interval = PhormiDownloadProgressPolicy.PERSIST_INTERVAL_MS
        val lastWrite = 60_000L
        assertFalse(
            "one millisecond short of the interval must still wait",
            PhormiDownloadProgressPolicy.heartbeatDue(lastWrite, lastWrite + interval - 1L)
        )
        assertTrue(
            "exactly the interval must write",
            PhormiDownloadProgressPolicy.heartbeatDue(lastWrite, lastWrite + interval)
        )
        assertTrue(
            "past the interval must write",
            PhormiDownloadProgressPolicy.heartbeatDue(lastWrite, lastWrite + interval + 1L)
        )
    }

    @Test fun `a clock that moves backwards still writes`() {
        // The user changed the wall clock, or a network time correction landed. Waiting for the
        // clock to climb back would freeze the snapshot for as long as it was moved.
        assertTrue(
            "a clock moved backwards must write and re-arm",
            PhormiDownloadProgressPolicy.heartbeatDue(10_000L, 9_000L)
        )
        assertTrue(
            "a clock moved backwards must write and re-arm",
            PhormiDownloadProgressPolicy.mustWriteNow(progress, 10_000L, 0L)
        )
    }

    @Test fun `any write re-arms the heartbeat because it carries the latest progress`() {
        var lastWriteAt = 0L
        assertTrue(
            "the first tick is due",
            PhormiDownloadProgressPolicy.mustWriteNow(progress, lastWriteAt, 350L)
        )
        lastWriteAt = 350L
        // An outcome change lands before the interval is up and writes the whole list, progress
        // included, so the progress clock starts again from there.
        assertTrue(
            "the outcome change writes",
            PhormiDownloadProgressPolicy.mustWriteNow(outcome, lastWriteAt, 4_000L)
        )
        lastWriteAt = 4_000L
        assertFalse(
            "progress must now wait for the interval after the outcome write",
            PhormiDownloadProgressPolicy.mustWriteNow(progress, lastWriteAt, 5_250L)
        )
        assertTrue(
            "progress is due again one interval after the outcome write",
            PhormiDownloadProgressPolicy.mustWriteNow(progress, lastWriteAt, 9_000L)
        )
    }

    @Test fun `a thirty second transfer snapshots a handful of times instead of every tick`() {
        // A realistic wall clock, because a lastWriteAt of 0 is the "never written in this
        // process" sentinel and a simulation starting at t=0 would write twice for one report.
        var lastWriteAt = 0L
        var writes = 0
        var ticks = 0
        val start = 1_000_000L
        var now = start
        while (now <= start + 30_000L) {
            ticks++
            if (PhormiDownloadProgressPolicy.mustWriteNow(progress, lastWriteAt, now)) {
                writes++
                lastWriteAt = now
            }
            now += PhormiDownloadProgressPolicy.TICK_MS
        }
        // The old path wrote the whole download history on every one of these ticks, twice
        // parsed and once serialized, under the lock the UI thread needs.
        assertEquals("a thirty second transfer ticks every 350 ms", 86L, ticks.toLong())
        assertEquals("and snapshots six times, not once per tick", 6L, writes.toLong())
        assertTrue("a transfer must tick many times, saw $ticks", ticks > 80)
        assertTrue("writes ($writes) must be a fraction of ticks ($ticks)", writes * 10 < ticks)
        assertTrue("a long transfer must still be snapshotted repeatedly, saw $writes", writes >= 5)
    }

    @Test fun `the heartbeat sits between the tick and anything a user would notice`() {
        assertTrue(
            "disk writes must be rarer than the transfer's own reports",
            PhormiDownloadProgressPolicy.PERSIST_INTERVAL_MS >= PhormiDownloadProgressPolicy.TICK_MS * 4L
        )
        assertTrue(
            "a snapshot must never be more than half a minute behind a live transfer",
            PhormiDownloadProgressPolicy.PERSIST_INTERVAL_MS <= 30_000L
        )
        assertTrue("the transfer must report faster than once a second", PhormiDownloadProgressPolicy.TICK_MS < 1_000L)
    }
}
