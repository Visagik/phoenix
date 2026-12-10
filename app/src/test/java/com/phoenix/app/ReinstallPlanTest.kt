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

    // ---- ротация ключа 3.9.70: старый ключ, новый ключ с родословной, чужой ключ ----
    private val oldKey = "1".repeat(64)
    private val newKey = "2".repeat(64)
    private val thirdKey = "3".repeat(64)

    @Test
    fun installedOldKeyAcceptsFileWithNewKeyAndLineage() {
        // у файла с родословной история ключей: старый и новый; установлено со старым ключом → пересечение есть, поверх встанет
        assertFalse(ReinstallPlan.neededByFile(setOf(oldKey), setOf(oldKey, newKey)))
        // после ротации у установленного тоже обе записи; следующий файл с тем же набором тоже ставится поверх
        assertFalse(ReinstallPlan.neededByFile(setOf(oldKey, newKey), setOf(oldKey, newKey)))
        assertFalse(ReinstallPlan.neededByFile(setOf(newKey), setOf(oldKey, newKey)))
    }

    @Test
    fun fileWithThirdKeyIsRejected() {
        assertTrue(ReinstallPlan.neededByFile(setOf(oldKey), setOf(thirdKey)))
        assertTrue(ReinstallPlan.neededByFile(setOf(oldKey, newKey), setOf(thirdKey)))
        assertTrue(ReinstallPlan.neededByFile(setOf(newKey), setOf(thirdKey)))
    }

    @Test
    fun noteWithTwoFingerprintsKeepsFullOnPlaceAndSendsLiteToReinstall() {
        val notes = setOf(oldKey, newKey) // прежний первым
        // full со старым или новым ключом: поверх
        assertFalse(ReinstallPlan.neededByRelease(setOf(oldKey), notes, lite = false))
        assertFalse(ReinstallPlan.neededByRelease(setOf(newKey), notes, lite = false))
        // Lite со старым ключом: только новый ключ без родословной — нужна переустановка, и об этом известно до скачивания
        assertTrue(ReinstallPlan.neededByRelease(setOf(oldKey), notes, lite = true))
        // Lite, уже переустановленная с новым ключом: поверх
        assertFalse(ReinstallPlan.neededByRelease(setOf(newKey), notes, lite = true))
        // чужой ключ в обоих вариантах — переустановка
        assertTrue(ReinstallPlan.neededByRelease(setOf("9".repeat(64)), notes, lite = false))
        assertTrue(ReinstallPlan.neededByRelease(setOf("9".repeat(64)), notes, lite = true))
    }

    @Test
    fun singleFingerprintRuleIsTheSameForLite() {
        assertFalse(ReinstallPlan.neededByRelease(setOf(oldKey), setOf(oldKey), lite = true))
        assertTrue(ReinstallPlan.neededByRelease(setOf(oldKey), setOf(newKey), lite = true))
    }

    @Test
    fun rotationNeverLowersTheVersionCheck() {
        // подпись и номер версии проверяются независимо: новый ключ не разрешает установить старый номер
        assertFalse(UpdateInstall.codeAllowed(82, 83, variantSwitch = false))
        assertFalse(UpdateInstall.codeAllowed(82, 83, variantSwitch = true))
        assertTrue(UpdateInstall.codeAllowed(84, 83, variantSwitch = false))
    }

    @Test
    fun debug3969ToReleaseOverTheTopIsNeitherReinstallNorBlocked() {
        // установлена debug 3.9.69 (код 83, старый ключ), выходит release 3.9.70 (код выше) с родословной «старый → новый»
        val notes = setOf(oldKey, newKey)
        assertFalse("по заметкам", ReinstallPlan.neededByRelease(setOf(oldKey), notes, lite = false))
        assertFalse("по файлу", ReinstallPlan.neededByFile(setOf(oldKey), setOf(oldKey, newKey)))
        // флаг debuggable у файла и у установленной разный, номер выше: ставится (правило «тот же номер» к другой версии не относится)
        assertTrue(UpdateInstall.codeAllowed(84, 83, variantSwitch = true))
        assertTrue(UpdateInstall.codeAllowed(84, 83, variantSwitch = false))
        // а тот же номер без смены варианта по-прежнему отказ
        assertFalse(UpdateInstall.codeAllowed(83, 83, variantSwitch = false))
    }
}

