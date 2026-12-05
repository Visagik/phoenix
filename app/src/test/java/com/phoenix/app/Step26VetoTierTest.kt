package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Шаг 26: veto в памяти, ступени один раз на сервер, смена, прерванная выключением VPN. */
class Step26VetoTierTest {
    private val link = "vless://u@h1.example:443?security=reality#Alpha"
    private val link2 = "vless://u@h2.example:443?security=reality#Beta"
    private fun tmp() = File.createTempFile("veto", ".tsv").also { it.delete() }

    private fun fileWith(vararg rows: Triple<String, String, Long>): File {
        val f = tmp()
        f.writeText(rows.joinToString("") { "${CheckStore.keyOf(it.first)}\t${it.second}\t${it.third}\n" })
        return f
    }

    @Test fun manyActiveCallsReadTheFileOnce() {
        val f = fileWith(Triple(link, "claude.ai", 10_000_000L))
        val v = ServiceVeto(f)
        repeat(10_000) { assertTrue(v.active(link, "https://claude.ai/", 1000L)) }
        repeat(10_000) { assertFalse(v.active(link2, "https://claude.ai/", 1000L)) }
        assertEquals(1, v.reads)
        f.delete()
    }

    @Test fun missingFileIsNotReadAndAppearsLater() {
        val f = tmp()
        val v = ServiceVeto(f)
        repeat(100) { assertFalse(v.active(link, "claude.ai", 1000L)) }
        assertEquals(0, v.reads)
        f.writeText("${CheckStore.keyOf(link)}\tclaude.ai\t10000000\n")
        assertTrue(v.active(link, "claude.ai", 1000L))
        f.delete()
        assertFalse("файл удалён — записей нет", v.active(link, "claude.ai", 1000L))
    }

    @Test fun replacedFileIsReread() {
        val f = fileWith(Triple(link, "claude.ai", 10_000_000L))
        val v = ServiceVeto(f)
        assertTrue(v.active(link, "claude.ai", 1000L))
        assertFalse(v.active(link2, "claude.ai", 1000L))
        // файл заменили (например, бэкап): другая длина — читаем заново
        f.writeText("${CheckStore.keyOf(link2)}\tclaude.ai\t10000000\n${CheckStore.keyOf(link2)}\tgemini.google.com\t10000000\n")
        assertFalse(v.active(link, "claude.ai", 1000L))
        assertTrue(v.active(link2, "claude.ai", 1000L))
        assertTrue(v.active(link2, "gemini.google.com", 1000L))
        assertEquals(2, v.reads)
        f.delete()
    }

    @Test fun addIsVisibleWithoutReadingAgain() {
        val f = tmp()
        val v = ServiceVeto(f)
        v.add(link, "https://claude.ai/chat", 1000L)
        repeat(50) { assertTrue(v.active(link, "claude.ai", 2000L)) }
        assertFalse(v.active(link2, "claude.ai", 2000L))
        assertEquals("после своей записи файл не перечитывается", 0, v.reads)
        // запись попала на диск: новый экземпляр на тот же файл (кэш по пути уже занят, поэтому сверяем текстом)
        assertTrue(f.readText().contains("claude.ai"))
        v.add(link2, "claude.ai", 1500L)
        assertTrue(v.active(link, "claude.ai", 2000L)); assertTrue(v.active(link2, "claude.ai", 2000L))
        f.delete()
    }

    @Test fun expiryIsCheckedOnQueryNotOnRead() {
        val f = fileWith(Triple(link, "claude.ai", 5000L))
        val v = ServiceVeto(f)
        assertTrue(v.active(link, "claude.ai", 4999L))
        assertFalse(v.active(link, "claude.ai", 5000L))
        assertFalse(v.active(link, "claude.ai", 9000L))
        assertTrue("время вернули назад — запись снова действует, файл не перечитывался", v.active(link, "claude.ai", 100L))
        assertEquals(1, v.reads)
        f.delete()
    }

    @Test fun expiredEntriesDroppedOnAddLikeBefore() {
        val f = fileWith(Triple(link, "claude.ai", 5000L))
        val v = ServiceVeto(f)
        v.add(link2, "claude.ai", 9000L)
        val text = f.readText()
        assertFalse("просроченная запись не переписывается", text.contains(CheckStore.keyOf(link)))
        assertTrue(text.contains(CheckStore.keyOf(link2)))
        f.delete()
    }

    @Test fun sameSiteAndNotebookAliasesAsBefore() {
        val f = tmp()
        val v = ServiceVeto(f)
        v.add(link, "https://notebooklm.google.com/", 1000L)
        assertTrue(v.active(link, "https://notebook.google/x", 2000L))
        assertTrue(v.active(link, "notebooklm.google", 2000L))
        v.add(link, "claude.ai", 1000L)
        assertTrue(v.active(link, "https://www.claude.ai/", 2000L))
        assertTrue("поддомен того же сайта", v.active(link, "https://api.claude.ai/", 2000L))
        assertFalse(v.active(link, "https://example.org/", 2000L))
        assertTrue(ServiceVeto.sameSite("a.claude.ai", "claude.ai"))
        f.delete()
    }

    // ---------- AppFit: ступени один раз, порядок прежний ----------

    private fun cand(i: Int, cc: String = "") = Candidate("vless://u@h$i.example:443#S$i", "id$i", 3, 10.0, 100, cc = cc)

    private val primary = setOf("id0", "id5", "id9", "id14")
    private val others = setOf("id1", "id6", "id10", "id15")
    private val measured = mapOf("id2" to "RU", "id7" to "RU", "id3" to "DE", "id12" to "RU")
    private val vetoedIds = setOf("id4", "id9", "id16")
    private val list = (0 until 20).map { cand(it, if (it % 4 == 0) "RU" else "") }
    private val blocked = { cc: String? -> cc == "RU" }
    private val vetoed = { c: Candidate -> c.identity in vetoedIds }
    private val measuredOf = { c: Candidate -> measured[c.identity] }

    @Test fun arrangeKeepsTheOldOrder() {
        val old = list.sortedBy { AppFit.tier(it, primary, others, measuredOf(it), blocked, vetoed) }
        val now = AppFit.arrange(list, primary, others, measuredOf, blocked, vetoed)
        assertEquals(old.map { it.identity }, now.map { it.identity })
        val levels = list.map { AppFit.tier(it, primary, others, measuredOf(it), blocked, vetoed) }.toSet()
        assertTrue("в наборе есть все ступени 0–5: $levels", levels.containsAll(listOf(0, 1, 2, 3, 4, 5)))
    }

    @Test fun arrangeByTierIsStableWithinALevel() {
        val tiers = IntArray(list.size) { if (it % 3 == 0) 2 else 1 }
        val out = AppFit.arrangeByTier(list, tiers)
        assertEquals(list.indices.filter { it % 3 != 0 }.map { "id$it" } + list.indices.filter { it % 3 == 0 }.map { "id$it" }, out.map { it.identity })
    }

    @Test fun tierIsComputedOncePerCandidate() {
        var calls = 0
        var vetoCalls = 0
        val arranged = AppFit.arrange(list, primary, others, { calls++; measuredOf(it) }, blocked, { vetoCalls++; vetoed(it) })
        assertEquals(list.size, arranged.size)
        assertEquals("measuredOf — один раз на сервер", list.size, calls)
        assertEquals("vetoed — не больше одного раза на сервер", list.size, vetoCalls)
    }

    @Test fun tiersArrayMatchesTier() {
        val t = AppFit.tiers(list, primary, others, measuredOf, blocked, vetoed)
        for (i in list.indices) assertEquals(AppFit.tier(list[i], primary, others, measuredOf(list[i]), blocked, vetoed), t[i])
        var threw = false
        try { AppFit.arrangeByTier(list, IntArray(3)) } catch (_: IllegalArgumentException) { threw = true }
        assertTrue(threw)
    }

    // ---------- смена, прерванная выключением VPN ----------

    @Test fun switchStopsWhenVpnIsBeingTurnedOff() {
        assertTrue(FailoverGate.abortedByDisconnect(false))
        assertFalse(FailoverGate.abortedByDisconnect(true))
    }
}
