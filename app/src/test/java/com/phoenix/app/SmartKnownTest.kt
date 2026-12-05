package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartKnownTest {
    /** Замер из журнала 30.11 18:38 («Не работает»): сеть есть, интернет у сети есть, туннель не работает. */
    @Test fun tunnelDownMeasurementMeansSwitchServer() {
        val v = SmartVerdict.decide(false, false, false, "")
        assertEquals(SmartVerdict.Kind.SERVER_DEAD, v.kind)
        assertTrue(v.switchServer)
    }

    @Test fun sameMeasurementWithAppNamesTheApp() {
        val v = SmartVerdict.decide(false, false, false, "Telegram")
        assertEquals(SmartVerdict.Kind.SERVER_DEAD, v.kind)
        assertTrue(v.text.contains("Telegram"))
    }
}
