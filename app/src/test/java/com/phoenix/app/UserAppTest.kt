package com.phoenix.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserAppTest {
    private fun counts(pkg: String, system: Boolean, target: Boolean = false, browser: Boolean = false, known: Boolean = false) =
        UserApp.counts(pkg, isSystem = system, isTarget = target, isBrowser = browser, isKnown = known)

    /** Журнал 29.11 19:30: com.miui.securitycenter — системный (в том числе обновлённый), не цель, не браузер, не известный: пропускается. */
    @Test fun systemNotTargetNotBrowserNotKnownIsSkipped() {
        assertFalse(counts("com.miui.securitycenter", system = true))
        assertFalse(counts("com.miui.notes", system = true))
    }

    @Test fun systemTargetCounts() {
        assertTrue(counts("com.example.system.target", system = true, target = true))
    }

    @Test fun systemBrowserCounts() {
        assertTrue(counts("com.android.chrome", system = true, browser = true))
    }

    /** YouTube на многих телефонах предустановлен, но это приложение пользователя с адресом проверки. */
    @Test fun systemKnownAppCounts() {
        assertTrue(counts("com.google.android.youtube", system = true, known = true))
    }

    @Test fun ordinaryAppCounts() {
        assertTrue(counts("org.telegram.messenger", system = false))
    }

    @Test fun emptyPackageDoesNotCount() {
        assertFalse(counts("", system = false))
    }

    @Test fun firstCountedOfRecentIsTaken() {
        val recent = listOf("com.miui.securitycenter", "com.miui.notes", "org.telegram.messenger")
        val system = setOf("com.miui.securitycenter", "com.miui.notes")
        val first = recent.firstOrNull { counts(it, it in system) }
        assertTrue(first == "org.telegram.messenger")
    }
}
