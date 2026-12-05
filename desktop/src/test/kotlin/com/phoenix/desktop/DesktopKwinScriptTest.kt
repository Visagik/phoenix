package com.phoenix.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DesktopKwinScriptTest {
    private val files = mapOf("metadata.json" to "{\"id\":1}".toByteArray(), "contents/code/main.js" to "// js".toByteArray())
    private fun home() = java.nio.file.Files.createTempDirectory("phx-kwin").toFile()

    private fun script(home: File, cmds: MutableList<List<String>>, result: (List<String>) -> CmdResult? = { CmdResult(0, "") }, res: (String) -> ByteArray? = files::get) =
        KwinScript(home, { cmds += it; result(it) }, res)

    @Test fun installCopiesFilesThenEnablesThenReconfigures() {
        val h = home(); val cmds = ArrayList<List<String>>(); val log = ArrayList<String>()
        try {
            val s = script(h, cmds)
            assertFalse(s.isInstalled())
            assertNull(s.install { log += it })
            assertTrue(s.isInstalled())
            assertEquals("{\"id\":1}", File(h, ".local/share/kwin/scripts/phoenix-active/metadata.json").readText())
            assertEquals("// js", File(h, ".local/share/kwin/scripts/phoenix-active/contents/code/main.js").readText())
            assertEquals(listOf(
                listOf("kwriteconfig6", "--file", "kwinrc", "--group", "Plugins", "--key", "phoenix-activeEnabled", "true"),
                listOf("dbus-send", "--session", "--dest=org.kde.KWin", "/KWin", "org.kde.KWin.reconfigure"),
            ), cmds)
            assertEquals(3, log.size)
            assertTrue(log.all { it.startsWith("KWIN: ") })
        } finally { h.deleteRecursively() }
    }

    @Test fun uninstallDisablesReconfiguresAndDeletes() {
        val h = home(); val cmds = ArrayList<List<String>>(); val log = ArrayList<String>()
        try {
            val s = script(h, cmds)
            s.install { }
            cmds.clear()
            assertNull(s.uninstall { log += it })
            assertFalse(s.isInstalled())
            assertFalse(File(h, ".local/share/kwin/scripts/phoenix-active").exists())
            assertEquals("false", cmds[0].last())
            assertEquals("org.kde.KWin.reconfigure", cmds[1].last())
            assertEquals(3, log.size)
        } finally { h.deleteRecursively() }
    }

    @Test fun failedCommandGivesTextNotException() {
        val h = home(); val log = ArrayList<String>()
        try {
            val s = script(h, ArrayList(), { null })
            val e = s.install { log += it }
            assertNotNull(e)
            assertTrue(e!!.contains("kwriteconfig6"))
            assertTrue(log.any { it.startsWith("KWIN: ошибка") })
            val s2 = script(h, ArrayList(), { CmdResult(1, "что-то пошло не так\nвторая строка") })
            val e2 = s2.install { }
            assertTrue(e2!!.contains("код 1") && e2.contains("что-то пошло не так") && !e2.contains("вторая"))
        } finally { h.deleteRecursively() }
    }

    @Test fun uninstallRunsAllStepsEvenAfterAnError() {
        val h = home(); val cmds = ArrayList<List<String>>()
        try {
            val s = script(h, cmds, { if (it[0] == "kwriteconfig6") null else CmdResult(0, "") })
            s.install { }
            cmds.clear()
            val e = s.uninstall { }
            assertNotNull(e)
            assertEquals(2, cmds.size) // выключение не вышло, но перечитывание и удаление выполнены
            assertFalse(s.isInstalled())
        } finally { h.deleteRecursively() }
    }

    @Test fun missingResourceGivesError() {
        val h = home()
        try {
            val e = script(h, ArrayList(), res = { null }).install { }
            assertTrue(e!!.contains("не найден"))
        } finally { h.deleteRecursively() }
    }

    @Test fun enabledReadAndKdeDetection() {
        val h = home()
        try {
            assertTrue(script(h, ArrayList(), { CmdResult(0, "true\n") }).isEnabled())
            assertFalse(script(h, ArrayList(), { CmdResult(0, "") }).isEnabled())
            assertFalse(script(h, ArrayList(), { null }).isEnabled())
            assertTrue(KwinScript.isKde("KDE"))
            assertTrue(KwinScript.isKde("ubuntu:KDE"))
            assertTrue(KwinScript.isKde("kde"))
            assertFalse(KwinScript.isKde("X-Cinnamon"))
            assertFalse(KwinScript.isKde("GNOME"))
            assertFalse(KwinScript.isKde(null))
        } finally { h.deleteRecursively() }
    }
}
