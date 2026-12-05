package com.phoenix.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions

class DesktopSingleInstanceTest {
    private fun tmp() = Files.createTempDirectory("phx").toFile()

    // ---------- разбор команд и решение второго запуска ----------

    @Test fun commandsParse() {
        assertEquals(IpcCommand.SHOW, IpcCommand.parse("show"))
        assertEquals(IpcCommand.QUIT, IpcCommand.parse(" QUIT \n"))
        assertEquals(IpcCommand.COLLECT, IpcCommand.parse("collect"))
        assertNull(IpcCommand.parse("reboot"))
        assertNull(IpcCommand.parse(""))
        assertNull(IpcCommand.parse(null))
    }

    @Test fun argsPickModeAndCommand() {
        assertEquals(StartMode.WINDOW, IpcPlan.modeOf(arrayOf()))
        assertEquals(IpcCommand.SHOW, IpcPlan.commandFor(arrayOf()))
        assertNull(IpcPlan.commandFor(arrayOf("--minimized")))
        assertEquals(StartMode.COLLECT, IpcPlan.modeOf(arrayOf("--collect")))
        assertEquals(IpcCommand.COLLECT, IpcPlan.commandFor(arrayOf("--collect")))
        assertEquals(StartMode.QUIT, IpcPlan.modeOf(arrayOf("--quit")))
        assertEquals(IpcCommand.QUIT, IpcPlan.commandFor(arrayOf("--quit")))
    }

    @Test fun secondStartDecisions() {
        // замок свободен
        assertEquals(StartAction.RUN, IpcPlan.decide(StartMode.WINDOW, false, IpcCommand.SHOW, false))
        assertEquals(StartAction.RUN, IpcPlan.decide(StartMode.COLLECT, false, IpcCommand.COLLECT, false))
        assertEquals(StartAction.NOT_RUNNING, IpcPlan.decide(StartMode.QUIT, false, IpcCommand.QUIT, false))
        // замок занят, сокет отвечает
        assertEquals(StartAction.FORWARDED, IpcPlan.decide(StartMode.WINDOW, true, IpcCommand.SHOW, true))
        assertEquals(StartAction.FORWARDED, IpcPlan.decide(StartMode.COLLECT, true, IpcCommand.COLLECT, true))
        assertEquals(StartAction.FORWARDED, IpcPlan.decide(StartMode.QUIT, true, IpcCommand.QUIT, true))
        // замок занят, сокет молчит
        assertEquals(StartAction.NO_ANSWER, IpcPlan.decide(StartMode.WINDOW, true, IpcCommand.SHOW, false))
        assertEquals(1, StartAction.NO_ANSWER.exitCode)
        // второй запуск из автозапуска (--minimized): передавать нечего
        assertEquals(StartAction.ALREADY_RUNNING, IpcPlan.decide(StartMode.WINDOW, true, null, false))
        for (a in listOf(StartAction.FORWARDED, StartAction.ALREADY_RUNNING, StartAction.NOT_RUNNING, StartAction.RUN)) assertEquals(0, a.exitCode)
        assertNull(IpcPlan.message(StartAction.RUN, StartMode.WINDOW))
        assertTrue(IpcPlan.message(StartAction.NO_ANSWER, StartMode.WINDOW)!!.contains("не отвечает"))
        assertTrue(IpcPlan.message(StartAction.NOT_RUNNING, StartMode.QUIT)!!.contains("не запущен"))
    }

    @Test fun handlerLogsEveryCommandAndAnswers() {
        val log = ArrayList<String>(); val calls = ArrayList<String>()
        var busy = false
        val h = IpcHandler({ log += it }, { calls += "show" }, { calls += "quit" }, { calls += "collect"; !busy })
        assertEquals("ok", h.handle(IpcCommand.SHOW))
        assertEquals("ok", h.handle(IpcCommand.COLLECT))
        busy = true
        assertEquals("busy", h.handle(IpcCommand.COLLECT))
        assertEquals("ok", h.handle(IpcCommand.QUIT))
        assertEquals(listOf("show", "collect", "collect", "quit"), calls)
        assertEquals(4, log.size)
        assertTrue(log.all { it.startsWith("IPC: ") })
    }

    // ---------- выход ----------

    @Test fun exitStepsRunInOrderOnlyOnce() {
        val order = ArrayList<String>(); val log = ArrayList<String>()
        val seq = ExitSequence(listOf("a" to { order += "a" }, "b" to { order += "b" }, "c" to { order += "c" }), { log += it })
        assertTrue(seq.run())
        assertFalse(seq.run())
        assertFalse(seq.run())
        assertEquals(listOf("a", "b", "c"), order)
        assertTrue(log.isEmpty())
    }

    @Test fun failingExitStepDoesNotStopTheRest() {
        val order = ArrayList<String>(); val log = ArrayList<String>()
        val seq = ExitSequence(listOf("a" to { order += "a" }, "bad" to { throw IllegalStateException("боль") }, "c" to { order += "c" }), { log += it })
        assertTrue(seq.run())
        assertEquals(listOf("a", "c"), order)
        assertEquals(1, log.size)
        assertTrue(log[0].contains("bad") && log[0].contains("боль"))
    }

    @Test fun secondCallerWaitsForFirstToFinish() {
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        val seq = ExitSequence(listOf("slow" to { Thread.sleep(300); order += "done" }))
        val first = Thread { seq.run() }
        first.start()
        Thread.sleep(80)
        val second = seq.run()
        order += "second-returned"
        first.join()
        assertFalse(second)
        assertEquals(listOf("done", "second-returned"), order.toList())
    }

    @Test fun closeButtonDecisions() {
        assertEquals(CloseDecision.QUIT, CloseRules.decide(CloseAction.ASK, false))
        assertEquals(CloseDecision.QUIT, CloseRules.decide(CloseAction.TRAY, false))
        assertEquals(CloseDecision.ASK_USER, CloseRules.decide(CloseAction.ASK, true))
        assertEquals(CloseDecision.HIDE, CloseRules.decide(CloseAction.TRAY, true))
        assertEquals(CloseDecision.QUIT, CloseRules.decide(CloseAction.QUIT, true))
        assertEquals(CloseAction.ASK, CloseAction.parse(null))
        assertEquals(CloseAction.ASK, CloseAction.parse("мусор"))
        assertEquals(CloseAction.TRAY, CloseAction.parse("tray"))
        assertEquals(CloseAction.QUIT, CloseAction.parse(" QUIT "))
    }

    // ---------- сироты ----------

    @Test fun pidFileRoundTripAndGarbage() {
        val text = OrphanPlan.format(10, 20, "/home/u/.local/share/phoenix/xray/xray")
        val r = OrphanPlan.parse("xray-1.pid", text)!!
        assertEquals(PidRecord("xray-1.pid", 10, 20, "/home/u/.local/share/phoenix/xray/xray"), r)
        assertNull(OrphanPlan.parse("x.pid", ""))
        assertNull(OrphanPlan.parse("x.pid", "owner=1\nxray=2\n"))
        assertNull(OrphanPlan.parse("x.pid", "owner=a\nxray=2\nexe=/x\n"))
    }

    @Test fun orphanSelectionNeverTouchesForeignProcesses() {
        val exe = "/usr/bin/xray"
        val recs = listOf(
            PidRecord("own.pid", 100, 1, exe),       // наш процесс запустил это ядро
            PidRecord("collect.pid", 200, 2, exe),   // хозяин жив (параллельный --collect)
            PidRecord("gone.pid", 300, 3, exe),      // ядра уже нет
            PidRecord("foreign.pid", 300, 4, exe),   // под этим pid теперь другая программа
            PidRecord("kill.pid", 300, 5, exe),      // наше ядро без хозяина
            PidRecord("deleted.pid", 300, 6, exe),   // файл ядра заменили, процесс старый
        )
        val exes = mapOf(1L to exe, 2L to exe, 4L to "/usr/bin/firefox", 5L to exe, 6L to "$exe (deleted)")
        val v = OrphanPlan.select(recs, 100, ownerAlive = { it == 200L }, exeOf = { exes[it] }).associate { it.record.file to it.action }
        assertEquals(OrphanAction.OWN, v["own.pid"])
        assertEquals(OrphanAction.OWNER_ALIVE, v["collect.pid"])
        assertEquals(OrphanAction.GONE, v["gone.pid"])
        assertEquals(OrphanAction.FOREIGN, v["foreign.pid"])
        assertEquals(OrphanAction.KILL, v["kill.pid"])
        assertEquals(OrphanAction.KILL, v["deleted.pid"])
    }

    private fun deadPid(): Long { val p = ProcessBuilder("true").start(); p.waitFor(); return p.pid() }

    @Test fun sweepStopsOurOrphanAndLeavesForeignAlone() {
        val d = tmp()
        val ours = ProcessBuilder("sleep", "60").start()
        val foreign = ProcessBuilder("sleep", "60").start()
        try {
            val exe = Files.readSymbolicLink(java.nio.file.Path.of("/proc/${ours.pid()}/exe")).toString()
            File(d, "xray-1.pid").writeText(OrphanPlan.format(deadPid(), ours.pid(), exe))
            File(d, "xray-1.json").writeText("{}")
            File(d, "xray-2.pid").writeText(OrphanPlan.format(deadPid(), foreign.pid(), "/definitely/not/sleep"))
            File(d, "xray-2.json").writeText("{}")
            File(d, "xray-3.pid").writeText("мусор")
            val log = ArrayList<String>()
            assertEquals(1, Orphans.sweep(d, selfPid = ProcessHandle.current().pid(), waitMs = 1500) { log += it })
            ours.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)
            assertFalse("наше ядро должно быть остановлено", ours.isAlive)
            assertTrue("чужой процесс не тронут", foreign.isAlive)
            assertEquals(listOf("CORE: остановил ядро от прошлого запуска (pid ${ours.pid()})"), log)
            assertTrue(d.listFiles()!!.isEmpty())
        } finally {
            ours.destroyForcibly(); foreign.destroyForcibly(); d.deleteRecursively()
        }
    }

    @Test fun sweepKeepsFilesOfLiveOwner() {
        val d = tmp()
        val proc = ProcessBuilder("sleep", "60").start()
        try {
            val exe = Files.readSymbolicLink(java.nio.file.Path.of("/proc/${proc.pid()}/exe")).toString()
            // хозяин — другой живой процесс (как параллельный --collect)
            val owner = ProcessBuilder("sleep", "60").start()
            try {
                File(d, "xray-9.pid").writeText(OrphanPlan.format(owner.pid(), proc.pid(), exe))
                assertEquals(0, Orphans.sweep(d, selfPid = ProcessHandle.current().pid()) { })
                assertTrue(proc.isAlive)
                assertTrue(File(d, "xray-9.pid").exists())
            } finally { owner.destroyForcibly() }
        } finally { proc.destroyForcibly(); d.deleteRecursively() }
    }

    @Test fun xrayProcWritesPidFileWhileRunningAndRemovesItAfterStop() {
        val dir = Paths.runDir
        val before = (dir.listFiles()?.map { it.name } ?: emptyList()).toSet()
        val bin = File(Files.createTempDirectory("phx-bin").toFile(), "xray")
        bin.writeText("#!/bin/sh\nexec sleep 30\n")
        bin.setExecutable(true)
        val t = Thread { XrayProc(bin, "{}").start(1, 1_200) }
        t.start()
        var rec: PidRecord? = null
        val end = System.currentTimeMillis() + 1_000
        while (rec == null && System.currentTimeMillis() < end) {
            dir.listFiles { f -> f.name.endsWith(".pid") && f.name !in before }?.firstOrNull()?.let { f -> rec = OrphanPlan.parse(f.name, f.readText()) }
            if (rec == null) Thread.sleep(30)
        }
        t.join()
        try {
            assertNotNull(rec)
            assertEquals(ProcessHandle.current().pid(), rec!!.ownerPid)
            assertEquals(bin.canonicalPath, rec!!.exe)
            val after = (dir.listFiles()?.map { it.name } ?: emptyList()).toSet()
            assertEquals("после остановки pid-файла быть не должно", emptySet<String>(), after - before)
        } finally { bin.parentFile.deleteRecursively() }
    }

    // ---------- настоящий unix-сокет ----------

    @Test fun realSocketShowAndQuitReachTheFirstInstance() {
        val d = tmp()
        val seen = java.util.Collections.synchronizedList(ArrayList<IpcCommand>())
        val first = SingleInstance.acquire(d) { c -> seen += c; "ok" }
        try {
            assertNotNull(first)
            assertNull(first!!.ipcError)
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(SingleInstance.sockFile(d).toPath())))
            assertTrue(SingleInstance.isRunning(d))
            assertNull(SingleInstance.acquire(d) { "ok" })
            assertEquals(SendResult.Answered("ok"), SingleInstance.send(IpcCommand.SHOW, d, 2_000))
            assertEquals(SendResult.Answered("ok"), SingleInstance.send(IpcCommand.QUIT, d, 2_000))
            assertEquals(listOf(IpcCommand.SHOW, IpcCommand.QUIT), seen.toList())
        } finally { first?.release() }
        assertFalse(SingleInstance.sockFile(d).exists())
        assertFalse(SingleInstance.isRunning(d))
        assertEquals(SendResult.NotRunning, SingleInstance.send(IpcCommand.SHOW, d, 300))
        // после выхода замок снова берётся
        val again = SingleInstance.acquire(d) { "ok" }
        assertNotNull(again)
        again!!.release()
        d.deleteRecursively()
    }

    @Test fun lockHeldButSocketSilentGivesNoAnswer() {
        val d = tmp()
        val ch = FileChannel.open(SingleInstance.lockFile(d).toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        val lock = ch.tryLock()
        try {
            assertNotNull(lock)
            assertTrue(SingleInstance.isRunning(d))
            assertEquals(SendResult.NoAnswer, SingleInstance.send(IpcCommand.SHOW, d, 400))
        } finally { lock?.release(); ch.close(); d.deleteRecursively() }
    }

    @Test fun staleSocketFileFromDeadProcessIsReplaced() {
        val d = tmp()
        SingleInstance.sockFile(d).writeText("остаток прошлого запуска")
        val first = SingleInstance.acquire(d) { "ok" }
        try {
            assertNotNull(first)
            assertNull(first!!.ipcError)
            assertEquals(SendResult.Answered("ok"), SingleInstance.send(IpcCommand.SHOW, d, 1_000))
        } finally { first?.release(); d.deleteRecursively() }
    }
}
