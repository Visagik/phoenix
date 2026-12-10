package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateInstallTest {
    @Test fun ordinaryUpdateNeedsHigherCode() {
        assertTrue(UpdateInstall.codeAllowed(84, 83, variantSwitch = false))
        assertFalse(UpdateInstall.codeAllowed(83, 83, variantSwitch = false))
    }

    @Test fun sameCodeWithoutVariantSwitchIsRefused() {
        assertFalse(UpdateInstall.codeAllowed(83, 83, variantSwitch = false))
        assertEquals("скачан тот же вариант, что уже установлен", UpdateInstall.refusal(83, 83))
    }

    @Test fun sameCodeWithVariantSwitchIsAllowed() {
        assertTrue(UpdateInstall.codeAllowed(83, 83, variantSwitch = true))
    }

    @Test fun lowerCodeIsAlwaysRefused() {
        assertFalse(UpdateInstall.codeAllowed(82, 83, variantSwitch = false))
        assertFalse(UpdateInstall.codeAllowed(82, 83, variantSwitch = true))
        assertEquals("в скачанном файле версия не новее установленной", UpdateInstall.refusal(82, 83))
    }

    @Test fun higherCodeIsAllowedWhateverTheVariant() {
        assertTrue(UpdateInstall.codeAllowed(84, 83, variantSwitch = true))
    }
}
