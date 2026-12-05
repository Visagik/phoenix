package com.phoenix.desktop

import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopAppVersionTest {
    @Test fun readsVersionLine() {
        assertEquals("3.9.69-dev", AppVersion.parse("# Phoenix\nversion=3.9.69-dev\n"))
        assertEquals("3.9.68", AppVersion.parse("version= 3.9.68 \r\n"))
    }

    @Test fun missingOrEmptyGivesUnknown() {
        assertEquals(AppVersion.UNKNOWN, AppVersion.parse(null))
        assertEquals(AppVersion.UNKNOWN, AppVersion.parse(""))
        assertEquals(AppVersion.UNKNOWN, AppVersion.parse("name=phoenix"))
        assertEquals(AppVersion.UNKNOWN, AppVersion.parse("version=\n"))
    }
}
