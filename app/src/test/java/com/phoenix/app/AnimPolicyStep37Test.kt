package com.phoenix.app

class AnimPolicyStep37Test {
    @org.junit.Test fun glowAndMarqueeAreFinite() {
        org.junit.Assert.assertTrue(AnimPolicy.GLOW_FLASHES in 1..5)
        org.junit.Assert.assertEquals(AnimPolicy.MARQUEE_PASSES, AnimPolicy.marqueePasses(true))
        org.junit.Assert.assertEquals(0, AnimPolicy.marqueePasses(false)) // «Анимации» выключены: строка стоит
        org.junit.Assert.assertTrue(AnimPolicy.marqueePasses(true) < Int.MAX_VALUE)
    }
}
