package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.kuies.block.filter.FilterPauseController
import tw.kuies.block.filter.FilterPauseEvaluation
import tw.kuies.block.filter.FilterPausePolicy
import tw.kuies.block.filter.FilterPauseRecord
import tw.kuies.block.filter.FilterPauseState

class FilterPausePolicyTest {

    private val startedElapsed = 10_000_000L
    private val startedWall = 1_800_000_000_000L
    private val record = FilterPausePolicy.newRecord(startedElapsed, startedWall)

    @Test
    fun aNewRecordIsActiveForExactlyFiveMinutesOnTheMonotonicClock() {
        assertEquals(FilterPausePolicy.DURATION_MILLIS, record.untilElapsedMillis - record.startedElapsedMillis)
        assertEquals(
            FilterPauseEvaluation.Active(FilterPausePolicy.DURATION_MILLIS),
            FilterPausePolicy.evaluate(record, startedElapsed, startedWall)
        )
        assertEquals(
            FilterPauseEvaluation.Active(1_000L),
            FilterPausePolicy.evaluate(record, startedElapsed + 299_000L, startedWall + 299_000L)
        )
    }

    @Test
    fun thePauseEndsAtTheDeadlineAndWithDeepSleepElapsed() {
        val afterDeadline = startedElapsed + FilterPausePolicy.DURATION_MILLIS
        assertEquals(
            FilterPauseEvaluation.Ended,
            FilterPausePolicy.evaluate(record, afterDeadline, startedWall + FilterPausePolicy.DURATION_MILLIS)
        )
        // Deep sleep: both clocks advance by the same amount, slot counts and still ends in time.
        val slept = 10 * 60_000L
        assertEquals(
            FilterPauseEvaluation.Ended,
            FilterPausePolicy.evaluate(record, startedElapsed + slept, startedWall + slept)
        )
        assertFalse(FilterPausePolicy.isActive(record, afterDeadline, startedWall + FilterPausePolicy.DURATION_MILLIS))
    }

    @Test
    fun aRebootInvalidatesTheRecordBecauseMonotonicTimeRestarted() {
        // After reboot elapsedRealtime is small again while the wall clock kept moving.
        val nowElapsed = 5_000L
        val nowWall = startedWall + 600_000L
        assertEquals(
            FilterPauseEvaluation.Invalid,
            FilterPausePolicy.evaluate(record, nowElapsed, nowWall)
        )
        assertFalse(FilterPausePolicy.isActive(record, nowElapsed, nowWall))
    }

    @Test
    fun aWallClockRollbackFailsClosedInsteadOfExtendingThePause() {
        val wallRolledBack = startedWall - 3_600_000L
        val nowElapsed = startedElapsed + 60_000L
        assertEquals(
            FilterPauseEvaluation.Invalid,
            FilterPausePolicy.evaluate(record, nowElapsed, wallRolledBack + 60_000L)
        )
        assertFalse(FilterPausePolicy.isActive(record, nowElapsed, wallRolledBack + 60_000L))
    }

    @Test
    fun smallNtpDriftStillKeepsThePause() {
        val drift = 30_000L
        assertEquals(
            FilterPauseEvaluation.Active(FilterPausePolicy.DURATION_MILLIS - 60_000L),
            FilterPausePolicy.evaluate(
                record,
                startedElapsed + 60_000L,
                startedWall + 60_000L + drift
            )
        )
    }

    @Test
    fun anOverLongOrImpossibleStoredRecordIsRejected() {
        val tenMinutes = record.copy(untilElapsedMillis = record.startedElapsedMillis + 600_000L)
        assertEquals(
            FilterPauseEvaluation.Invalid,
            FilterPausePolicy.evaluate(tenMinutes, startedElapsed, startedWall)
        )
        val backwards = record.copy(untilElapsedMillis = record.startedElapsedMillis - 1L)
        assertEquals(
            FilterPauseEvaluation.Invalid,
            FilterPausePolicy.evaluate(backwards, startedElapsed, startedWall)
        )
        assertEquals(FilterPauseEvaluation.Off, FilterPausePolicy.evaluate(null, startedElapsed, startedWall))
    }

    @Test
    fun controllerPersistsPauseAndClearsItOnResume() {
        val prefs = FakeSharedPreferences()
        var elapsed = startedElapsed
        var wall = startedWall
        val controller = FilterPauseController(prefs, { elapsed }, { wall })

        val paused = controller.pause() as FilterPauseState.Paused
        assertEquals(FilterPausePolicy.DURATION_MILLIS, paused.remainingMillis)
        assertTrue(controller.isPausedNow())
        assertEquals(paused, controller.refresh())

        elapsed += 59_000L
        wall += 59_000L
        assertEquals(FilterPauseState.Paused(FilterPausePolicy.DURATION_MILLIS - 59_000L), controller.refresh())

        assertEquals(FilterPauseState.Off, controller.resume())
        assertFalse(controller.isPausedNow())
        assertNull(controller.currentRecord())
    }

    @Test
    fun controllerExpiresAndClearsTheStoredRecord() {
        val prefs = FakeSharedPreferences()
        var elapsed = startedElapsed
        var wall = startedWall
        val controller = FilterPauseController(prefs, { elapsed }, { wall })
        controller.pause()

        elapsed += FilterPausePolicy.DURATION_MILLIS + 1L
        wall += FilterPausePolicy.DURATION_MILLIS + 1L
        assertEquals(FilterPauseState.Off, controller.refresh())
        assertNull(prefs.getString("filter_pause_until_elapsed", null))
        assertFalse(prefs.contains("filter_pause_until_elapsed"))
        assertFalse(controller.isPausedNow())
    }

    @Test
    fun controllerFailsClosedAfterARebootOrClockAnomaly() {
        val prefs = FakeSharedPreferences()
        var elapsed = startedElapsed
        var wall = startedWall
        val controller = FilterPauseController(prefs, { elapsed }, { wall })
        controller.pause()

        // Reboot: elapsed restarts near zero, wall clock advanced.
        elapsed = 2_000L
        wall = startedWall + 120_000L
        assertEquals(FilterPauseState.Off, controller.refresh())
        assertNull(controller.currentRecord())
    }

    @Test
    fun aDifferentBootCountInvalidatesThePauseEvenIfTimeAnchorsLookClose() {
        val recordWithBoot = FilterPausePolicy.newRecord(startedElapsed, startedWall, bootCount = 5)
        val nowElapsed = startedElapsed + 60_000L
        val nowWall = startedWall + 60_000L
        assertEquals(
            FilterPauseEvaluation.Active(FilterPausePolicy.DURATION_MILLIS - 60_000L),
            FilterPausePolicy.evaluate(recordWithBoot, nowElapsed, nowWall, nowBootCount = 5)
        )
        assertEquals(
            FilterPauseEvaluation.Invalid,
            FilterPausePolicy.evaluate(recordWithBoot, nowElapsed, nowWall, nowBootCount = 6)
        )
        assertFalse(
            FilterPausePolicy.isActive(
                recordWithBoot,
                nowElapsed,
                nowWall,
                nowBootCount = 6
            )
        )
    }

    @Test
    fun controllerPersistsBootCountAndFailsClosedWhenItChanges() {
        val prefs = FakeSharedPreferences()
        var bootCount = 7
        val controller = FilterPauseController(
            prefs,
            { startedElapsed },
            { startedWall },
            { bootCount }
        )
        assertTrue(controller.pause() is FilterPauseState.Paused)
        assertEquals(7, prefs.getInt("filter_pause_boot_count", -1))
        assertEquals(FilterPauseEvaluation.Active(FilterPausePolicy.DURATION_MILLIS), controller.evaluateNow())
        bootCount = 8
        assertEquals(FilterPauseState.Off, controller.refresh())
        assertFalse(prefs.contains("filter_pause_until_elapsed"))
        assertFalse(prefs.contains("filter_pause_boot_count"))
    }

    @Test
    fun controllerFailsClosedOnCorruptTypesOnDisk() {
        val prefs = FakeSharedPreferences()
        prefs.rawPut("filter_pause_started_elapsed", "oops")
        prefs.rawPut("filter_pause_until_elapsed", "oops")
        prefs.rawPut("filter_pause_boot_anchor", "oops")
        val controller = FilterPauseController(prefs, { startedElapsed }, { startedWall })
        assertEquals(FilterPauseState.Off, controller.refresh())
        assertFalse(prefs.contains("filter_pause_until_elapsed"))
        assertFalse(controller.isPausedNow())
    }
}
