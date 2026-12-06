package com.uong.phormi

/**
 * When a change to a download has to reach disk.
 *
 * The persisted list is a recovery snapshot, not a progress bar, and two different clocks
 * touch a transfer:
 *
 * - [TICK_MS] is how often the transfer loop reports the bytes it has moved. That report goes
 *   into the engine's in-memory list, which is what the Downloads screen, the browser badge
 *   and the transfer notification read - so the numbers the user watches still move at this
 *   speed.
 * - [PERSIST_INTERVAL_MS] is how often those reports are written out. Progress is the one
 *   change disk can wait for: resume reads the length of the partial file and never the
 *   persisted byte count, so a snapshot a few seconds behind costs no re-downloaded bytes and
 *   no wrong state after a restart.
 *
 * Everything else - a state change, the destination, the validators, a row added or removed -
 * decides what a restarted browser would do, so it is written when it happens.
 *
 * Writing the whole list on every tick was the old behaviour and it was expensive in the wrong
 * place: each tick re-parsed the download history twice and re-serialized it once while holding
 * the one lock the UI thread also needs for the badge and for the Downloads screen's poll, and
 * every write queued a full-blob `apply()` that Android waits for on the main thread at
 * lifecycle transitions.
 */
object PhormiDownloadProgressPolicy {
    /** How often the transfer loop reports moved bytes to the engine. */
    const val TICK_MS = 350L

    /** Longest a progress-only change may stay off disk. */
    const val PERSIST_INTERVAL_MS = 5_000L

    /** What a change to a download row means for the snapshot on disk. */
    enum class Change {
        /** Bytes moved. Display state: resume rebuilds it from the partial file. */
        PROGRESS,

        /** Anything a restarted browser would act on: state, destination, validators, the list itself. */
        OUTCOME
    }

    /**
     * Whether [change] has to be on disk now.
     *
     * @param lastWriteAt when the snapshot was last written, `0` when it never was in this process
     * @param now the current wall-clock time
     */
    fun mustWriteNow(change: Change, lastWriteAt: Long, now: Long): Boolean =
        change == Change.OUTCOME || heartbeatDue(lastWriteAt, now)

    /**
     * Whether progress reports have waited long enough for the snapshot to catch up.
     *
     * The first report of the process always writes, so a transfer that ends inside one
     * interval still leaves a snapshot behind. A clock that moves backwards - the user set the
     * wall clock, or a network time correction landed - must not freeze the snapshot until it
     * climbs back, so that is a write too.
     */
    fun heartbeatDue(lastWriteAt: Long, now: Long): Boolean {
        if (lastWriteAt <= 0L) return true
        if (now < lastWriteAt) return true
        return now - lastWriteAt >= PERSIST_INTERVAL_MS
    }
}
