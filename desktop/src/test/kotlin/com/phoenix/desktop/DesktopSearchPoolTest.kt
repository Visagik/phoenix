package com.phoenix.desktop

import android.content.Context
import com.phoenix.app.ConfigIdentity
import com.phoenix.app.Mode
import com.phoenix.app.NetHooks
import com.phoenix.app.SearchPool
import com.phoenix.app.Storage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Очередь поиска (`SearchPool`) на двух режимах во временной папке. Лежит в десктопе, а не в app/src/test: ей нужен `Context` с
 * папкой данных, а в Gradle-тестах приложения настоящий `Context` из android.jar создать нельзя (здесь его заменяет заглушка).
 */
class DesktopSearchPoolTest {
    private fun link(name: String, host: String) =
        "vless://11111111-1111-1111-1111-111111111111@$host:443?encryption=none&security=tls&sni=$host&type=tcp#$name"

    private fun put(storage: Storage, vararg links: String) {
        val dir = File(storage.base, "2026-12-01").also { it.mkdirs() }
        File(dir, Storage.ENRICHED_NAME).writeText(links.joinToString("\n") + "\n")
    }

    private val ownLinks = listOf(link("own-alpha", "a1.example.com"), link("own-bravo", "a2.example.com"))
    // второй чужой конфиг — тот же сервер, что «own-alpha» (то же имя и протокол, другой хост): по identity он повтор
    private val foreignLinks = listOf(link("foreign-one", "f1.example.com"), link("own-alpha", "f2.example.com"))

    private fun withStorages(body: (Context, Storage, Storage) -> Unit) {
        val root = java.nio.file.Files.createTempDirectory("phx-pool").toFile()
        val prev = NetHooks.label
        NetHooks.label = { "test" }
        try {
            val ctx = Context(root)
            val own = Storage(ctx, Mode.BLACKLIST)
            val foreign = Storage(ctx, Mode.WHITELIST)
            put(own, *ownLinks.toTypedArray())
            put(foreign, *foreignLinks.toTypedArray())
            body(ctx, own, foreign)
        } finally {
            NetHooks.label = prev
            root.deleteRecursively()
        }
    }

    private fun ids(links: List<String>) = links.map { ConfigIdentity.key(it) }

    @Test
    fun buildWithoutForeignReturnsOnlyOwnMode() = withStorages { ctx, own, _ ->
        val pool = SearchPool.build(ctx, own, withForeign = false)
        assertEquals(ids(ownLinks).toSet(), pool.map { it.identity }.toSet())
        assertTrue(pool.none { it.foreign })
    }

    @Test
    fun buildWithForeignPutsOwnFirstAndMarksForeign() = withStorages { ctx, own, _ ->
        val pool = SearchPool.build(ctx, own, withForeign = true)
        val ownIds = ids(ownLinks).toSet()
        val head = pool.take(ownLinks.size)
        assertEquals(ownIds, head.map { it.identity }.toSet())
        assertTrue(head.none { it.foreign })
        val tail = pool.drop(ownLinks.size)
        assertEquals(listOf(ConfigIdentity.key(foreignLinks[0])), tail.map { it.identity })
        assertTrue(tail.all { it.foreign })
    }

    @Test
    fun buildHasNoRepeatsByIdentity() = withStorages { ctx, own, _ ->
        val pool = SearchPool.build(ctx, own, withForeign = true)
        assertEquals(pool.size, pool.map { it.identity }.toSet().size)
        // «own-alpha» есть и у своего режима, и у чужого: остаётся один раз, и это своя запись
        val alpha = pool.filter { it.identity == ConfigIdentity.key(ownLinks[0]) }
        assertEquals(1, alpha.size)
        assertFalse(alpha[0].foreign)
    }

    @Test
    fun groupsPutOwnModeFirst() = withStorages { ctx, own, _ ->
        val groups = SearchPool.groups(ctx, own, withForeign = true)
        assertEquals(Mode.BLACKLIST, groups[0].first.mode)
        assertEquals(ids(ownLinks).toSet(), groups[0].second.map { it.identity }.toSet())
        assertEquals(listOf(Mode.BLACKLIST, Mode.WHITELIST), groups.map { it.first.mode })
        assertEquals(1, SearchPool.groups(ctx, own, withForeign = false).size)
    }
}
