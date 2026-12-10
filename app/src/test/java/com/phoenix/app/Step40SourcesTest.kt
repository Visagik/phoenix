package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Шаг 40: имена источников; очередь по хосту (429). */
class Step40SourcesTest {
    @Test fun gitverseNamesKeepOwnerRepoFile() {
        assertEquals("gitverse.ru/ownerA/repoA/list", SourceStats.shortName("https://gitverse.ru/api/repos/ownerA/repoA/raw/branch/main/list.txt"))
        assertEquals("gitverse.ru/ownerA/repoA/all", SourceStats.shortName("https://gitverse.ru/api/repos/ownerA/repoA/raw/all.txt"))
    }

    @Test fun hubMosGitflicGitlabGithub() {
        assertEquals("hub.mos.ru/rkp/sub-roskompozor/bl", SourceStats.shortName("https://hub.mos.ru/rkp/sub-roskompozor/raw/main/bl"))
        assertEquals("hub.mos.ru/kfwl/auto/bl", SourceStats.shortName("https://hub.mos.ru/kfwl/auto/raw/main/bl"))
        assertEquals("gitflic.ru/own/rep/sub", SourceStats.shortName("https://gitflic.ru/project/own/rep/blob/raw?file=sub.txt"))
        assertEquals("gitlab.com/own/rep/nodes", SourceStats.shortName("https://gitlab.com/own/rep/-/raw/main/nodes.yaml"))
        assertEquals("raw.githubusercontent.com/rvvg/proxy-subs/all", SourceStats.shortName("https://raw.githubusercontent.com/rvvg/proxy-subs/main/subs/all.txt"))
    }

    @Test fun fileQueryValueIsTheFileName() {
        assertEquals("gitflic.ru/own/rep/black", SourceStats.shortName("https://gitflic.ru/project/own/rep/blob/raw?file=lists/black.txt&inline=false"))
    }

    @Test fun secretsStayOutOfNames() {
        val n = SourceStats.shortName("https://your-durev.com/sub/Abc123SECRETkey9999")
        assertFalse(n.contains("SECRET"))
        assertEquals("hub.mos.ru", SourceStats.shortName("https://hub.mos.ru/Abc123SECRETkey9999xx/repo/raw/main/bl").substringBefore('/').let { it })
        assertFalse(SourceStats.shortName("https://hub.mos.ru/Abc123SECRETkey9999xx/repo/raw/main/bl").contains("SECRET"))
    }

    @Test fun fiveGitverseSourcesAreDistinct() {
        val urls = (1..5).map { "https://gitverse.ru/api/repos/o$it/r$it/raw/branch/main/f.txt" }
        val names = SourceStats.shortNames(urls)
        assertEquals(5, names.values.toSet().size)
    }

    @Test fun twoFilesOfOneRepoAreDistinct() {
        val a = "https://hub.mos.ru/akelladejavu/lists/raw/main/bl"
        val b = "https://hub.mos.ru/akelladejavu/lists/raw/main/wl"
        val n = SourceStats.shortNames(listOf(a, b))
        assertEquals("hub.mos.ru/akelladejavu/lists/bl", n[a])
        assertEquals("hub.mos.ru/akelladejavu/lists/wl", n[b])
    }

    @Test fun collidingNamesGetMorePathThenNumber() {
        val a = "https://hub.mos.ru/o/r/raw/main/dir1/bl"
        val b = "https://hub.mos.ru/o/r/raw/main/dir2/bl"
        val n = SourceStats.shortNames(listOf(a, b))
        assertTrue(n.getValue(a) != n.getValue(b))
        val same = SourceStats.shortNames(listOf("https://hub.mos.ru/o/r/raw/main/bl", "https://hub.mos.ru/o/r/raw/dev/bl"))
        assertEquals(2, same.values.toSet().size)
    }

    @Test fun hostQueueSerializesRequestsWithGap() {
        // 5 запросов к gitverse по 1 с: по одному за раз, пауза 1,5 с; другой хост идёт параллельно
        val reqs = (1..5).map { "gitverse.ru" to 1_000L } + listOf("hub.mos.ru" to 1_000L)
        val starts = HostPacing.schedule(reqs)
        assertEquals(listOf(0L, 2_500L, 5_000L, 7_500L, 10_000L, 0L), starts)
    }

    @Test fun pausesOnlyAsNeeded() {
        assertEquals(0L, HostPacing.delayMs(0L, 10_000L))
        assertEquals(1_000L, HostPacing.delayMs(10_000L, 10_500L))
        assertEquals(0L, HostPacing.delayMs(10_000L, 12_000L))
    }

    @Test fun retryAfterParsing() {
        assertEquals(7_000L, HostPacing.retryAfterMs("7"))
        assertEquals(5_000L, HostPacing.retryAfterMs(null))
        assertEquals(5_000L, HostPacing.retryAfterMs("Wed, 21 Oct 2026 07:28:00 GMT"))
        assertEquals(HostPacing.MAX_RETRY_MS, HostPacing.retryAfterMs("999"))
        assertEquals(1_000L, HostPacing.retryAfterMs("0"))
    }

    @Test fun gitverseIsPacedAndSubdomainsMatch() {
        assertTrue(HostPacing.matches(HostPacing.hostOf("https://gitverse.ru/api/x"), HostPacing.PACED_HOSTS))
        assertTrue(HostPacing.matches("www.gitverse.ru", HostPacing.PACED_HOSTS))
        assertFalse(HostPacing.matches("notgitverse.ru", HostPacing.PACED_HOSTS))
    }
}
