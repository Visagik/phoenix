package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogWindowTest {
    @Test fun growsByStepsUpToMax() {
        assertEquals(12_000, LogWindow.next(LogWindow.FIRST))
        assertEquals(36_000, LogWindow.next(12_000))
        assertEquals(LogWindow.MAX, LogWindow.next(36_000))
        assertEquals(LogWindow.MAX, LogWindow.next(LogWindow.MAX))
    }

    @Test fun buttonOnlyWhileMoreMayExist() {
        assertTrue(LogWindow.canGrow(LogWindow.FIRST, LogWindow.FIRST))
        assertFalse(LogWindow.canGrow(LogWindow.FIRST, 900))
        assertFalse(LogWindow.canGrow(LogWindow.MAX, LogWindow.MAX))
    }
}
