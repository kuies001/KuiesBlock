package tw.kuies.block.filter

import kotlin.math.abs

/**
 * A temporarily paused local filter, anchored to the monotonic clock.
 *
 * Why both clocks: Android's `elapsedRealtime` includes deep sleep and never jumps when the wall
 * clock is adjusted, so it is the only safe source for "when does this end". The wall clock is only
 * stored as a boot anchor (`wall - elapsed`, i.e. the approximate boot time) so a device reboot —
 * where `elapsedRealtime` restarts from zero — is detected and fails closed. A wall-clock change
 * bigger than the tolerance also fails closed, restoring normal filtering early instead of letting a
 * clock rollback extend the pause.
 */
data class FilterPauseRecord(
    val startedElapsedMillis: Long,
    val untilElapsedMillis: Long,
    val bootAnchorEpochMillis: Long,
    /** Android BOOT_COUNT when the pause started, or -1 when unavailable. */
    val bootCount: Int = -1
)

sealed interface FilterPauseEvaluation {
    /** No stored pause at all. */
    data object Off : FilterPauseEvaluation

    /** Paused, with at most this many milliseconds left. */
    data class Active(val remainingMillis: Long) : FilterPauseEvaluation

    /** The deadline (or reboot/clock anomaly) ended it; caller must clear and fail closed. */
    data object Ended : FilterPauseEvaluation

    /** The stored record is impossible (corrupt, too long, reboot, clock moved); fail closed. */
    data object Invalid : FilterPauseEvaluation
}

object FilterPausePolicy {

    /** The only pause length offered in v0.7.2: one simple, visible window. */
    const val DURATION_MILLIS = 5 * 60_000L

    /** Longer stored deadlines are rejected, so no record can ever become an indefinite exception. */
    const val MAX_DURATION_MILLIS = DURATION_MILLIS

    /** Allowed drift between the stored boot anchor and `wall - elapsed` (NTP corrections). */
    const val BOOT_ANCHOR_TOLERANCE_MILLIS = 120_000L

    fun newRecord(
        nowElapsedMillis: Long,
        nowEpochMillis: Long,
        bootCount: Int = -1
    ): FilterPauseRecord =
        FilterPauseRecord(
            startedElapsedMillis = nowElapsedMillis,
            untilElapsedMillis = nowElapsedMillis + DURATION_MILLIS,
            bootAnchorEpochMillis = nowEpochMillis - nowElapsedMillis,
            bootCount = bootCount
        )

    fun evaluate(
        record: FilterPauseRecord?,
        nowElapsedMillis: Long,
        nowEpochMillis: Long,
        nowBootCount: Int = -1
    ): FilterPauseEvaluation {
        if (record == null) return FilterPauseEvaluation.Off
        val duration = record.untilElapsedMillis - record.startedElapsedMillis
        if (record.startedElapsedMillis < 0L || record.untilElapsedMillis <= 0L ||
            duration <= 0L || duration > MAX_DURATION_MILLIS
        ) {
            return FilterPauseEvaluation.Invalid
        }
        // A different Android boot count is decisive even when the time anchors happen to look close.
        if (record.bootCount >= 0 && nowBootCount >= 0 && record.bootCount != nowBootCount) {
            return FilterPauseEvaluation.Invalid
        }
        // elapsedRealtime restarts at boot, so a stored start in the "future" means a reboot or a
        // corrupted record: never honour a pause from an earlier boot.
        if (nowElapsedMillis < record.startedElapsedMillis) return FilterPauseEvaluation.Invalid
        val anchor = nowEpochMillis - nowElapsedMillis
        if (abs(anchor - record.bootAnchorEpochMillis) > BOOT_ANCHOR_TOLERANCE_MILLIS) {
            return FilterPauseEvaluation.Invalid
        }
        if (nowElapsedMillis >= record.untilElapsedMillis) return FilterPauseEvaluation.Ended
        return FilterPauseEvaluation.Active(record.untilElapsedMillis - nowElapsedMillis)
    }

    /** Convenience for the packet path: true only while a valid, unexpired pause is in force. */
    fun isActive(
        record: FilterPauseRecord?,
        nowElapsedMillis: Long,
        nowEpochMillis: Long,
        nowBootCount: Int = -1
    ): Boolean = evaluate(record, nowElapsedMillis, nowEpochMillis, nowBootCount) is FilterPauseEvaluation.Active
}
