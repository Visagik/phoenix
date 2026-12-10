package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaughtLogTest {
    @Test fun lineHasPlaceAndTypeOnly() {
        val e = java.io.IOException("connect to 203.0.113.7:443 failed, key=vless://secret")
        val s = CaughtLog.line("сохранение статистики", e)
        assertEquals("WARN: сохранение статистики — IOException", s)
        assertFalse(s.contains("203.0.113.7")); assertFalse(s.contains("vless"))
    }

    @Test fun longPlaceIsCut() {
        assertTrue(CaughtLog.line("а".repeat(300), RuntimeException()).length < 120)
    }

    @Test fun anonymousClassStillGetsAWord() {
        val e = object : Exception() {}
        assertTrue(CaughtLog.line("где-то", e).startsWith("WARN: где-то — "))
    }
}
