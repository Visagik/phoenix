package com.phoenix.desktop

import android.content.Context
import com.phoenix.app.AutoBackupPolicy
import com.phoenix.app.Backup
import com.phoenix.app.BackupFormatException
import com.phoenix.app.Mode
import com.phoenix.app.SettingsKeys
import com.phoenix.app.Storage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDateTime

class DesktopBackupTest {
    private fun rejects(f: () -> Unit): Boolean = try { f(); false } catch (_: BackupFormatException) { true }

    private fun tmp(): File = Files.createTempDirectory("phoenix-backup-test").toFile()

    private fun settings(dir: File) = DesktopSettings(File(dir, "desktop.properties"))

    private fun put(root: File, mode: Mode, name: String, text: String) {
        val d = mode.dir(root)
        File(d, name).writeText(text)
    }

    private fun read(root: File, mode: Mode, name: String): String? = File(mode.dir(root), name).takeIf { it.exists() }?.readText()

    /** Набор настроек, какой кладёт в копию телефон: все переносимые ключи с допустимыми значениями своего типа. */
    private fun phoneSettings(): LinkedHashMap<String, String> {
        val m = LinkedHashMap<String, String>()
        var i = 0
        for ((k, t) in SettingsKeys.portable(Mode.entries.map { it.name })) {
            i++
            m[k] = when (t) {
                'b' -> if (i % 2 == 0) "true" else "false"
                'i' -> (5 + i).toString()
                'f' -> "1.5"
                else -> when {
                    k.endsWith("global_policy") -> "STRICT"
                    k.endsWith("ipv6_mode") -> "BLOCK"
                    k == "schedule_kind" -> "DAILY"
                    k == "dns_provider" -> "CLOUDFLARE"
                    k == "language" -> "en"
                    k == "geo_rules_url" -> "https://example.org/rules"
                    else -> "значение-$k"
                }
            }
        }
        return m
    }

    @Test fun exportThenImportOnCleanDirGivesSameData() {
        val a = tmp(); val b = tmp()
        val sa = settings(a)
        sa.intervalHours = 12; sa.lang = "ru"; sa.autoFailover = false; sa.checkServices = false; sa.autoBackup = false
        put(a, Mode.BLACKLIST, "my_sources.txt", "https://example.org/a.txt\nhttps://example.org/b.txt\n")
        put(a, Mode.BLACKLIST, "check_services.txt", "telegram\nyoutube\n")
        put(a, Mode.WHITELIST, "bypass_sites.txt", "example.org\n")
        put(a, Mode.WHITELIST, "list_url.txt", "https://example.org/list.txt\n")
        val text = DesktopBackup.export(a, sa, File(a, "store.txt"), "2026-12-03T00:00:00Z")
        val sb = settings(b)
        val report = DesktopBackup.import(b, text, sb, File(b, "store.txt"))
        assertEquals("https://example.org/a.txt\nhttps://example.org/b.txt\n", read(b, Mode.BLACKLIST, "my_sources.txt"))
        assertEquals("telegram\nyoutube\n", read(b, Mode.BLACKLIST, "check_services.txt"))
        assertEquals("example.org\n", read(b, Mode.WHITELIST, "bypass_sites.txt"))
        assertEquals("https://example.org/list.txt\n", read(b, Mode.WHITELIST, "list_url.txt"))
        assertEquals(12, sb.intervalHours); assertEquals("ru", sb.lang)
        assertFalse(sb.autoFailover); assertFalse(sb.checkServices); assertFalse(sb.autoBackup)
        assertTrue(report.notes.isNotEmpty())
        // второй экспорт с чистого каталога — тот же текст, кроме отметки времени
        val again = DesktopBackup.export(b, sb, File(b, "store.txt"), "2026-12-03T00:00:00Z")
        assertEquals(text, again)
    }

    @Test fun fileMadeByPhoneCodeOpensAndPhoneOnlySurvivesPc() {
        val phoneRoot = tmp(); val pc = tmp()
        put(phoneRoot, Mode.BLACKLIST, "my_sources.txt", "https://example.org/phone.txt\n")
        put(phoneRoot, Mode.WHITELIST, "bypass_apps.txt", "com.example.app\n")
        val ps = phoneSettings()
        val lists = mapOf("pool_prefer" to listOf("DE", "NL"), "only_apps" to listOf("com.example.one"))
        val text = Backup.export(phoneRoot, ps, "2026-12-03T00:00:00Z", lists = lists) // именно телефонный путь
        val s = settings(pc)
        val store = File(pc, "store.txt")
        val report = DesktopBackup.import(pc, text, s, store)
        assertEquals("https://example.org/phone.txt\n", read(pc, Mode.BLACKLIST, "my_sources.txt"))
        assertEquals("com.example.app\n", read(pc, Mode.WHITELIST, "bypass_apps.txt"))
        assertEquals(ps["auto_reconnect"] == "true", s.autoFailover)
        assertEquals(ps["auto_service_check"] == "true", s.checkServices)
        assertEquals("en", s.lang)
        assertEquals(0, report.notes.count { it.contains("Отброшено") })
        // обратно на телефон: каждый ключ «только телефон» вернулся с тем же значением, списки тоже
        val back = DesktopBackup.export(pc, s, store, "2026-12-03T00:00:00Z")
        val sections = com.phoenix.app.BackupCodec.decode(back)
        val got = sections["settings"]!!.associate { it.substringBefore('=') to it.substringAfter('=') }
        for ((k, v) in ps) assertEquals("ключ $k", v, got[k])
        assertEquals(listOf("DE", "NL"), sections["lists:pool_prefer"])
        assertEquals(listOf("com.example.one"), sections["lists:only_apps"])
        // и телефонный разбор принимает результат
        val phoneAgain = tmp()
        val r2 = Backup.import(phoneAgain, back)
        assertEquals(ps, r2.settings)
        assertEquals("https://example.org/phone.txt\n", read(phoneAgain, Mode.BLACKLIST, "my_sources.txt"))
    }

    @Test fun phoneOnlyKeepsOldKeysWhenNewFileLacksThem() {
        val pc = tmp(); val s = settings(pc); val store = File(pc, "store.txt")
        val first = Backup.export(tmp(), linkedMapOf("theme" to "2", "quiet_from" to "23"), "x")
        DesktopBackup.import(pc, first, s, store)
        val second = Backup.export(tmp(), linkedMapOf("theme" to "1"), "x")
        DesktopBackup.import(pc, second, s, store)
        val got = com.phoenix.app.BackupCodec.decode(DesktopBackup.export(pc, s, store, "x"))["settings"]!!
        assertTrue(got.contains("theme=1")); assertTrue(got.contains("quiet_from=23"))
    }

    @Test fun pcOnlyKeysNeverReachTheFile() {
        val a = tmp(); val s = settings(a)
        s.socksPort = 12345; s.httpPort = 12346; s.systemProxy = false; s.autoConnect = true; s.parallel = 9
        s.bypass = listOf("example.org"); s.startMinimized = true; s.lastRunMs = 99L; s.mode = Mode.WHITELIST
        val text = DesktopBackup.export(a, s, File(a, "store.txt"), "x")
        val settingsLines = com.phoenix.app.BackupCodec.decode(text)["settings"]!!
        val allowed = DesktopBackupSettings.allPhoneKeys()
        for (l in settingsLines) assertTrue("лишний ключ в файле: $l", l.substringBefore('=') in allowed)
        for (pcKey in DesktopBackupSettings.PC_ONLY.keys) assertFalse("ключ ПК $pcKey попал в файл", text.contains("$pcKey="))
        assertFalse(text.contains("12345")); assertFalse(text.contains("example.org"))
    }

    @Test fun everyPhoneKeyHasADecisionAndTablesHaveNoStaleKeys() {
        val all = DesktopBackupSettings.allPhoneKeys()
        for (k in all) assertTrue("нет решения для ключа телефона $k", DesktopBackupSettings.classify(k) != DesktopBackupSettings.Kind.UNKNOWN)
        for (s in DesktopBackupSettings.SHARED) assertTrue("общий ключ ${s.phone} не существует у телефона", s.phone in all)
        for (k in DesktopBackupSettings.PHONE_ONLY.keys) assertTrue("в таблице «только телефон» устаревший ключ $k", k in all)
        for (k in SettingsKeys.NOT_IN_BACKUP.keys) assertEquals(DesktopBackupSettings.Kind.NOT_IN_BACKUP, DesktopBackupSettings.classify(k))
        assertEquals(SettingsKeys.LISTS, DesktopBackupSettings.PHONE_ONLY_LISTS)
        // общие и «только телефон» не пересекаются
        for (s in DesktopBackupSettings.SHARED) assertFalse(s.phone in DesktopBackupSettings.PHONE_ONLY)
    }

    @Test fun everyDesktopSettingIsSharedOrPcOnly() {
        val d = tmp(); val f = File(d, "desktop.properties"); val s = DesktopSettings(f)
        s.mode = Mode.WHITELIST; s.intervalHours = 3; s.lastRunMs = 1; s.socksPort = 11111; s.httpPort = 11112; s.systemProxy = false
        s.autoFailover = false; s.autoConnect = true; s.checkServices = false; s.parallel = 3; s.bypass = listOf("a"); s.lang = "en"
        s.startMinimized = true; s.autoBackup = false; s.lastAutoBackupMs = 5
        val keys = java.util.Properties().also { p -> f.inputStream().use { p.load(it) } }.stringPropertyNames()
        val known = DesktopBackupSettings.SHARED.map { it.pc }.toSet() + DesktopBackupSettings.PC_ONLY.keys
        assertEquals("настройка ПК без решения", emptySet<String>(), keys - known)
        for (k in DesktopBackupSettings.SHARED.map { it.pc }) assertTrue(k in DesktopBackup.pcMap(s).keys)
    }

    @Test fun exportedKeysAreValidForThePhoneParser() {
        val a = tmp(); val s = settings(a); s.intervalHours = 6; s.lang = "uk"
        val m = DesktopBackupSettings.export(DesktopBackup.pcMap(s), DesktopBackupSettings.PhoneOnly())
        val types = SettingsKeys.portable(Mode.entries.map { it.name })
        for ((k, v) in m) {
            val t = types[k]
            assertTrue("ключ $k телефон не примет", t != null)
            when (t) {
                'b' -> assertTrue("$k=$v", v.toBooleanStrictOrNull() != null)
                'i' -> assertTrue("$k=$v", v.toIntOrNull() != null)
                'f' -> assertTrue("$k=$v", v.toFloatOrNull() != null)
            }
        }
        assertEquals("6", m["interval_hours"]); assertEquals("uk", m["language"])
    }

    @Test fun intervalAndLanguageRules() {
        val pc = tmp(); val s = settings(pc); val store = File(pc, "store.txt")
        s.intervalHours = 6
        // у телефона «каждый день»: интервал ПК не трогаем
        DesktopBackup.import(pc, Backup.export(tmp(), linkedMapOf("schedule_kind" to "DAILY", "interval_hours" to "24"), "x"), s, store)
        assertEquals(6, s.intervalHours)
        // «интервал» принимается; 100 ч → ближайшее из выбора ПК (24), а в файл при неизменённом значении возвращается исходное 100
        DesktopBackup.import(pc, Backup.export(tmp(), linkedMapOf("schedule_kind" to "INTERVAL", "interval_hours" to "100"), "x"), s, store)
        assertEquals(24, s.intervalHours)
        var got = com.phoenix.app.BackupCodec.decode(DesktopBackup.export(pc, s, store, "x"))["settings"]!!
        assertTrue(got.contains("interval_hours=100"))
        s.intervalHours = 6
        got = com.phoenix.app.BackupCodec.decode(DesktopBackup.export(pc, s, store, "x"))["settings"]!!
        assertTrue(got.contains("interval_hours=6")); assertFalse(got.contains("interval_hours=100"))
        s.intervalHours = 0 // выключено — телефону не пишем
        got = com.phoenix.app.BackupCodec.decode(DesktopBackup.export(pc, s, store, "x"))["settings"]!!
        assertTrue(got.none { it.startsWith("interval_hours=") })
        // неверные значения не принимаются
        s.lang = "ru"; s.autoFailover = true
        DesktopBackup.import(pc, Backup.export(tmp(), linkedMapOf("language" to "klingon", "auto_reconnect" to "да", "interval_hours" to "0"), "x"), s, store)
        assertEquals("ru", s.lang); assertTrue(s.autoFailover); assertEquals(6, s.intervalHours.takeIf { it > 0 } ?: 6)
    }

    @Test fun notInBackupKeysAreDroppedAndGarbageKeysRejected() {
        val pc = tmp(); val s = settings(pc); val store = File(pc, "store.txt")
        val text = Backup.export(tmp(), linkedMapOf("xray_key_b64" to "секрет", "last_link" to "vless://x", "Плохой Ключ" to "1", "theme" to "1"), "x")
        val r = DesktopBackup.import(pc, text, s, store)
        val saved = store.readText()
        assertFalse(saved.contains("секрет")); assertFalse(saved.contains("vless://x")); assertFalse(saved.contains("Плохой"))
        assertTrue(saved.contains("theme=1"))
        assertTrue(r.notes.any { it.contains("Отброшено") })
    }

    @Test fun badFilesAreRejectedWithoutChangingSettings() {
        val pc = tmp(); val s = settings(pc); s.lang = "ru"
        assertTrue(rejects { DesktopBackup.import(pc, "это не копия", s, File(pc, "store.txt")) })
        assertTrue(rejects { DesktopBackup.import(pc, "PHOENIX-BACKUP 99\n", s, File(pc, "store.txt")) })
        assertEquals("ru", s.lang)
    }

    @Test fun fileIsWrittenWith0600AndNoTempLeft() {
        val d = tmp(); val f = File(d, "out/copy.txt")
        DesktopBackup.write0600(f, "PHOENIX-BACKUP 1\n")
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(f.toPath())))
        DesktopBackup.write0600(f, "второй раз")
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(f.toPath())))
        assertEquals("второй раз", f.readText())
        assertEquals(listOf("copy.txt"), f.parentFile.list()!!.toList())
    }

    @Test fun defaultNameLooksLikeThePhoneOne() {
        assertEquals("phoenix-backup-20261203-1530.txt", DesktopBackup.defaultName(LocalDateTime.of(2026, 12, 3, 15, 30)))
    }

    @Test fun autoBackupFollowsPolicyAndKeepsThree() {
        val root = tmp(); val dir = File(root, "backups"); val s = settings(root); val store = File(root, "store.txt")
        val log = ArrayList<String>()
        val day = 24L * 3600 * 1000
        var now = 1_800_000_000_000L
        assertTrue(DesktopBackup.autoRunIfDue(root, s, store, dir, now) { log += it })
        assertEquals(now, s.lastAutoBackupMs)
        assertFalse(DesktopBackup.autoRunIfDue(root, s, store, dir, now + day) { log += it }) // не прошла неделя
        s.autoBackup = false
        assertFalse(DesktopBackup.autoRunIfDue(root, s, store, dir, now + 30 * day) { log += it }) // выключено
        s.autoBackup = true
        // старые копии: остаются 3 самых новых
        for (n in listOf("2026-01-01", "2026-02-01", "2026-03-01", "2026-04-01")) File(dir, AutoBackupPolicy.fileName(n)).writeText("x")
        now += 30 * day
        assertTrue(DesktopBackup.autoRunIfDue(root, s, store, dir, now) { log += it })
        val names = dir.list()!!.filter { it.startsWith(AutoBackupPolicy.PREFIX) }
        assertEquals(AutoBackupPolicy.KEEP, names.size)
        assertTrue(log.all { it.startsWith("BACKUP:") })
        val latest = dir.listFiles()!!.maxByOrNull { it.name }!!
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(latest.toPath())))
        assertFalse(latest.readText().contains("download.log")) // без журнала загрузок
    }

    @Test fun modeFilesOfDesktopMatchPhoneNames() {
        val root = tmp()
        for (mode in Mode.entries) {
            val st = Storage(Context(root), mode)
            assertEquals(mode.dir(root), st.base)
            // имена файлов, которые Backup читает и пишет, и те, что использует Storage десктопа
            assertEquals("blacklist.txt", st.blacklistFile.name); assertEquals("my_sources.txt", st.userSourcesFile.name)
            assertEquals("audit_keep.txt", st.keepFile.name); assertEquals("targets.tsv", st.targetsFile.name)
            assertEquals("list_url.txt", st.listUrlFile.name); assertEquals("check_services.txt", st.checkSelectionFile.name)
            assertEquals("custom_services.tsv", st.customServicesFile.name); assertEquals("hidden_services.txt", st.hiddenServicesFile.name)
            assertEquals("source_priority.tsv", st.sourcePriorityFile.name); assertEquals("config_history.tsv", st.historyFile.name)
            assertEquals("parallel_limits.tsv", st.parallelFile.name); assertEquals("source_cadence.tsv", st.sourceCadenceFile.name)
            assertEquals("download.log", st.logFile.name)
        }
        assertEquals(root, Mode.WHITELIST.dir(root)); assertEquals("mode_bl", Mode.BLACKLIST.dir(root).name)
    }
}
