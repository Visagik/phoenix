package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Step40NewSourcesTest {
    private val newBlack = listOf(
        "https://hub.mos.ru/rkp/sub-roskompozor/raw/main/bl",
        "https://hub.mos.ru/kfwl/auto/raw/main/bl",
        "https://raw.githubusercontent.com/svinakraft-maker/FlareFeed/main/public/ru.txt",
        "https://raw.githubusercontent.com/rvvg/proxy-subs/main/subs/all.txt",
    )
    private val newWhite = "https://hub.mos.ru/rkp/sub-roskompozor/raw/main/wl"

    @Test fun newLinksArePresent() {
        newBlack.forEach { assertTrue(it, it in DefaultSources.BLACK) }
        assertTrue(newWhite in DefaultSources.WHITE)
    }

    @Test fun newLinksAreNotLowTrust() {
        (newBlack + newWhite).forEach { assertFalse(it, DefaultSources.isLowTrust(it)) }
    }

    @Test fun noDuplicatesInEitherList() {
        assertEquals(DefaultSources.BLACK.size, DefaultSources.BLACK.toSet().size)
        assertEquals(DefaultSources.WHITE.size, DefaultSources.WHITE.toSet().size)
    }

    @Test fun whiteRoskomposorIsFirstAmongRussianHosts() {
        val russian = listOf("gitverse.ru", "hub.mos.ru", "gitflic.ru")
        val first = DefaultSources.WHITE.first { u -> russian.any { u.contains("//$it/") } }
        assertEquals(newWhite, first)
    }
}
