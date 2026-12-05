package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Шаг 27: состояние процесса при гибели, процессор в EXIT, сжатие повторов, источник отключения, номера операций. */
class Step27LogTest {
    // ---------- ExitState ----------

    @Test fun exitStateRoundTrip() {
        val b = ExitState.encode(true, "CONNECTED", "recheck", "wifi#ed66eb", "B")
        assertEquals("v=1;p=UP;op=recheck;n=wifi;m=B", String(b, Charsets.US_ASCII))
        assertEquals("VPN включён, туннель поднят, шла перепроверка, сеть wifi, режим Чёрные", ExitState.decode(b))
        val b2 = ExitState.encode(false, "IDLE", "", "mobile:megafon pre-5g", "W", "sd")
        assertEquals("VPN выключен, туннель не поднят, тяжёлых операций не шло, сеть mobile, режим Белые, экран выкл., doze", ExitState.decode(b2))
        val b3 = ExitState.encode(true, "CONNECTING", "switch+targets", "none", "B")
        assertEquals("VPN включён, идёт подключение, шла смена сервера и шла проверка целей, сети нет, режим Чёрные", ExitState.decode(b3))
    }

    @Test fun exitStateIsShortAsciiAndNoIdentifiers() {
        val b = ExitState.encode(true, "CONNECTED", "recheck+collect+targets+services+switch", "wifi#ed66eb-секрет", "B", "sdp")
        assertTrue("длина ${b.size}", b.size <= ExitState.MAX_BYTES)
        assertTrue(b.all { it in 32..126 })
        assertFalse(String(b, Charsets.US_ASCII).contains("ed66eb"))
        val huge = ExitState.encode(true, "X".repeat(500), "q".repeat(500), "w".repeat(500), "ЯЯЯ".repeat(100), "z".repeat(500))
        assertTrue(huge.size <= ExitState.MAX_BYTES)
    }

    @Test fun exitStateDecodeSurvivesGarbage() {
        assertEquals(ExitState.NOT_RECORDED, ExitState.decode(null))
        assertEquals(ExitState.NOT_RECORDED, ExitState.decode(ByteArray(0)))
        assertEquals(ExitState.NOT_RECORDED, ExitState.decode(byteArrayOf(0, -1, -128, 127, 59, 61)))
        assertEquals(ExitState.NOT_RECORDED, ExitState.decode("мусор без полей".toByteArray()))
        assertEquals(ExitState.NOT_RECORDED, ExitState.decode(ByteArray(500) { 'a'.code.toByte() }))
        assertEquals(ExitState.NOT_RECORDED, ExitState.decode("===;;;=".toByteArray()))
        assertTrue(ExitState.decode("v=1;p=ZZZ;op=новое;n=;m=Q;h=x".toByteArray()).startsWith("VPN включён"))
    }

    // ---------- EXIT: процессор ----------

    @Test fun excessiveCpuDescriptionIsParsed() {
        val d = "excessive cpu 6540 during 300071 dur=1075384 limit=2"
        assertEquals("процессор 6,5 с за 300 с в фоне (2 %), служба работала 18 мин, предел 2 %", ExitReasons.cpuText(d))
        val line = ExitReasons.line(9, d, 400, 0)
        assertTrue(line, line.contains("процессор 6,5 с за 300 с в фоне (2 %)"))
        assertFalse(line.contains("during"))
        assertEquals("служба работала 2 ч 5 мин", ExitReasons.cpuText("excessive cpu 100 during 300000 dur=7500000 limit=2")!!.substringAfter(", ").substringBefore(", предел"))
        assertEquals(null, ExitReasons.cpuText("Chimera #0"))
        assertTrue(ExitReasons.line(13, "Chimera #0", 400, 0).contains("Chimera #0"))
    }

    @Test fun exitLineCarriesTheStateAtDeath() {
        val st = ExitState.encode(true, "CONNECTED", "", "mobile", "B")
        val l = ExitReasons.line(13, "x", 400, 2048, st, withState = true)
        assertTrue(l, l.endsWith(" · в момент завершения: VPN включён, туннель поднят, тяжёлых операций не шло, сеть mobile, режим Чёрные"))
        assertTrue(ExitReasons.line(13, "x", 400, 0, null, withState = true).endsWith("в момент завершения: состояние не записано"))
        assertFalse("старый вызов без состояния не меняется", ExitReasons.line(13, "x", 400, 0).contains("в момент"))
    }

    // ---------- сжатие повторов ----------

    private fun feed(r: LogRepeat, vararg items: Pair<String, Long>) = items.flatMap { r.accept(it.first, it.second).map { l -> l.text } }

    @Test fun repeatsAreCollapsed() {
        val r = LogRepeat()
        val a = "DETECT: замер устарел (запущен новый)"
        val out = feed(r, a to 0L, a to 1000L, a to 2000L, a to 3000L, "DETECT: другое" to 4000L)
        assertEquals(listOf(a, "$a (повторилось 3 раз за 3 с)", "DETECT: другое"), out)
    }

    @Test fun alternatingLinesAreCollapsed() {
        val r = LogRepeat()
        val out = feed(r, "A" to 0L, "B" to 1000L, "A" to 2000L, "B" to 3000L, "A" to 4000L, "C" to 5000L)
        assertEquals(listOf("A", "B", "A (повторилось 2 раз за 4 с)", "B (повторилось 1 раз за 2 с)", "C"), out)
    }

    @Test fun exemptLinesAreAlwaysWrittenAndKeepOrder() {
        val r = LogRepeat()
        val out = feed(r, "A" to 0L, "A" to 100L, "VPN: отключено" to 200L, "VPN: отключено" to 300L, "EXIT: x" to 400L, "EXIT: x" to 500L, "HEALTH: ошибка связи" to 600L, "HEALTH: ошибка связи" to 700L, "DOWNTIME: 5 с" to 800L, "DOWNTIME: 5 с" to 900L, "ENV: a" to 950L, "ENV: a" to 960L)
        assertEquals(listOf("A", "A (повторилось 1 раз за 0 с)", "VPN: отключено", "VPN: отключено", "EXIT: x", "EXIT: x", "HEALTH: ошибка связи", "HEALTH: ошибка связи", "DOWNTIME: 5 с", "DOWNTIME: 5 с", "ENV: a", "ENV: a"), out)
        assertTrue(LogRepeat.exempt("CRASH: x") && LogRepeat.exempt("RECHECK: ERROR 3") && LogRepeat.exempt("ядро: ошибка"))
        assertFalse(LogRepeat.exempt("DETECT: замер устарел"))
    }

    @Test fun sixtySecondsIsTheBoundary() {
        val r = LogRepeat()
        assertEquals(listOf("A"), feed(r, "A" to 0L))
        assertEquals(emptyList<String>(), feed(r, "A" to 59_999L))
        val out = feed(r, "A" to 60_000L)
        assertEquals(listOf("A (повторилось 1 раз за 60 с)", "A"), out)
    }

    @Test fun onlyFourLastLinesAreRemembered() {
        val r = LogRepeat()
        feed(r, "A" to 0L, "B" to 1L, "C" to 2L, "D" to 3L, "E" to 4L)
        assertEquals("A забыта — пишется снова", listOf("A"), r.accept("A", 5L).map { it.text })
        assertEquals("E ещё помнится", emptyList<String>(), r.accept("E", 6L).map { it.text })
    }

    @Test fun storageLogCollapsesRepeatsInTheFile() {
        val dir = java.nio.file.Files.createTempDirectory("lg").toFile()
        val f = java.io.File(dir, "log.txt")
        val r = Storage.repeatFor(f)
        val w = { t: String, now: Long -> r.accept(t, now).map { it.text } }
        assertEquals(1, w("X", 0).size)
        assertEquals(0, w("X", 10).size)
        assertTrue(Storage.repeatFor(f) === r)
        dir.deleteRecursively()
    }

    // ---------- источник отключения ----------

    @Test fun disconnectSourceLabels() {
        assertEquals("кнопка в уведомлении", DisconnectFrom.label(DisconnectFrom.NOTIFICATION))
        assertEquals("плитка", DisconnectFrom.label(DisconnectFrom.TILE))
        assertEquals("ярлык", DisconnectFrom.label(DisconnectFrom.SHORTCUT))
        assertEquals("кнопка в окне", DisconnectFrom.label(DisconnectFrom.APP))
        assertEquals("источник не указан", DisconnectFrom.label(null))
        assertEquals("VPN: повторное отключение (плитка) — уже отключено", DisconnectFrom.repeatLine(DisconnectFrom.TILE))
    }

    @Test fun repeatedDisconnectNotOftenerThanTenSeconds() {
        assertTrue(DisconnectFrom.mayLogRepeat(0, 5))
        assertFalse(DisconnectFrom.mayLogRepeat(1000, 10_999))
        assertTrue(DisconnectFrom.mayLogRepeat(1000, 11_000))
    }

    // ---------- номера операций ----------

    @Test fun operationNumbersAndCurrent() {
        OpTracker.resetForTest()
        var changes = 0
        OpTracker.onChange = { changes++ }
        val a = OpTracker.begin(OpTracker.RECHECK)
        val b = OpTracker.begin(OpTracker.SWITCH)
        val c = OpTracker.begin(OpTracker.RECHECK)
        assertEquals(listOf(1, 2, 3), listOf(a, b, c))
        assertEquals("recheck+switch", OpTracker.current())
        OpTracker.end(a)
        assertEquals("recheck+switch", OpTracker.current())
        OpTracker.end(c); OpTracker.end(b); OpTracker.end(b)
        assertEquals("", OpTracker.current())
        assertEquals("FAILOVER #12", OpTracker.tag("FAILOVER", 12))
        assertEquals("FAILOVER", OpTracker.tag("FAILOVER", 0))
        assertEquals(6, changes)
        OpTracker.onChange = null
    }

    @Test fun cpuSuffix() {
        assertEquals(" · процессор процесса 1,2 с (3 % за 40 с, считая параллельные операции)", CpuUsage.suffix(1200, 40_000))
        assertEquals("", CpuUsage.suffix(5, 0))
        assertEquals("", CpuUsage.suffix(-1, 1000))
    }

    @Test fun summaryCarriesTimeOfLastRepeat() {
        val r = LogRepeat()
        r.accept("A", 1_000L); r.accept("A", 2_000L); r.accept("A", 9_000L)
        val out = r.accept("B", 3_600_000L)
        assertEquals(listOf(TimedLine(9_000L, "A (повторилось 2 раз за 8 с)"), TimedLine(3_600_000L, "B")), out)
    }

    // ---------- PAUSE ----------

    @Test fun pauseVerdictKinds() {
        assertEquals(PauseVerdict.Kind.NORM, PauseVerdict.kind(30_000, 0))
        assertEquals(PauseVerdict.Kind.SLEEP, PauseVerdict.kind(200_000, 190_000))
        assertEquals(PauseVerdict.Kind.FREEZE, PauseVerdict.kind(212_000, 3_000))
        assertEquals(PauseVerdict.Kind.MIXED, PauseVerdict.kind(200_000, 100_000))
        assertEquals(0L, PauseVerdict.lateMs(60_000, 50_000))
        assertEquals(0L, PauseVerdict.sleepMs(1000, 5000))
    }

    @Test fun pauseTextAndLimiter() {
        val t = PauseVerdict.text(60_000, 272_000, 269_000, false, false, true)!!
        assertTrue(t, t.startsWith("цикл проверки опоздал на 212 с — телефон спал 3 с, остальное процесс стоял (209 с)"))
        assertTrue(t, t.contains("заморозк") && t.contains("экран выкл., doze нет, энергосбережение вкл."))
        assertEquals(null, PauseVerdict.text(60_000, 80_000, 80_000, true, false, false))
        assertTrue(PauseVerdict.text(60_000, 400_000, 100_000, true, true, false, 2)!!.endsWith("ещё 2 раз(а) за последние 5 мин не записано"))
        val l = PauseVerdict.Limiter()
        assertEquals(0, l.take(0)); assertEquals(null, l.take(100_000)); assertEquals(null, l.take(200_000))
        assertEquals(2, l.take(300_000)); assertEquals(0, l.take(700_000))
    }

    @Test fun prepTextMentionsPhoneSleep() {
        val marks = listOf(0L, 1000L, 2000L, 3000L, 4000L)
        assertTrue(SwitchTiming.prepText(8000, 10, marks, 5000)!!.endsWith(" (из них телефон спал 5 с)"))
        assertFalse(SwitchTiming.prepText(8000, 10, marks, 500)!!.contains("спал"))
    }

    // ---------- ограничения фона ----------

    @Test fun bgLimitsTextAndChanges() {
        val a = BgLimits.State(30, 0, 0, 1)
        assertEquals(" · фон: группа ожидания frequent, ограничение фона нет, оптимизация батареи действует, «Постоянный VPN» включён", BgLimits.envText(a))
        assertEquals("", BgLimits.envText(BgLimits.State()))
        assertEquals(listOf("группа ожидания frequent → rare", "оптимизация батареи действует → отключена"), BgLimits.changes(a, BgLimits.State(40, 0, 1, 1)))
        assertEquals(emptyList<String>(), BgLimits.changes(a, BgLimits.State(30, 0, 0, -1)))
        assertEquals(emptyList<String>(), BgLimits.changes(null, a))
        assertEquals("restricted", BgLimits.bucketName(45))
    }

    // ---------- п. 5: пояснения в строках ----------

    @Test fun netShiftAndEpisodeAndOffline() {
        assertEquals("", SwitchTiming.netShiftNote("wifi#2bbd39", "wifi#2bbd39"))
        assertEquals(" (замер начат в сети mobile, сейчас wifi)", SwitchTiming.netShiftNote("mobile:megafon pre-5g", "wifi#ed66eb"))
        assertEquals("", SwitchTiming.episodeText(0, 3))
        assertTrue(SwitchTiming.episodeText(1_000_000_000_000L, 7).endsWith(", неудач в эпизоде 7)"))
        val t = SwitchTiming.offlineText(50, true, 43, 50, 67, 9)
        assertTrue(t, t.startsWith("50 серверов подряд не открыли TCP (мобильная сеть; разных адресов 43, неудач подряд 50, всего проверено 67 за 9 с)"))
        assertEquals("«не открылся»", VetoWhy.prevText(-1L))
        assertEquals("«открывается» (634 мс)", VetoWhy.prevText(634L))
        assertEquals("не проверялась", VetoWhy.prevText(null))
    }

    @Test fun outageEpisodeCountsFails() {
        val e = OutageEpisode()
        e.fail(1000); e.fail(2000); e.fail(3000)
        assertEquals(3, e.fails)
        e.end(); assertEquals(0, e.fails)
        e.fail(10_000_000L); assertEquals(1, e.fails)
    }

    // ---------- 27в: PAUSE писать / копить ----------

    @Test fun pauseActionRule() {
        val sleep = PauseVerdict.Kind.SLEEP
        assertEquals(PauseVerdict.Action.TALLY, PauseVerdict.action(sleep, false, false))
        assertEquals(PauseVerdict.Action.WRITE, PauseVerdict.action(sleep, true, false))
        assertEquals(PauseVerdict.Action.WRITE, PauseVerdict.action(sleep, false, true))
        assertEquals(PauseVerdict.Action.WRITE, PauseVerdict.action(PauseVerdict.Kind.FREEZE, false, false))
        assertEquals(PauseVerdict.Action.WRITE, PauseVerdict.action(PauseVerdict.Kind.MIXED, false, false))
        assertEquals(PauseVerdict.Action.SKIP, PauseVerdict.action(PauseVerdict.Kind.NORM, true, true))
    }

    @Test fun sleepTallyTailAndDay() {
        val t = PauseVerdict.SleepTally()
        assertEquals("", t.takeTail())
        repeat(7) { t.add(if (it == 0) 3_600_000L else 1_800_000L) }
        assertEquals("; до этого телефон спал 7 раз, всего 4 ч 0 мин", t.takeTail())
        assertEquals("", t.takeTail())
        assertEquals(7 to 14_400_000L, t.takeDay())
        assertEquals(0 to 0L, t.takeDay())
        assertEquals("12 мин", PauseVerdict.durText(720_000)); assertEquals("45 с", PauseVerdict.durText(45_000))
        assertTrue(PauseVerdict.text(60_000, 400_000, 100_000, true, false, false, 0, "; до этого телефон спал 2 раз, всего 5 мин")!!.endsWith("спал 2 раз, всего 5 мин"))
    }

    // ---------- 27в: очередь, причина режима, причина смены сети ----------

    @Test fun queueTimingOnlyWhenSlow() {
        val q = QueueTiming()
        val a = q.part("свой режим"); a.configsMs = 2000; a.checksMs = 1000; a.rankMs = 6000; a.size = 8352
        val b = q.part("белые"); b.size = 5773
        assertEquals(null, q.text(2_999))
        assertEquals("очередь 13 с — свой режим: конфиги 2 с, замеры 1 с, история 0 с, рейтинг 6 с (8352); белые: конфиги 0 с, замеры 0 с, история 0 с, рейтинг 0 с (5773)", q.text(13_000))
        assertEquals("свой режим", QueueTiming.label(true, Mode.BLACKLIST)); assertEquals("белые", QueueTiming.label(false, Mode.WHITELIST))
    }

    @Test fun modeReasonAndBurst() {
        ModeReason.resetForTest()
        assertEquals("причина не указана", ModeReason.describe(1000))
        ModeReason.note(ModeReason.HINT, 10_000)
        assertEquals("подсказка по сети", ModeReason.describe(12_000))
        ModeReason.note(ModeReason.RETURN, 20_000)
        assertEquals("возврат к привычному, 2-я смена за 3 мин", ModeReason.describe(21_000))
        assertEquals("причина не указана", ModeReason.describe(500_000))
        ModeReason.resetForTest()
    }

    @Test fun netWhyTail() {
        assertEquals(" (режим полёта)", NetWhy.text("wifi#1", "none", true, true))
        assertEquals(" (Wi-Fi выключен)", NetWhy.text("wifi#1", "mobile:x", false, false))
        assertEquals(" (Wi-Fi включён, но сети нет)", NetWhy.text("wifi#1", "mobile:x", true, false))
        assertEquals("", NetWhy.text("mobile:x", "wifi#2", true, false))
        assertEquals("", NetWhy.text("wifi#1", "mobile:x", null, null))
    }

    // ---------- 27в: SESSION и DAY ----------

    @Test fun sessionLine() {
        val s = SessionStats()
        assertEquals(null, s.finish(0, 0, 0, 0, 50))
        s.begin(1_000, 100_000, 1_000, 2_000, 84)
        s.onCoreStart(); s.onCoreStart(); s.onCoreStart()
        s.onSwitch(true); s.onSwitch(false)
        s.onDowntime(120); s.onDowntime(240)
        val t = s.finish(1_000 + 11_520_000, 510_000, 1_000 + 1_288_490_189, 2_000 + 89_128_960, 61)!!
        assertEquals("сеанс 3 ч 12 мин · смен сервера 2 (из них по сбою 1) · простоев 2, всего 6 мин · перезапусков ядра 2 · процессор процесса 410 с · трафик через VPN ↓1,2 ГБ ↑85 МБ · батарея 84 → 61 %", t)
        assertEquals(null, s.finish(0, 0, 0, 0, 0))
        assertEquals("?", SessionStats.bytes(-1)); assertEquals("12 КБ", SessionStats.bytes(12_288))
    }

    @Test fun dayLine() {
        DayStats.resetForTest()
        assertEquals(null, DayStats.check("2026-12-03", 1000))
        DayStats.onDowntime(100); DayStats.onDowntime(776); DayStats.onSwitch(); DayStats.onRecheck(); DayStats.onExit(); DayStats.onSleep(600_000)
        assertEquals(null, DayStats.check("2026-12-03", 2000))
        val t = DayStats.check("2026-12-04", 2_280_000)!!
        assertEquals("03.12 — простоев 2, всего 14 мин 36 с · смен сервера 1 · перепроверок 1 · процессор процесса 38 мин · завершений процесса 1 · ночной сон телефона 1 раз, всего 10 мин (часть дня без данных: процесс перезапускался)", t)
        val t2 = DayStats.check("2026-12-05", 2_280_000)!!
        assertTrue(t2, t2.startsWith("04.12 — простоев 0, всего 0 с") && !t2.contains("без данных"))
        DayStats.resetForTest()
    }

    // ---------- шаг 28 ----------

    @Test fun bypassGuardNetworkChange() {
        assertFalse(BypassGuard.drop("mobile:megafon", "mobile:megafon"))
        assertTrue("сменилась до первой записи", BypassGuard.drop("mobile:megafon", "wifi#ab12"))
        assertTrue("сменилась между проходами", BypassGuard.drop("wifi#ab12", "mobile:megafon"))
        assertTrue("wifi#ab12 и wifi#cd34 — разные сети", BypassGuard.drop("wifi#ab12", "wifi#cd34"))
        assertEquals("BYPASS: сеть сменилась во время проверки (mobile → wifi) — результат отбрасываю", BypassGuard.line("mobile:megafon", "wifi#ab12"))
        assertEquals("BYPASS: сеть сменилась во время проверки (wifi#ab12 → wifi#cd34) — результат отбрасываю", BypassGuard.line("wifi#ab12", "wifi#cd34"))
    }

    @Test fun offlineVerdictRules() {
        val now = 1_000_000L
        assertEquals(OfflineVerdict.Kind.FOREIGN_BLOCKED, OfflineVerdict.decide(true, now - 40_000, "mobile:x", "mobile:x", now))
        assertEquals(OfflineVerdict.Kind.OFFLINE, OfflineVerdict.decide(true, now - 181_000, "mobile:x", "mobile:x", now))
        assertEquals(OfflineVerdict.Kind.FOREIGN_BLOCKED, OfflineVerdict.decide(true, now - 180_000, "mobile:x", "mobile:x", now))
        assertEquals(OfflineVerdict.Kind.OFFLINE, OfflineVerdict.decide(true, now - 40_000, "wifi#1", "mobile:x", now))
        assertEquals(OfflineVerdict.Kind.OFFLINE, OfflineVerdict.decide(true, 0L, "", "mobile:x", now))
        assertEquals(OfflineVerdict.Kind.NOT_SUSPECTED, OfflineVerdict.decide(false, now - 1000, "mobile:x", "mobile:x", now))
        assertEquals("50 серверов подряд не открыли TCP, но российские сайты в этой сети открывались 40 с назад — интернет есть, закрыты зарубежные адреса", OfflineVerdict.text(50, now - 40_000, now))
    }

    @Test fun noFullRecheckAfterForeignBlocked() {
        assertTrue(OfflineVerdict.skipFullRecheck(OfflineVerdict.Kind.FOREIGN_BLOCKED))
        assertFalse(OfflineVerdict.skipFullRecheck(OfflineVerdict.Kind.OFFLINE))
        assertFalse(OfflineVerdict.skipFullRecheck(OfflineVerdict.Kind.NOT_SUSPECTED))
    }

    // ---------- шаг 30: Lite и full в одном выпуске ----------

    @Test fun oneReleaseTwoApksEachVariantTakesItsOwn() {
        val full = """{"name":"phoenix-3.9.69-debug.apk","size":1000,"digest":"sha256:${"a".repeat(64)}","browser_download_url":"https://github.com/Visagik/phoenix/releases/download/v3.9.69/phoenix-3.9.69-debug.apk"}"""
        val lite = """{"name":"phoenix-lite-3.9.69-debug.apk","size":2000,"digest":"sha256:${"b".repeat(64)}","browser_download_url":"https://github.com/Visagik/phoenix/releases/download/v3.9.69/phoenix-lite-3.9.69-debug.apk"}"""
        for (assets in listOf("$full,$lite", "$lite,$full")) {
            val json = """{"tag_name":"v3.9.69","html_url":"https://github.com/Visagik/phoenix/releases/tag/v3.9.69","body":"Подпись: ${"c".repeat(64)}","assets":[$assets]}"""
            val l = UpdateCheck.parse(json, lite = true)!!
            assertTrue(l.apkUrl, l.apkUrl.endsWith("/phoenix-lite-3.9.69-debug.apk"))
            assertEquals("b".repeat(64), l.apkSha256); assertEquals(2000L, l.apkSize)
            val f = UpdateCheck.parse(json, lite = false)!!
            assertTrue(f.apkUrl, f.apkUrl.endsWith("/phoenix-3.9.69-debug.apk"))
            assertEquals("a".repeat(64), f.apkSha256); assertEquals(1000L, f.apkSize)
        }
    }
}
