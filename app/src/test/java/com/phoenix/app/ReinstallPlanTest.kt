package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReinstallPlanTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    @Test
    fun signingLineIsFoundInNotes() {
        assertEquals(a, UpdateCheck.signingFromNotes("Phoenix 3.9.68\nПодпись: $a\nЧто нового"))
        assertEquals(a, UpdateCheck.signingFromNotes("signing: sha256 " + a.uppercase()))
        val colon = (0 until 32).joinToString(":") { "ab" }
        assertEquals("ab".repeat(32), UpdateCheck.signingFromNotes("Signature = $colon"))
        assertEquals("", UpdateCheck.signingFromNotes("sha256 контрольная сумма файла: $a"))
        assertEquals("", UpdateCheck.signingFromNotes("Подпись: не указана"))
    }

    @Test
    fun releaseInfoCarriesSigning() {
        val json = """{"tag_name":"v3.9.68","html_url":"https://github.com/Visagik/phoenix/releases/tag/v3.9.68","body":"Подпись: $a\nпрочее","assets":[]}"""
        assertEquals(a, UpdateCheck.parse(json)!!.signingSha256)
    }

    @Test
    fun reinstallDecidedByRelease() {
        assertTrue(ReinstallPlan.neededByRelease(setOf(a), b))
        assertFalse(ReinstallPlan.neededByRelease(setOf(a), a.uppercase()))
        assertFalse(ReinstallPlan.neededByRelease(setOf(a), "")) // в описании не указано — не гадаем
        assertFalse(ReinstallPlan.neededByRelease(emptySet(), b)) // свой ключ не определился
    }

    @Test
    fun reinstallDecidedByFile() {
        assertTrue(ReinstallPlan.neededByFile(setOf(a), setOf(b)))
        assertFalse(ReinstallPlan.neededByFile(setOf(a, b), setOf(b)))
        assertFalse(ReinstallPlan.neededByFile(setOf(a), emptySet()))
    }

    @Test
    fun fileNameIsSafe() {
        assertEquals("Phoenix-v3.9.68.apk", ReinstallPlan.apkFileName("v3.9.68"))
        assertEquals("Phoenix-v3.9.68.apk", ReinstallPlan.apkFileName("v3.9.68/../"))
        assertEquals("Phoenix-new.apk", ReinstallPlan.apkFileName("///"))
    }

    // ---------- ротация ключа: несколько отпечатков в заметках ----------

    private val c = "c".repeat(64)
    private fun colon(h: String) = h.chunked(2).joinToString(":").uppercase()

    @Test fun notesWithOneFingerprintLikeBefore() {
        assertEquals(setOf(a), UpdateCheck.signingSetFromNotes("Подпись: $a"))
        assertEquals(a, UpdateCheck.signingFromNotes("Подпись: $a"))
        assertFalse(ReinstallPlan.neededByRelease(setOf(a), setOf(a)))
        assertTrue(ReinstallPlan.neededByRelease(setOf(a), setOf(b)))
    }

    @Test fun notesWithTwoFingerprints() {
        val notes = "Phoenix 3.9.70\nПодпись: ${colon(a)} (прежний ключ, обновление встаёт поверх)\nПодпись нового ключа: $b\nЧто нового"
        assertEquals(listOf(a, b), UpdateCheck.signingSetFromNotes(notes).toList())
        assertEquals("первый отпечаток — как у версий 3.9.65–3.9.68", a, UpdateCheck.signingFromNotes(notes))
        val set = UpdateCheck.signingSetFromNotes(notes)
        assertFalse("совпал первый", ReinstallPlan.neededByRelease(setOf(a), set))
        assertFalse("совпал второй", ReinstallPlan.neededByRelease(setOf(b), set))
        assertFalse("свой ключ — один из нескольких (история)", ReinstallPlan.neededByRelease(setOf(c, b), set))
        assertTrue("ни один не совпал", ReinstallPlan.neededByRelease(setOf(c), set))
    }

    @Test fun notesWithoutFingerprintOrWithOddFormat() {
        assertEquals(emptySet<String>(), UpdateCheck.signingSetFromNotes("Подпись: не указана\nsha256 контрольная сумма: $a"))
        assertFalse("нет отпечатка — не тревожим", ReinstallPlan.neededByRelease(setOf(a), emptySet<String>()))
        assertEquals(setOf(a, b), UpdateCheck.signingSetFromNotes("Signing: ${a.uppercase()}\nsignature = ${colon(b)}"))
        assertFalse(ReinstallPlan.neededByRelease(setOf(a), UpdateCheck.signingSetFromNotes("Signing: ${a.uppercase()}")))
    }
}
