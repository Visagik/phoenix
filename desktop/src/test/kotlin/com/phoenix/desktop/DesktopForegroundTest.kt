package com.phoenix.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopForegroundTest {
    private val exes = mapOf(100 to "firefox", 200 to "Telegram", 300 to "java", 400 to "plasmashell", 500 to "krunner", 600 to "code")
    private fun log(own: Int = 999) = ForegroundLog(own, exes::get)
    private val MIN = 60_000L

    @Test fun idFromExeThenClassThenNothing() {
        assertEquals("firefox", ForegroundIds.appId("org.mozilla.firefox", 100, exes::get))
        assertEquals("telegram", ForegroundIds.appId("TelegramDesktop", 200, exes::get))
        assertEquals("org.example.app", ForegroundIds.appId("Org.Example.App", 777, exes::get)) // нет /proc: класс окна
        assertEquals("someclass", ForegroundIds.appId("SomeClass", 300, exes::get)) // java — обёртка: класс окна
        assertEquals("someclass", ForegroundIds.appId("SomeClass", 0, exes::get))
        assertEquals("", ForegroundIds.appId("", 777, exes::get))
    }

    @Test fun nonNumericPidFallsBackToWindowClass() {
        val l = log()
        assertEquals("APP: открыто someclass", l.onActivated("SomeClass", "не число", 0))
        assertEquals("APP: открыто other", l.onActivated("Other", "", 20_000))
        assertEquals("APP: открыто third", l.onActivated("Third", "-5", 40_000))
        assertEquals("APP: открыто fourth", l.onActivated("Fourth", "1.0", 60_000)) // double из JS тоже не годится как pid
        assertNull(l.onActivated("plasmashell", "abc", 80_000)) // оболочка по классу и без pid
        assertEquals("APP: открыто firefox", l.onActivated("x", " 100 ", 100_000)) // пробелы вокруг числа допустимы
    }

    @Test fun shellAndOwnWindowsAreIgnored() {
        val l = log(own = 600)
        assertNull(l.onActivated("plasmashell", "400", 0))
        assertNull(l.onActivated("krunner", "500", 1))
        assertNull(l.onActivated("org.kde.plasmashell", "12345", 2)) // нет /proc, но класс из списка
        assertNull(l.onActivated("org.kde.polkit-kde-authentication-agent-1", "12346", 3))
        assertNull(l.onActivated("Phoenix", "600", 4)) // сам Phoenix по pid
        assertTrue(l.recent(5).isEmpty())
        assertTrue(ForegroundIds.SHELL.containsAll(listOf("plasmashell", "krunner", "kwin_wayland", "ksplashqml", "xdg-desktop-portal-kde", "org.kde.polkit-kde-authentication-agent-1")))
    }

    @Test fun logLineOnlyOnChange() {
        val l = log()
        assertEquals("APP: открыто firefox", l.onActivated("firefox", "100", 0))
        assertNull(l.onActivated("firefox", "100", 30_000)) // то же приложение
        assertEquals("APP: открыто telegram", l.onActivated("x", "200", 40_000))
        assertEquals("APP: открыто firefox", l.onActivated("firefox", "100", 80_000)) // вернулись, прошло больше 10 с
    }

    @Test fun sameAppNotLoggedMoreOftenThanEveryTenSeconds() {
        val l = log()
        assertEquals("APP: открыто firefox", l.onActivated("firefox", "100", 0))
        assertEquals("APP: открыто telegram", l.onActivated("x", "200", 2_000))
        assertNull(l.onActivated("firefox", "100", 4_000)) // firefox писали 4 с назад
        assertEquals("APP: открыто telegram", l.onActivated("x", "200", 20_000)) // прошло 18 с
        assertEquals("APP: открыто firefox", l.onActivated("firefox", "100", 40_000))
    }

    @Test fun shellBetweenWindowsDoesNotRepeatTheLine() {
        val l = log()
        assertEquals("APP: открыто firefox", l.onActivated("firefox", "100", 0))
        assertNull(l.onActivated("krunner", "500", 1_000))
        assertNull(l.onActivated("firefox", "100", 2_000)) // оболочка приложением не была: смены нет
    }

    @Test fun recentKeepsTwentyMinutesNewestFirstWithoutRepeats() {
        val l = log()
        l.onActivated("firefox", "100", 0)
        l.onActivated("firefox", "100", 1 * MIN)
        l.onActivated("x", "200", 2 * MIN)
        l.onActivated("firefox", "100", 3 * MIN)
        l.onActivated("x", "600", 4 * MIN)
        val r = l.recent(5 * MIN)
        assertEquals(listOf("code", "firefox", "telegram", "firefox"), r.map { it.id }) // повторы подряд свернуты, чередование осталось
        assertEquals(4 * MIN, r[0].at)
        assertEquals(1 * MIN, r.last().at) // у свернутой пары — время последней активации
        val later = l.recent(22 * MIN + 30_000) // telegram (2 мин) уже старше 20 минут, firefox (3 мин) и code (4 мин) ещё нет
        assertEquals(listOf("code", "firefox"), later.map { it.id })
        assertTrue(l.recent(40 * MIN).isEmpty())
        assertEquals(20 * MIN, ForegroundIds.WINDOW_MS)
    }
}
