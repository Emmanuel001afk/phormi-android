package com.uong.phormi

/** Pure decisions for safe HTTP range-resume recovery. */
internal object PhormiDownloadResumePolicy {
    const val MAX_CLEAN_RESTARTS = 1

    enum class ResponseAction { ACCEPT, CLEAN_RESTART, FAIL }

    /** Range requests must match bytes physically present; persisted progress can be ahead of a crash-truncated file. */
    @Suppress("UNUSED_PARAMETER")
    fun resumeOffset(persistedProgress: Long, actualFileLength: Long?, hasPartialFile: Boolean): Long =
        if (!hasPartialFile) 0L else actualFileLength?.coerceAtLeast(0L) ?: 0L

    fun responseAction(
        existingBytes: Long,
        statusCode: Int,
        rangeStart: Long?,
        cleanRestartsUsed: Int
    ): ResponseAction {
        if (statusCode == 416) {
            return if (existingBytes > 0L && mayRestart(cleanRestartsUsed)) {
                ResponseAction.CLEAN_RESTART
            } else {
                ResponseAction.FAIL
            }
        }
        if (statusCode == 206 && rangeStart != existingBytes) {
            return if (existingBytes > 0L && mayRestart(cleanRestartsUsed)) {
                ResponseAction.CLEAN_RESTART
            } else {
                ResponseAction.FAIL
            }
        }
        return ResponseAction.ACCEPT
    }

    fun mayRestart(restartsAlreadyUsed: Int): Boolean =
        restartsAlreadyUsed < MAX_CLEAN_RESTARTS

    /** The persisted states that promise a worker is transferring this record right now. */
    private val ACTIVE_STATES = setOf("QUEUED", "RUNNING")

    /**
     * A record is stranded when it claims to be active but no transfer service exists to
     * perform it.
     *
     * The service re-attaches persisted QUEUED/RUNNING records when Android recreates it,
     * but Android does not always recreate it: a force-stop or a swipe-away usually does
     * not. Left alone, a stranded record keeps the browser badge counting a download that
     * is not happening and shows a progress bar on the Downloads screen that never moves.
     * A paused, failed, cancelled or completed record is not a promise of a transfer, so it
     * is never stranded - a paused download waits for the user, not for a worker.
     *
     * @param state persisted state name
     * @param serviceLive whether the transfer service owns the queue in this process
     */
    fun isStranded(state: String, serviceLive: Boolean): Boolean =
        !serviceLive && state in ACTIVE_STATES
}
