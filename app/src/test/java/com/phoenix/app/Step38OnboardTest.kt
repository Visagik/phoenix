package com.phoenix.app

import com.phoenix.app.Onboarding.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Шаг 38: карточки «Цели» и итог первого запуска. */
class Step38OnboardTest {
    private fun env(servers: Boolean = false, inProgress: Boolean = false, vpn: Boolean = true, battery: Boolean = true, exact: Boolean = true, notif: Boolean = true) =
        Onboarding.Env(vpn, true, notif, battery, true, exact, false, false, servers, true, false, true, inProgress)

    @Test fun targetsCardGoesAfterServersBeforeChannel() {
        val all = Step.entries
        assertTrue(all.indexOf(Step.SERVERS) < all.indexOf(Step.TARGETS))
        assertTrue(all.indexOf(Step.TARGETS) < all.indexOf(Step.CHANNEL))
        assertTrue(all.indexOf(Step.CHANNEL) < all.indexOf(Step.TIPS))
    }

    @Test fun thoseWhoFinishedVersion3SeeOnlyTargets() {
        assertEquals(listOf(Step.TARGETS), Onboarding.steps(3, env(servers = true)))
    }

    @Test fun targetsCardIsNeverSatisfiedButSkippingMarksPassed() {
        assertFalse(Onboarding.satisfied(Step.TARGETS, env()))
        assertTrue(Onboarding.steps(Onboarding.VERSION, env()).isEmpty())
    }

    @Test fun onboardingInProgressIsNotCancelledByDownloadedServers() {
        assertTrue(Onboarding.steps(0, env(servers = true)).isEmpty())
        val steps = Onboarding.steps(0, env(servers = true, inProgress = true))
        assertTrue(Step.SERVERS in steps)
        assertTrue(Step.TARGETS in steps)
    }

    @Test fun targetChoicesAreExistingServicesOnly() {
        val ids = OnboardTargets.ALL.map { it.id }
        assertEquals(listOf("telegram", "youtube", "ai", "discord"), ids)
        OnboardTargets.ALL.flatMap { it.apps }.forEach { (pkg, _) ->
            assertTrue(pkg, KnownApps.urlOrDefault(pkg).startsWith("https://"))
        }
        assertTrue(OnboardTargets.visible(true).isEmpty())
        assertEquals(4, OnboardTargets.visible(false).size)
    }

    @Test fun headlineDeclension() {
        assertEquals("Найдено 1 живой сервер", OnboardResult.headline(1))
        assertEquals("Найдено 3 живых сервера", OnboardResult.headline(3))
        assertEquals("Найдено 5 живых серверов", OnboardResult.headline(5))
        assertEquals("Найдено 11 живых серверов", OnboardResult.headline(11))
        assertEquals("Найдено 22 живых сервера", OnboardResult.headline(22))
    }

    @Test fun perTargetAndProgressLines() {
        assertEquals("Telegram: 7, YouTube: 3", OnboardResult.perTarget(listOf("Telegram" to 7, "YouTube" to 3)))
        assertEquals("", OnboardResult.perTarget(emptyList()))
        assertEquals("скачано 12 источников · проверено 340 · живых 9", OnboardResult.progress(12, 340, 9))
    }

    @Test fun onboardMetricLine() {
        assertEquals("ONBOARD: от первой карточки до первого подключения 95 с", OnboardResult.line(1_000L, 96_000L))
        assertNull(OnboardResult.line(0L, 5_000L))
        assertNull(OnboardResult.line(9_000L, 5_000L))
    }

    @Test fun finalCardOnlyForFullFirstRun() {
        assertTrue(OnboardResult.showFinal(listOf(Step.WELCOME, Step.TIPS)))
        assertTrue(OnboardResult.showFinal(listOf(Step.SERVERS, Step.TARGETS)))
        assertFalse(OnboardResult.showFinal(listOf(Step.TARGETS)))
    }

    @Test fun finalStates() {
        assertEquals(OnboardResult.FinalState.READY, OnboardResult.finalState(4, false, false))
        assertEquals(OnboardResult.FinalState.SEARCHING, OnboardResult.finalState(0, true, false))
        assertEquals(OnboardResult.FinalState.FAILED, OnboardResult.finalState(0, false, true))
    }

    @Test fun serversCardStates() {
        assertEquals(OnboardCollect.Card.PROGRESS, OnboardCollect.card(true, "", 0, false))
        assertEquals(OnboardCollect.Card.RETRY, OnboardCollect.card(false, "нет сети", 0, false))
        assertEquals(OnboardCollect.Card.DONE, OnboardCollect.card(false, "", 3, true))
        assertEquals("нет сети", OnboardCollect.reason("Нет сети"))
    }
}
