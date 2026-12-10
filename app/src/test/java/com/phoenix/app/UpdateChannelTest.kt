package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Выбор версии («Обычная» / «Для тестировщиков»): какой файл брать из релиза и когда предлагать ту же версию другим вариантом. */
class UpdateChannelTest {
    private val base = "https://github.com/Visagik/phoenix/releases/download/v3.9.70/"
    private val dbg = base + "phoenix-3.9.70-debug.apk"
    private val rel = base + "phoenix-3.9.70.apk"
    private val lite = base + "phoenix-lite-3.9.70-debug.apk"

    @Test fun debugChannelTakesDebugFile() {
        assertEquals(dbg, UpdateCheck.pickApk(listOf(dbg, rel, lite), lite = false, channel = "debug"))
        assertEquals(dbg, UpdateCheck.pickApk(listOf(rel, lite, dbg), lite = false, channel = "debug"))
    }

    @Test fun releaseChannelTakesFileWithoutDebug() {
        assertEquals(rel, UpdateCheck.pickApk(listOf(dbg, rel, lite), lite = false, channel = "release"))
        assertEquals(rel, UpdateCheck.pickApk(listOf(lite, rel, dbg), lite = false, channel = "release"))
    }

    @Test fun notChosenChannelActsAsRelease() {
        assertEquals(rel, UpdateCheck.pickApk(listOf(dbg, rel, lite), lite = false, channel = null))
    }

    @Test fun onlyOneFullFileIsTakenWhateverTheChannel() {
        // выпуск 3.9.69 и старые: один файл full (debug) и Lite
        assertEquals(dbg, UpdateCheck.pickApk(listOf(dbg, lite), lite = false, channel = "release"))
        assertEquals(dbg, UpdateCheck.pickApk(listOf(dbg, lite), lite = false, channel = "debug"))
        assertEquals(dbg, UpdateCheck.pickApk(listOf(dbg, lite), lite = false, channel = null))
        // и наоборот: один файл без debug, а выбран «для тестировщиков»
        assertEquals(rel, UpdateCheck.pickApk(listOf(rel, lite), lite = false, channel = "debug"))
    }

    @Test fun liteIgnoresChannelAndNeverTakesFullFile() {
        assertEquals(lite, UpdateCheck.pickApk(listOf(dbg, rel, lite), lite = true, channel = "release"))
        assertEquals(lite, UpdateCheck.pickApk(listOf(dbg, rel, lite), lite = true, channel = "debug"))
        assertEquals("", UpdateCheck.pickApk(listOf(dbg, rel), lite = true, channel = "debug"))
    }

    @Test fun noOwnFileGivesEmpty() {
        assertEquals("", UpdateCheck.pickApk(emptyList(), lite = false, channel = "release"))
        assertEquals("", UpdateCheck.pickApk(listOf(lite), lite = false, channel = "release"))
    }

    @Test fun debugInRepoPathIsNotDebugFile() {
        val u = "https://github.com/Visagik/phoenix-debug/releases/download/v1/phoenix-3.9.70.apk"
        assertFalse(UpdateCheck.isDebugApk(u))
        assertTrue(UpdateCheck.isDebugApk(dbg))
    }

    @Test fun bothVariantsOnlyForFullWithTwoFiles() {
        assertTrue(UpdateCheck.hasBothVariants(listOf(dbg, rel, lite), lite = false))
        assertFalse(UpdateCheck.hasBothVariants(listOf(dbg, lite), lite = false))
        assertFalse(UpdateCheck.hasBothVariants(listOf(rel, lite), lite = false))
        assertFalse(UpdateCheck.hasBothVariants(listOf(dbg, rel, lite), lite = true))
    }

    // ---- та же версия другим вариантом ----

    @Test fun sameVersionOtherVariantIsOfferedWhenBothFilesExist() {
        // установлена debug, выбрана «Обычная», в релизе оба файла
        assertTrue(UpdateCheck.sameVersionOffer("v3.9.70", "3.9.70", installedDebug = true, channel = "release", variantsBoth = true, lite = false))
        // установлена release, выбрана «Для тестировщиков»
        assertTrue(UpdateCheck.sameVersionOffer("v3.9.70", "3.9.70", installedDebug = false, channel = "debug", variantsBoth = true, lite = false))
    }

    @Test fun singleFullFileNeverOffersSameVersion() {
        // выпуск 3.9.69: один файл full (debug), у пользователя выбрано «Обычная»: бесконечного «обновления» на тот же файл быть не должно
        assertFalse(UpdateCheck.sameVersionOffer("v3.9.69", "3.9.69", installedDebug = true, channel = "release", variantsBoth = false, lite = false))
        val json = """{"tag_name":"v3.9.69","html_url":"https://github.com/Visagik/phoenix/releases/tag/v3.9.69","assets":[
            {"size":100,"digest":"sha256:${"a".repeat(64)}","browser_download_url":"${base.replace("v3.9.70", "v3.9.69")}phoenix-3.9.69-debug.apk"},
            {"size":90,"digest":"sha256:${"b".repeat(64)}","browser_download_url":"${base.replace("v3.9.70", "v3.9.69")}phoenix-lite-3.9.69-debug.apk"}]}"""
        val info = UpdateCheck.parse(json, lite = false, channel = "release")!!
        assertFalse(info.variantsBoth)
        assertTrue(info.apkUrl.endsWith("phoenix-3.9.69-debug.apk"))
        assertFalse(UpdateCheck.sameVersionOffer(info.tag, "3.9.69", installedDebug = true, channel = "release", variantsBoth = info.variantsBoth, lite = false))
    }

    @Test fun channelMatchingInstalledVariantOffersNothing() {
        assertFalse(UpdateCheck.sameVersionOffer("v3.9.70", "3.9.70", installedDebug = true, channel = "debug", variantsBoth = true, lite = false))
        assertFalse(UpdateCheck.sameVersionOffer("v3.9.70", "3.9.70", installedDebug = false, channel = "release", variantsBoth = true, lite = false))
    }

    @Test fun noOfferWithoutChoiceInLiteOrForOtherVersions() {
        assertFalse(UpdateCheck.sameVersionOffer("v3.9.70", "3.9.70", true, null, true, false))
        assertFalse(UpdateCheck.sameVersionOffer("v3.9.70", "3.9.70", true, "release", true, true))
        // версия новее или старее: это обычное обновление (или его нет), а не «тот же номер»
        assertFalse(UpdateCheck.sameVersionOffer("v3.9.71", "3.9.70", true, "release", true, false))
        assertFalse(UpdateCheck.sameVersionOffer("v3.9.69", "3.9.70", true, "release", true, false))
        assertFalse(UpdateCheck.sameVersionOffer("nightly", "3.9.70", true, "release", true, false))
    }

    @Test fun devBuildCountsAsSameNumber() {
        assertTrue(UpdateCheck.sameVersionOffer("v3.9.70", "3.9.70-dev", installedDebug = true, channel = "release", variantsBoth = true, lite = false))
    }

    @Test fun parseTakesFileOfChosenChannelAndItsChecksum() {
        val json = """{"tag_name":"v3.9.70","html_url":"https://github.com/Visagik/phoenix/releases/tag/v3.9.70","body":"Подпись: ${"c".repeat(64)}","assets":[
            {"size":111,"digest":"sha256:${"a".repeat(64)}","browser_download_url":"$dbg"},
            {"size":222,"digest":"sha256:${"b".repeat(64)}","browser_download_url":"$rel"},
            {"size":333,"digest":"sha256:${"d".repeat(64)}","browser_download_url":"$lite"}]}"""
        val r = UpdateCheck.parse(json, lite = false, channel = "release")!!
        assertEquals(rel, r.apkUrl); assertEquals(222L, r.apkSize); assertEquals("b".repeat(64), r.apkSha256); assertTrue(r.variantsBoth)
        val d = UpdateCheck.parse(json, lite = false, channel = "debug")!!
        assertEquals(dbg, d.apkUrl); assertEquals(111L, d.apkSize); assertEquals("a".repeat(64), d.apkSha256)
        val l = UpdateCheck.parse(json, lite = true, channel = "debug")!!
        assertEquals(lite, l.apkUrl); assertEquals(333L, l.apkSize); assertFalse(l.variantsBoth)
    }

    @Test fun backupAcceptsOnlyKnownChannels() {
        assertTrue(SettingsKeys.importValueOk("update_channel", "release"))
        assertTrue(SettingsKeys.importValueOk("update_channel", "debug"))
        assertFalse(SettingsKeys.importValueOk("update_channel", "beta"))
        assertFalse(SettingsKeys.importValueOk("update_channel", ""))
        assertTrue(SettingsKeys.COMMON.containsKey("update_channel"))
    }

    @Test fun parseSurvivesEscapedQuotesAndExtraFields() {
        val sha = "e".repeat(64)
        val json = """{"url":"https://api.github.com/x","tag_name":"v3.9.70","name":"Phoenix \"3.9.70\"","draft":false,"author":{"login":"x","tag_name":"fake"},
            "html_url":"https://github.com/Visagik/phoenix/releases/tag/v3.9.70","body":"Строка с \"кавычками\" и \\ слэшем\nПодпись: ${"a".repeat(64)}\nПодпись: ${"b".repeat(64)}",
            "assets":[{"id":1,"name":"phoenix-3.9.70-debug.apk","label":"say \"hi\" \"browser_download_url\": \"https://evil.example/x.apk\"","size":4096,"digest":"sha256:$sha",
            "uploader":{"login":"x"},"browser_download_url":"${base}phoenix-3.9.70-debug.apk","download_count":7},
            {"name":"notes.txt","browser_download_url":"${base}notes.txt","size":5}]}"""
        val r = UpdateCheck.parse(json, lite = false, channel = "release")!!
        assertEquals("v3.9.70", r.tag)
        assertEquals(dbg, r.apkUrl)
        assertEquals(4096L, r.apkSize)
        assertEquals(sha, r.apkSha256)
        assertTrue(r.notes.contains("\"кавычками\""))
        assertEquals(listOf("a".repeat(64), "b".repeat(64)), r.signingSet.toList())
        assertEquals("a".repeat(64), r.signingSha256)
    }

    @Test fun parseRejectsNotJsonAndNotRelease() {
        assertEquals(null, UpdateCheck.parse("не json", lite = false))
        assertEquals(null, UpdateCheck.parse("[]", lite = false))
        assertEquals(null, UpdateCheck.parse("{\"message\":\"Not Found\"}", lite = false))
        assertEquals(null, UpdateCheck.parse("{\"tag_name\":null}", lite = false))
    }

    @Test fun parseIgnoresForeignOrBrokenAssetFields() {
        val json = """{"tag_name":"v3.9.70","assets":[{"browser_download_url":"http://x/phoenix.apk","digest":"sha256:zz","size":"abc"},
            {"browser_download_url":"$rel","digest":"md5:1","size":"123"}]}"""
        val r = UpdateCheck.parse(json, lite = false, channel = "release")!!
        assertEquals(rel, r.apkUrl); assertEquals("", r.apkSha256); assertEquals(123L, r.apkSize)
    }

    // ---- выпуск из трёх файлов: что берёт приложение без выбора и с выбором ----

    private val three = """{"tag_name":"v3.9.70","html_url":"https://github.com/Visagik/phoenix/releases/tag/v3.9.70","assets":[
        {"size":111,"digest":"sha256:${"a".repeat(64)}","browser_download_url":"$rel"},
        {"size":222,"digest":"sha256:${"b".repeat(64)}","browser_download_url":"$dbg"},
        {"size":333,"digest":"sha256:${"c".repeat(64)}","browser_download_url":"$lite"}]}"""

    @Test fun noChoiceTakesPlainFileInThreeFileRelease() {
        val r = UpdateCheck.parse(three, lite = false, channel = null)!!
        assertEquals(rel, r.apkUrl); assertEquals(111L, r.apkSize); assertEquals("a".repeat(64), r.apkSha256)
    }

    @Test fun debugChannelTakesDebugFileInThreeFileRelease() {
        val r = UpdateCheck.parse(three, lite = false, channel = "debug")!!
        assertEquals(dbg, r.apkUrl); assertEquals(222L, r.apkSize); assertEquals("b".repeat(64), r.apkSha256)
    }

    @Test fun liteTakesLiteFileEvenWithDebugChannel() {
        for (ch in listOf(null, "release", "debug")) {
            val r = UpdateCheck.parse(three, lite = true, channel = ch)!!
            assertEquals(lite, r.apkUrl); assertEquals(333L, r.apkSize)
        }
    }

    @Test fun oldSingleFileReleaseIsTakenWhateverTheChannel() {
        // выпуск 3.9.69: один файл full (debug) и Lite
        val json = """{"tag_name":"v3.9.69","assets":[{"browser_download_url":"${base}phoenix-3.9.69-debug.apk"},{"browser_download_url":"${base}phoenix-lite-3.9.69-debug.apk"}]}"""
        for (ch in listOf(null, "release", "debug")) assertTrue(UpdateCheck.parse(json, lite = false, channel = ch)!!.apkUrl.endsWith("phoenix-3.9.69-debug.apk"))
    }
}

