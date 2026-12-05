package com.phoenix.desktop

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DesktopFilePickTest {
    private val home = "/home/u"

    // ---------- адреса из ответа портала ----------

    @Test fun uriSimple() = assertEquals(File("/home/u/a.txt"), FilePick.uriToFile("file:///home/u/a.txt"))

    @Test fun uriSpace() = assertEquals(File("/home/u/копия 1.txt"), FilePick.uriToFile("file:///home/u/%D0%BA%D0%BE%D0%BF%D0%B8%D1%8F%201.txt"))

    @Test fun uriCyrillicFolderAndPercentSign() {
        assertEquals(File("/home/u/Загрузки/100%.txt"), FilePick.uriToFile("file:///home/u/%D0%97%D0%B0%D0%B3%D1%80%D1%83%D0%B7%D0%BA%D0%B8/100%25.txt"))
        assertEquals(File("/home/u/a+b.txt"), FilePick.uriToFile("file:///home/u/a+b.txt"))
    }

    @Test fun uriLocalhost() = assertEquals(File("/tmp/x.txt"), FilePick.uriToFile("file://localhost/tmp/x.txt"))

    @Test fun uriNotFileIsNull() {
        assertNull(FilePick.uriToFile("http://example.org/a.txt"))
        assertNull(FilePick.uriToFile("document:///doc/1/a.txt"))
        assertNull(FilePick.uriToFile(""))
        assertNull(FilePick.uriToFile("file://"))
        assertNull(FilePick.uriToFile("file://otherhost/tmp/x.txt"))
        assertNull(FilePick.uriToFile("file:///tmp/%zz.txt"))
        assertNull(FilePick.uriToFile("file:///tmp/%2"))
    }

    // ---------- путь запроса и токен ----------

    @Test fun requestPathFromUniqueName() {
        assertEquals("/org/freedesktop/portal/desktop/request/1_42/phoenix_abc", FilePick.predictRequestPath(":1.42", "phoenix_abc"))
        assertEquals("/org/freedesktop/portal/desktop/request/1_2_3/t", FilePick.predictRequestPath(":1.2.3", "t"))
    }

    @Test fun tokenUsesOnlyAllowedCharacters() {
        val seen = HashSet<String>()
        repeat(200) {
            val t = FilePick.newToken()
            assertTrue(t, t.startsWith("phoenix_"))
            assertTrue(t, t.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' })
            seen += t
        }
        assertTrue("токены повторяются", seen.size > 190)
    }

    // ---------- аргументы kdialog и zenity ----------

    @Test fun kdialogArgs() {
        assertEquals(
            listOf("--title", "Сохранить копию", "--getsavefilename", "/home/u/a b.txt", "*.txt|Копия Phoenix (*.txt)"),
            FilePick.kdialogArgs(true, "Сохранить копию", "/home/u/a b.txt"),
        )
        assertEquals(
            listOf("--title", "Загрузить копию", "--getopenfilename", "/home/u/", "*.txt|Копия Phoenix (*.txt)"),
            FilePick.kdialogArgs(false, "Загрузить копию", "/home/u/"),
        )
    }

    @Test fun zenityArgs() {
        assertEquals(
            listOf("--file-selection", "--title=T", "--save", "--confirm-overwrite", "--filename=/home/u/a.txt", "--file-filter=Копия Phoenix | *.txt", "--file-filter=Все файлы | *"),
            FilePick.zenityArgs(true, "T", "/home/u/a.txt"),
        )
        val open = FilePick.zenityArgs(false, "T", "/home/u/")
        assertFalse("--save" in open); assertFalse("--confirm-overwrite" in open)
        assertEquals("--filename=/home/u/", open[2])
    }

    @Test fun startPathForOpenAndSave() {
        assertEquals("/home/u/a.txt", FilePick.startPath("/home/u/", "a.txt", true))
        assertEquals("/home/u/", FilePick.startPath("/home/u", "a.txt", false))
    }

    // ---------- ответ программы ----------

    @Test fun toolOutput() {
        val p = FilePick.parseToolOutput(0, "/home/u/копия 1.txt\n") as PickResult.Picked
        assertEquals(File("/home/u/копия 1.txt"), p.file)
        assertEquals(File("/a.txt"), (FilePick.parseToolOutput(0, "/a.txt\n/b.txt\n") as PickResult.Picked).file)
        assertTrue(FilePick.parseToolOutput(1, "") === PickResult.Cancelled)
        assertTrue(FilePick.parseToolOutput(1, "/a.txt") === PickResult.Cancelled)
        assertTrue(FilePick.parseToolOutput(2, "") is PickResult.Unavailable)
        assertTrue(FilePick.parseToolOutput(255, "/a.txt") is PickResult.Unavailable)
        assertTrue(FilePick.parseToolOutput(0, "") is PickResult.Unavailable)
        assertTrue(FilePick.parseToolOutput(0, "\n") is PickResult.Unavailable)
        assertTrue(FilePick.parseToolOutput(0, "relative.txt") is PickResult.Unavailable)
    }

    // ---------- путь вручную ----------

    private fun check(text: String, save: Boolean, files: Set<String> = emptySet(), dirs: Set<String> = emptySet()) =
        FilePick.checkManualPath(text, save, { it in files }, { it in dirs }, home)

    @Test fun manualPathErrors() {
        assertNotNull(check("", true)); assertNotNull(check("   ", false))
        assertNotNull(check("a.txt", true)); assertNotNull(check("docs/a.txt", false))
        assertNotNull(check("/home/u/", true))
        assertNotNull(check("/home/u/a.txt", false))                      // нет файла
        assertNotNull(check("/nope/a.txt", true, dirs = setOf("/home/u"))) // нет папки
    }

    @Test fun manualPathOk() {
        assertNull(check("~/x.txt", false, files = setOf("/home/u/x.txt")))
        assertNull(check("~/x.txt", true, dirs = setOf("/home/u")))
        assertNull(check("/tmp/x.txt", true, dirs = setOf("/tmp")))
        assertNull(check("/x.txt", true, dirs = setOf("/")))
        assertNull(check("/home/u/Загрузки/копия 1.txt", false, files = setOf("/home/u/Загрузки/копия 1.txt")))
    }

    @Test fun tildeExpands() {
        assertEquals("/home/u/x.txt", FilePick.expandPath("~/x.txt", home))
        assertEquals("/home/u", FilePick.expandPath("~", home))
        assertEquals("~other/x", FilePick.expandPath("~other/x", home))
        assertEquals("/a/b", FilePick.expandPath("  /a/b ", home))
    }

    @Test fun ensureTxt() {
        assertEquals("/home/u/копия.txt", FilePick.ensureTxt("/home/u/копия"))
        assertEquals("/home/u/копия.bak", FilePick.ensureTxt("/home/u/копия.bak"))
        assertEquals("phoenix-backup-1.txt", FilePick.ensureTxt("phoenix-backup-1.txt"))
        assertEquals("/home.d/x.txt", FilePick.ensureTxt("/home.d/x"))
    }

    // ---------- порядок способов ----------

    private class FakePortal(val result: PickResult) : PortalChooser {
        var calls = 0
        override suspend fun choose(save: Boolean, title: String, defaultName: String, startDir: String): PickResult { calls++; return result }
    }

    private fun picker(portal: PortalChooser, pathEnv: String, log: MutableList<String>, dir: File = Files.createTempDirectory("phx").toFile()): FilePicker {
        val s = DesktopSettings(File(dir, "s.properties"))
        return FilePicker(s, portal, { log += it }, { pathEnv }, { dir.path })
    }

    private fun fakeTool(dir: File, name: String, script: String): File {
        val f = File(dir, name); f.writeText("#!/bin/sh\n$script\n"); f.setExecutable(true); return f
    }

    @Test fun portalPickedStopsEverything() = runBlocking {
        val d = Files.createTempDirectory("phx").toFile(); val log = mutableListOf<String>()
        val portal = FakePortal(PickResult.Picked(File(d, "a.txt")))
        val r = picker(portal, "", log, d).pick(true, "T", "n.txt")
        assertTrue(r is PickResult.Picked)
        assertEquals(1, portal.calls)
        assertEquals(1, log.size); assertTrue(log[0], log[0].contains("портал: выбран"))
        assertFalse("путь в журнал не пишем", log[0].contains(d.path))
    }

    @Test fun cancelStopsAtPortalAndAtTool() = runBlocking {
        val d = Files.createTempDirectory("phx").toFile(); val log = mutableListOf<String>()
        fakeTool(d, "kdialog", "exit 0")   // не должен запуститься
        val r = picker(FakePortal(PickResult.Cancelled), d.path, log, d).pick(false, "T", "")
        assertTrue(r === PickResult.Cancelled)
        val log2 = mutableListOf<String>()
        fakeTool(d, "kdialog", "exit 1")
        val portal2 = FakePortal(PickResult.Unavailable("нет портала"))
        fakeTool(d, "zenity", "echo /должен/не/выбираться; exit 0")
        val r2 = picker(portal2, d.path, log2, d).pick(false, "T", "")
        assertTrue("отмена в kdialog — конец, zenity не зовём", r2 === PickResult.Cancelled)
        assertTrue(log2[0], log2[0].contains("портал недоступен (нет портала) → kdialog: отмена"))
        assertFalse(log2[0].contains("zenity"))
    }

    @Test fun fallsThroughToZenityThenManual() = runBlocking {
        val d = Files.createTempDirectory("phx").toFile(); val log = mutableListOf<String>()
        fakeTool(d, "zenity", "echo \"$d/ответ.txt\"; exit 0")
        val r = picker(FakePortal(PickResult.Unavailable("ServiceUnknown")), d.path, log, d).pick(false, "T", "")
        assertEquals(File(d, "ответ.txt"), (r as PickResult.Picked).file)
        assertTrue(log[0], log[0].contains("kdialog: нет в PATH → zenity: выбран"))
        val log2 = mutableListOf<String>()
        val r2 = picker(FakePortal(PickResult.Unavailable("x")), "", log2, d).pick(true, "T", "n.txt")
        assertTrue(r2 is PickResult.Unavailable)
        assertTrue(log2[0], log2[0].endsWith("ввод пути вручную"))
    }

    @Test fun toolFailureCodeFallsThrough() = runBlocking {
        val d = Files.createTempDirectory("phx").toFile(); val log = mutableListOf<String>()
        fakeTool(d, "kdialog", "exit 254")
        fakeTool(d, "zenity", "echo \"$d/z.txt\"; exit 0")
        val r = picker(FakePortal(PickResult.Unavailable("x")), d.path, log, d).pick(false, "T", "")
        assertTrue(r is PickResult.Picked)
        assertTrue(log[0], log[0].contains("kdialog недоступен (код выхода 254) → zenity: выбран"))
    }

    @Test fun lastDirIsRememberedAndUsed() = runBlocking {
        val d = Files.createTempDirectory("phx").toFile(); val sub = File(d, "Загрузки").also { it.mkdirs() }
        val log = mutableListOf<String>()
        val p = picker(FakePortal(PickResult.Picked(File(sub, "a.txt"))), "", log, d)
        assertEquals(d.path, p.startDir())
        p.pick(true, "T", "a.txt")
        assertEquals(sub.path, p.startDir())
        sub.deleteRecursively()
        assertEquals("папки уже нет — домашняя", d.path, p.startDir())
    }

    @Test fun findInPathWithoutWhich() {
        val d = Files.createTempDirectory("phx").toFile(); val e = Files.createTempDirectory("phx").toFile()
        fakeTool(e, "kdialog", "exit 0")
        File(d, "kdialog").writeText("не исполняемый")
        assertEquals(File(e, "kdialog"), FilePicker.findInPath("kdialog", "${d.path}::${e.path}"))
        assertNull(FilePicker.findInPath("zenity", "${d.path}:${e.path}"))
        assertNull(FilePicker.findInPath("kdialog", ""))
    }

    @Test fun settingsKeyIsNotInTheBackupFile() {
        assertTrue("lastBackupDir" in DesktopBackupSettings.PC_ONLY)
        val f = File(Files.createTempDirectory("phx").toFile(), "s.properties")
        val s = DesktopSettings(f); s.lastBackupDir = "/home/u/x"
        assertEquals("/home/u/x", DesktopSettings(f).lastBackupDir)
        assertFalse("lastBackupDir" in DesktopBackup.pcMap(s).keys)
    }
}
