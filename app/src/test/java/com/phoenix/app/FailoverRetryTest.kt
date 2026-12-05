package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FailoverRetryTest {
    /** Журнал 29.11 18:52: один кандидат ответил поиску, связи нет, а от времени смены осталось почти всё. */
    @Test fun oneFailedCandidateWithBudgetLeftSearchesAgain() {
        assertTrue(FailoverGate.retrySearch(2, 90_000L))
    }

    @Test fun exhaustedBudgetDoesNotSearch() {
        assertFalse(FailoverGate.retrySearch(2, 0L))
        assertFalse(FailoverGate.retrySearch(2, FailoverBudget.MIN_STAGE_MS - 1))
        assertTrue(FailoverGate.retrySearch(2, FailoverBudget.MIN_STAGE_MS))
    }

    @Test fun threeRoundsAtMost() {
        assertEquals(3, FailoverGate.MAX_SEARCH_ROUNDS)
        assertTrue(FailoverGate.retrySearch(2, 60_000L))
        assertTrue(FailoverGate.retrySearch(3, 60_000L))
        assertFalse(FailoverGate.retrySearch(4, 60_000L))
    }

    @Test fun firstRoundIsNotARetry() {
        assertFalse(FailoverGate.retrySearch(1, 60_000L))
    }
}
