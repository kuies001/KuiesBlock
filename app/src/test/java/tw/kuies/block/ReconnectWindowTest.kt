package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.kuies.block.vpn.ReconnectWindow

/** The reconnect budget must start once, never extend on repeated events, and expire honestly. */
class ReconnectWindowTest {

    @Test
    fun startsOnceAndRepeatedEventsDoNotExtendTheDeadline() {
        val window = ReconnectWindow(budgetMillis = 10_000L)

        assertTrue(window.start(1_000L))
        assertTrue(window.isActive)
        assertFalse(window.start(5_000L))
        assertFalse(window.isExpired(10_999L))
        assertEquals(1_000L, window.remainingMillis(10_000L))
        assertTrue(window.isExpired(11_000L))
    }

    @Test
    fun expiryIsFalseBeforeTheBudgetAndTrueAtTheBoundary() {
        val window = ReconnectWindow(budgetMillis = 10_000L)
        window.start(0L)

        assertFalse(window.isExpired(9_999L))
        assertTrue(window.isExpired(10_000L))
        assertEquals(0L, window.remainingMillis(20_000L))
    }

    @Test
    fun clearEndsTheWindowSoALaterNetworkEventCanStartAFreshOne() {
        val window = ReconnectWindow(budgetMillis = 1_000L)
        window.start(100L)
        window.clear()

        assertFalse(window.isActive)
        assertFalse(window.isExpired(5_000L))
        assertTrue(window.start(5_000L))
        assertTrue(window.isExpired(6_000L))
    }
}
