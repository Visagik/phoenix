package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotTest {
    private val paths = listOf(
        "mode.txt", "quarantine.txt", "energy.tsv", "phoenix-update.apk", "x.tmp",
        "service_checks.tsv", "download.log", "last_link.txt",
        "undo/old.tsv", "source_cache/a.txt", "source_cache/b/c.txt",
        "2026-12-08/all-vpn-configs-enriched.txt", "2026-12-08/all-vpn-configs.txt",
        "2026-12-09/all-vpn-configs-enriched.txt", "2026-12-09/all-vpn-configs.txt", "2026-12-09/report.txt",
        "mode_bl/service_checks.tsv", "mode_bl/download.log", "mode_bl/undo/u.tsv", "mode_bl/source_cache/s.txt", "mode_bl/y.tmp",
        "mode_bl/2026-12-07/all-vpn-configs-enriched.txt", "mode_bl/2026-12-07/all-vpn-configs.txt",
        "mode_bl/2026-12-05/all-vpn-configs.txt",
    )

    @Test fun selectionKeepsDataAndDropsTheRest() {
        val s = Snapshot.select(paths, withLog = false)
        assertTrue("mode.txt" in s); assertTrue("quarantine.txt" in s); assertTrue("service_checks.tsv" in s)
        assertTrue("mode_bl/service_checks.tsv" in s); assertTrue("last_link.txt" in s); assertTrue("energy.tsv" in s)
        assertFalse("phoenix-update.apk" in s); assertFalse("x.tmp" in s); assertFalse("mode_bl/y.tmp" in s)
        assertFalse("download.log" in s); assertFalse("mode_bl/download.log" in s)
        assertTrue(s.none { it.startsWith("undo/") || it.contains("/undo/") || it.contains("source_cache") })
    }

    @Test fun onlyLatestDateFolderPerModeAndOnlyItsFinalFiles() {
        val s = Snapshot.select(paths, withLog = false)
        assertTrue("2026-12-09/all-vpn-configs-enriched.txt" in s); assertTrue("2026-12-09/all-vpn-configs.txt" in s)
        assertFalse("2026-12-08/all-vpn-configs-enriched.txt" in s)
        assertFalse("2026-12-09/report.txt" in s)
        assertTrue("mode_bl/2026-12-07/all-vpn-configs-enriched.txt" in s); assertTrue("mode_bl/2026-12-07/all-vpn-configs.txt" in s)
        assertFalse("mode_bl/2026-12-05/all-vpn-configs.txt" in s)
    }

    @Test fun logIsOptional() {
        val s = Snapshot.select(paths, withLog = true)
        assertTrue("download.log" in s); assertTrue("mode_bl/download.log" in s)
    }

    @Test fun unsafePathsAreRejected() {
        for (bad in listOf("", "/etc/passwd", "../x", "a/../b", "a//b", "./a", "a/./b", "C:/x", "a\\b", "a/..", "x\u0000y"))
            assertFalse("«$bad»", Snapshot.safePath(bad))
        assertTrue(Snapshot.safePath("mode_bl/2026-12-07/all-vpn-configs.txt"))
        assertTrue(Snapshot.safePath("service_checks.tsv"))
    }

    @Test fun zipEntriesAreCheckedToo() {
        assertTrue(Snapshot.entryAllowed("manifest.txt")); assertTrue(Snapshot.entryAllowed("prefs.txt"))
        assertTrue(Snapshot.entryAllowed("files/mode.txt"))
        assertFalse(Snapshot.entryAllowed("files/../../x")); assertFalse(Snapshot.entryAllowed("files//abs"))
        assertFalse(Snapshot.entryAllowed("other.txt")); assertFalse(Snapshot.entryAllowed("/files/a"))
        assertNull(Snapshot.relFromEntry("files/a/../b"))
        assertEquals("a/b.txt", Snapshot.relFromEntry("files/a/b.txt"))
    }

    private fun man(code: Long = 84, variant: String = "full", format: Int = 1, files: List<Snapshot.Entry> = emptyList()) =
        Snapshot.Manifest(format, code, "3.9.70", variant, "2026-12-10T10:00:00+03:00", false, files)

    @Test fun manifestRoundTrip() {
        val m = man(files = listOf(Snapshot.Entry("mode.txt", 5, "a".repeat(64)), Snapshot.Entry("mode_bl/x.tsv", 0, "b".repeat(64))))
        val back = Snapshot.parseManifest(Snapshot.manifestText(m))
        assertEquals(m, back)
    }

    @Test fun manifestRejectsGarbage() {
        for (t in listOf("", "hello", "PHOENIX-SNAPSHOT x", "PHOENIX-SNAPSHOT 1\nfiles=2\n${"a".repeat(64)}\t1\tx"))
            try { Snapshot.parseManifest(t); assertTrue("«$t»", false) } catch (_: Snapshot.ManifestException) { }
    }

    @Test fun verifyChecksSumsSizesAndExtras() {
        val sha = "c".repeat(64)
        val m = man(files = listOf(Snapshot.Entry("a.txt", 3, sha)))
        assertTrue(Snapshot.verify(m, mapOf("a.txt" to (3L to sha))).isEmpty())
        assertTrue(Snapshot.verify(m, mapOf("a.txt" to (3L to "d".repeat(64)))).any { it.startsWith("сумма") })
        assertTrue(Snapshot.verify(m, mapOf("a.txt" to (4L to sha))).any { it.startsWith("размер") })
        assertTrue(Snapshot.verify(m, emptyMap()).any { it.startsWith("нет файла") })
        assertTrue(Snapshot.verify(m, mapOf("a.txt" to (3L to sha), "b.txt" to (1L to sha))).any { it.startsWith("лишний") })
        assertTrue(Snapshot.verify(man(files = listOf(Snapshot.Entry("../x", 1, sha))), emptyMap()).any { it.startsWith("небезопасный") })
        assertTrue(Snapshot.verify(man(format = 2), emptyMap()).any { it.contains("более новой") })
    }

    @Test fun decisionNewerRefusedOlderAccepted() {
        assertEquals(Snapshot.Kind.REFUSE_NEWER_APP, Snapshot.decide(man(code = 90), 84, "full").kind)
        assertEquals(Snapshot.Kind.ACCEPT, Snapshot.decide(man(code = 84), 84, "full").kind)
        assertEquals(Snapshot.Kind.ACCEPT, Snapshot.decide(man(code = 70), 84, "full").kind)
        assertEquals(Snapshot.Kind.REFUSE_FORMAT, Snapshot.decide(man(format = 2), 84, "full").kind)
        assertFalse(Snapshot.decide(man(code = 90), 84, "full").ok)
    }

    @Test fun fullAndLiteAreAcceptedWithNote() {
        val a = Snapshot.decide(man(variant = "full"), 84, "lite")
        assertEquals(Snapshot.Kind.ACCEPT_NOTE, a.kind); assertTrue(a.ok); assertTrue(a.text.contains("Lite"))
        val b = Snapshot.decide(man(variant = "lite"), 84, "full")
        assertEquals(Snapshot.Kind.ACCEPT_NOTE, b.kind)
    }

    @Test fun prefsRoundTripWithTypesAndSpecialCharacters() {
        val all = mapOf<String, Any?>(
            "b1" to true, "i1" to -5, "l1" to 123456789012L, "f1" to 1.5f,
            "s1" to "a\tb\nc\\d\re", "s2" to "", "set1" to setOf("x", "y\tz", "w\u001Fv"), "set2" to emptySet<String>(),
            "weird\tkey" to "v",
        )
        val back = Snapshot.decodePrefs(Snapshot.encodePrefs(all)).associate { it.key to Snapshot.prefValue(it) }
        assertEquals(true, back["b1"]); assertEquals(-5, back["i1"]); assertEquals(123456789012L, back["l1"]); assertEquals(1.5f, back["f1"])
        assertEquals("a\tb\nc\\d\re", back["s1"]); assertEquals("", back["s2"])
        assertEquals(setOf("x", "y\tz", "w\u001Fv"), back["set1"]); assertEquals(emptySet<String>(), back["set2"])
        assertEquals("v", back["weird\tkey"])
    }

    @Test fun phoneBoundMarksAreNotCarried() {
        val all = mapOf<String, Any?>("battery_exempt_ever" to true, "battery_notice_at" to 5L, "update_notified" to 1, "x_notice_at" to 1L, "language" to "ru", "snapshot_resume_vpn" to true)
        val keys = Snapshot.decodePrefs(Snapshot.encodePrefs(all)).map { it.key }
        assertEquals(listOf("language"), keys)
    }

    @Test fun brokenPrefsLinesAreSkipped() {
        val got = Snapshot.decodePrefs("q\tk\tv\n\ni\tn\t5\nbad\n")
        assertEquals(1, got.size)
        assertNull(Snapshot.prefValue(Snapshot.Pref('i', "n", "abc")))
    }
}
