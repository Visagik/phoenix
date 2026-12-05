package com.phoenix.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DesktopProxyTest {
    // ---------- поддельные kreadconfig6/kwriteconfig6 и gsettings ----------

    private class FakeKde(val file: MutableMap<String, String> = LinkedHashMap(), var failKey: String? = null) {
        val cmds = ArrayList<List<String>>()
        fun run(cmd: List<String>): CmdResult? {
            cmds += cmd
            return when (cmd[0]) {
                "kreadconfig6" -> {
                    assertEquals("Proxy Settings", cmd[cmd.indexOf("--group") + 1])
                    CmdResult(0, file[cmd[cmd.indexOf("--key") + 1]] ?: cmd[cmd.indexOf("--default") + 1])
                }
                "kwriteconfig6" -> {
                    val key = cmd[cmd.indexOf("--key") + 1]
                    if (key == failKey) return CmdResult(1, "ошибка")
                    if ("--delete" in cmd) file.remove(key) else file[key] = cmd.last()
                    CmdResult(0, "")
                }
                "dbus-send" -> CmdResult(0, "")
                else -> null
            }
        }
    }

    private class FakeGs(val values: MutableMap<String, String>) {
        val sets = ArrayList<String>()
        fun run(cmd: List<String>): CmdResult? {
            if (cmd[0] != "gsettings") return null
            return if (cmd[1] == "get") values["${cmd[2]} ${cmd[3]}"]?.let { CmdResult(0, it) } ?: CmdResult(1, "")
            else { values["${cmd[2]} ${cmd[3]}"] = cmd[4]; sets += "${cmd[2]} ${cmd[3]}"; CmdResult(0, "") }
        }
    }

    private fun gsInitial() = linkedMapOf(
        "org.gnome.system.proxy.socks host" to "''", "org.gnome.system.proxy.socks port" to "0",
        "org.gnome.system.proxy.http host" to "'corp.example'", "org.gnome.system.proxy.http port" to "3128",
        "org.gnome.system.proxy.https host" to "''", "org.gnome.system.proxy.https port" to "0",
        "org.gnome.system.proxy mode" to "'auto'",
    )

    private fun tmp() = java.nio.file.Files.createTempDirectory("phx-proxy").toFile()

    // ---------- среда ----------

    @Test fun envOfRecognizesDesktops() {
        assertEquals(ProxyEnv.KDE, ProxyPlan.envOf("KDE"))
        assertEquals(ProxyEnv.KDE, ProxyPlan.envOf("KDE:Plasma"))
        assertEquals(ProxyEnv.KDE, ProxyPlan.envOf("ubuntu:KDE"))
        assertEquals(ProxyEnv.GNOME, ProxyPlan.envOf("X-Cinnamon"))
        assertEquals(ProxyEnv.GNOME, ProxyPlan.envOf("GNOME:GNOME-Classic"))
        assertEquals(ProxyEnv.GNOME, ProxyPlan.envOf("ubuntu:GNOME"))
        assertEquals(ProxyEnv.GNOME, ProxyPlan.envOf("MATE"))
        assertEquals(ProxyEnv.UNSUPPORTED, ProxyPlan.envOf("XFCE"))
        assertEquals(ProxyEnv.UNSUPPORTED, ProxyPlan.envOf(""))
        assertEquals(ProxyEnv.UNSUPPORTED, ProxyPlan.envOf(null))
    }

    @Test fun describeNamesTheEnvironment() {
        assertEquals("KDE Plasma", ProxyPlan.describe(ProxyEnv.KDE, "KDE"))
        assertEquals("GNOME, Cinnamon, MATE", ProxyPlan.describe(ProxyEnv.GNOME, "X-Cinnamon"))
        assertEquals("не поддерживается: XFCE", ProxyPlan.describe(ProxyEnv.UNSUPPORTED, "XFCE"))
        assertEquals("не поддерживается: XDG_CURRENT_DESKTOP не задан", ProxyPlan.describe(ProxyEnv.UNSUPPORTED, null))
    }

    @Test fun envHintUsesPorts() {
        val h = ProxyPlan.envHint(1081, 8081)
        assertTrue(h.contains("ALL_PROXY=socks5h://127.0.0.1:1081"))
        assertTrue(h.contains("http_proxy=http://127.0.0.1:8081"))
        assertTrue(h.contains("https_proxy=http://127.0.0.1:8081"))
    }

    // ---------- план для KDE ----------

    @Test fun kdePlanWritesManualProxyWithSpaceBeforePortAndTypeLast() {
        val ops = ProxyPlan.kdeEnable(1080, 8080)
        assertEquals("http://127.0.0.1 8080", ops.first { it.key == "httpProxy" }.value)
        assertEquals("http://127.0.0.1 8080", ops.first { it.key == "httpsProxy" }.value)
        assertEquals("socks://127.0.0.1 1080", ops.first { it.key == "socksProxy" }.value)
        assertTrue(ops.first { it.key == "NoProxyFor" }.value!!.startsWith("localhost,127.0.0.1,::1,10.0.0.0/8"))
        assertEquals("false", ops.first { it.key == "ReversedException" }.value)
        assertEquals(KdeOp("ProxyType", "1"), ops.last())
    }

    @Test fun kdeCommandsAreBuiltForReadWriteAndDelete() {
        assertEquals(listOf("kreadconfig6", "--file", "kioslaverc", "--group", "Proxy Settings", "--key", "ProxyType", "--default", ProxyPlan.ABSENT), ProxyPlan.kdeReadCmd("ProxyType"))
        assertEquals(listOf("kwriteconfig6", "--file", "kioslaverc", "--group", "Proxy Settings", "--key", "httpProxy", "http://127.0.0.1 8080"), ProxyPlan.kdeWriteCmd(KdeOp("httpProxy", "http://127.0.0.1 8080")))
        assertEquals(listOf("kwriteconfig6", "--file", "kioslaverc", "--group", "Proxy Settings", "--key", "socksProxy", "--delete"), ProxyPlan.kdeWriteCmd(KdeOp("socksProxy", null)))
    }

    @Test fun kdeRestorePlanKeepsAbsentKeysAbsentAndTypeLast() {
        val snap = ProxyPlan.kdeSnapshot(mapOf("httpProxy" to "", "httpsProxy" to ProxyPlan.ABSENT, "socksProxy" to "socks://a 1", "NoProxyFor" to "x", "ReversedException" to ProxyPlan.ABSENT, "ProxyType" to ProxyPlan.ABSENT))
        assertEquals("", snap["httpProxy"])
        assertNull(snap["httpsProxy"])
        assertTrue(snap.containsKey("httpsProxy"))
        val ops = ProxyPlan.kdeRestore(snap)
        assertEquals(KdeOp("ProxyType", null), ops.last())
        assertEquals(KdeOp("httpProxy", ""), ops.first { it.key == "httpProxy" })
        assertEquals(KdeOp("httpsProxy", null), ops.first { it.key == "httpsProxy" })
        assertEquals(listOf(KdeOp("ProxyType", "0")), ProxyPlan.kdeRestore(null))
    }

    // ---------- реализации с поддельными командами ----------

    @Test fun kdeBackendRestoresExactlyIncludingMissingKeysAndEmptyValues() {
        val fake = FakeKde(linkedMapOf("ProxyType" to "2", "httpProxy" to "", "NoProxyFor" to "corp.example"))
        val b = SystemProxyKde(fake::run)
        assertTrue(b.available())
        val before = LinkedHashMap(fake.file)
        val snap = b.snapshot()
        assertNotNull(snap)
        assertNull(snap!!["socksProxy"])
        assertTrue(b.enable(1080, 8080))
        assertEquals("1", fake.file["ProxyType"])
        assertEquals("socks://127.0.0.1 1080", fake.file["socksProxy"])
        assertTrue(fake.cmds.any { it[0] == "dbus-send" && "org.kde.KIO.Scheduler.reparseSlaveConfiguration" in it && it.last() == "string:" })
        assertTrue(b.restore(snap))
        assertEquals(before, fake.file)
    }

    @Test fun kdeWriteOrderPutsProxyTypeLast() {
        val fake = FakeKde()
        SystemProxyKde(fake::run).enable(1080, 8080)
        val writes = fake.cmds.filter { it[0] == "kwriteconfig6" }.map { it[it.indexOf("--key") + 1] }
        assertEquals("ProxyType", writes.last())
        assertEquals("dbus-send", fake.cmds.last()[0])
    }

    @Test fun gnomeBackendKeepsOldBehaviourAndRestoresPreviousValues() {
        val fake = FakeGs(gsInitial())
        val b = SystemProxyGnome(fake::run)
        assertTrue(b.available())
        val before = LinkedHashMap(fake.values)
        val snap = b.snapshot()!!
        assertEquals("'auto'", snap["org.gnome.system.proxy mode"])
        assertTrue(b.enable(1080, 8080))
        assertEquals("'manual'", fake.values["org.gnome.system.proxy mode"])
        assertEquals("1080", fake.values["org.gnome.system.proxy.socks port"])
        assertEquals("'127.0.0.1'", fake.values["org.gnome.system.proxy.https host"])
        assertEquals("org.gnome.system.proxy mode", fake.sets.last())
        fake.sets.clear()
        assertTrue(b.restore(snap))
        assertEquals(before, fake.values)
        assertEquals("org.gnome.system.proxy mode", fake.sets.last())
    }

    @Test fun gnomeRestoreWithoutSnapshotJustTurnsProxyOff() {
        val fake = FakeGs(gsInitial())
        SystemProxyGnome(fake::run).enable(1080, 8080)
        assertTrue(SystemProxyGnome(fake::run).restore(null))
        assertEquals("'none'", fake.values["org.gnome.system.proxy mode"])
    }

    @Test fun backendsAreUnavailableWithoutTools() {
        assertFalse(SystemProxyKde { null }.available())
        assertFalse(SystemProxyGnome { null }.available())
        assertNull(SystemProxyKde { null }.snapshot())
        assertNull(SystemProxyGnome { null }.snapshot())
    }

    // ---------- файл отката ----------

    @Test fun backupFileRoundTrips() {
        val m = linkedMapOf<String, String?>("httpProxy" to "", "socksProxy" to null, "NoProxyFor" to "a=b c,d", "ProxyType" to "1")
        val text = ProxyPlan.encodeBackup(ProxyEnv.KDE, m)!!
        val (env, back) = ProxyPlan.decodeBackup(text)!!
        assertEquals(ProxyEnv.KDE, env)
        assertEquals(m, back)
        assertTrue(back.containsKey("socksProxy"))
        assertNull(back["socksProxy"])
    }

    @Test fun backupFileRejectsGarbageAndMultilineValues() {
        assertNull(ProxyPlan.decodeBackup(""))
        assertNull(ProxyPlan.decodeBackup("phoenix-proxy-before 1\nenv=MARS\n"))
        assertNull(ProxyPlan.decodeBackup("phoenix-proxy-before 1\nenv=KDE\nkey-without-tab\n"))
        assertNull(ProxyPlan.encodeBackup(ProxyEnv.KDE, mapOf("httpProxy" to "a\nb")))
    }

    // ---------- контроллер: откат и аварийное завершение ----------

    @Test fun controllerEnableThenRestoreGivesBackExactValuesAndRemovesFile() {
        val d = tmp()
        try {
            val fake = FakeKde(linkedMapOf("ProxyType" to "0", "httpProxy" to "old"))
            val state = File(d, "proxy-before.txt")
            val c = ProxyController(ProxyEnv.KDE, SystemProxyKde(fake::run), state)
            val before = LinkedHashMap(fake.file)
            assertTrue(c.enable(1080, 8080))
            assertTrue(state.isFile)
            assertEquals("1", fake.file["ProxyType"])
            assertTrue(c.restore())
            assertEquals(before, fake.file)
            assertFalse(state.exists())
        } finally { d.deleteRecursively() }
    }

    @Test fun crashLeftoverIsRestoredOnNextStartForKde() {
        val d = tmp()
        try {
            val fake = FakeKde(linkedMapOf("ProxyType" to "0"))
            val state = File(d, "proxy-before.txt")
            val before = LinkedHashMap(fake.file)
            val first = ProxyController(ProxyEnv.KDE, SystemProxyKde(fake::run), state)
            assertTrue(first.enable(1080, 8080))
            // процесс убит: restore() не вызывался; новый запуск
            val second = ProxyController(ProxyEnv.KDE, SystemProxyKde(fake::run), state)
            val msg = second.recoverLeftover()
            assertNotNull(msg)
            assertTrue(msg!!.startsWith("PROXY:"))
            assertEquals(before, fake.file)
            assertFalse(state.exists())
            assertNull(second.recoverLeftover())
        } finally { d.deleteRecursively() }
    }

    @Test fun crashLeftoverIsRestoredOnNextStartForGnome() {
        val d = tmp()
        try {
            val fake = FakeGs(gsInitial())
            val state = File(d, "proxy-before.txt")
            val before = LinkedHashMap(fake.values)
            assertTrue(ProxyController(ProxyEnv.GNOME, SystemProxyGnome(fake::run), state).enable(1080, 8080))
            assertNotNull(ProxyController(ProxyEnv.GNOME, SystemProxyGnome(fake::run), state).recoverLeftover())
            assertEquals(before, fake.values)
            assertFalse(state.exists())
        } finally { d.deleteRecursively() }
    }

    @Test fun leftoverFromOtherEnvironmentOrGarbageIsDroppedWithoutTouchingSettings() {
        val d = tmp()
        try {
            val fake = FakeKde(linkedMapOf("ProxyType" to "1", "httpProxy" to "mine"))
            val state = File(d, "proxy-before.txt")
            state.writeText(ProxyPlan.encodeBackup(ProxyEnv.GNOME, mapOf("org.gnome.system.proxy mode" to "'none'"))!!)
            val c = ProxyController(ProxyEnv.KDE, SystemProxyKde(fake::run), state)
            assertNotNull(c.recoverLeftover())
            assertFalse(state.exists())
            state.writeText("мусор")
            assertNotNull(c.recoverLeftover())
            assertFalse(state.exists())
            assertEquals(linkedMapOf("ProxyType" to "1", "httpProxy" to "mine"), fake.file)
        } finally { d.deleteRecursively() }
    }

    @Test fun failedEnableRollsBackPartialChanges() {
        val d = tmp()
        try {
            val fake = FakeKde(linkedMapOf("ProxyType" to "0", "httpProxy" to "old"), failKey = "socksProxy")
            val state = File(d, "proxy-before.txt")
            val before = LinkedHashMap(fake.file)
            val c = ProxyController(ProxyEnv.KDE, SystemProxyKde(fake::run), state)
            assertFalse(c.enable(1080, 8080))
            fake.failKey = null
            assertEquals(before.filterKeys { it != "socksProxy" }, fake.file.filterKeys { it != "socksProxy" })
            assertEquals("0", fake.file["ProxyType"])
            assertFalse(state.exists())
        } finally { d.deleteRecursively() }
    }

    @Test fun unsupportedEnvironmentDoesNothing() {
        val d = tmp()
        try {
            val state = File(d, "proxy-before.txt")
            val c = ProxyController(ProxyEnv.UNSUPPORTED, null, state)
            assertFalse(c.available)
            assertFalse(c.enable(1080, 8080))
            assertFalse(c.restore())
            assertNull(c.recoverLeftover())
            assertFalse(state.exists())
        } finally { d.deleteRecursively() }
    }
}
