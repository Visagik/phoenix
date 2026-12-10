package com.phoenix.app

import com.phoenix.app.Onboarding.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingTest {
    private fun env(
        vpn: Boolean = false, notifRel: Boolean = true, notif: Boolean = false, battery: Boolean = false,
        exactRel: Boolean = true, exact: Boolean = false, autoRel: Boolean = false, auto: Boolean = false, servers: Boolean = false, usage: Boolean = true,
    ) = Onboarding.Env(vpn, notifRel, notif, battery, exactRel, exact, autoRel, auto, servers, usage)

    @Test fun freshPhoneGetsEverythingExceptAutostartOnPlainAndroid() {
        assertEquals(
            listOf(Step.WELCOME, Step.VPN, Step.NOTIFICATIONS, Step.BACKGROUND, Step.ALARMS, Step.SERVERS, Step.TARGETS, Step.TIPS),
            Onboarding.steps(0, env()),
        )
    }

    @Test fun autostartOnlyOnOemPhones() {
        assertTrue(Step.AUTOSTART in Onboarding.steps(0, env(autoRel = true)))
        assertTrue(Step.AUTOSTART !in Onboarding.steps(0, env(autoRel = false)))
    }

    @Test fun grantedRightsAreSkipped() {
        val s = Onboarding.steps(0, env(vpn = true, notif = true, battery = true, exact = true))
        assertEquals(listOf(Step.WELCOME, Step.SERVERS, Step.TARGETS, Step.TIPS), s)
    }

    @Test fun oldAndroidSkipsNotificationsAndAlarms() {
        val s = Onboarding.steps(0, env(notifRel = false, exactRel = false))
        assertTrue(Step.NOTIFICATIONS !in s && Step.ALARMS !in s)
    }

    @Test fun passedVersionShowsNothing() {
        assertEquals(emptyList<Step>(), Onboarding.steps(Onboarding.VERSION, env()))
    }

    @Test fun existingUserWithServersIsNotInterrupted() {
        assertEquals(emptyList<Step>(), Onboarding.steps(0, env(servers = true)))
    }

    @Test fun nothingToAskMeansNoOnboarding() {
        assertEquals(emptyList<Step>(), Onboarding.steps(0, env(vpn = true, notif = true, battery = true, exact = true, servers = true)))
    }

    @Test fun forcedRunIgnoresSavedVersionButStillSkipsGranted() {
        val s = Onboarding.steps(Onboarding.VERSION, env(vpn = true, notif = true, battery = true, exact = true, servers = true), force = true)
        assertEquals(listOf(Step.WELCOME, Step.TARGETS, Step.TIPS), s)
    }

    @Test fun welcomeIsNeverSatisfied() {
        assertTrue(!Onboarding.satisfied(Step.WELCOME, env(vpn = true, notif = true, battery = true, exact = true, servers = true)))
    }

    @Test fun userWhoPassedVersionOneSeesOnlyTips() {
        assertEquals(listOf(Step.TARGETS, Step.TIPS), Onboarding.steps(1, env()))
        assertEquals(listOf(Step.TARGETS, Step.TIPS), Onboarding.steps(1, env(vpn = true, notif = true, battery = true, exact = true, servers = true)))
    }

    @Test fun tipsAreNeverSatisfiedAndLast() {
        assertTrue(!Onboarding.satisfied(Step.TIPS, env(vpn = true, notif = true, battery = true, exact = true, servers = true)))
        assertEquals(Step.TIPS, Onboarding.steps(0, env()).last())
    }

    @Test fun usageAccessStepComesBeforeServersAndIsSkippedWhenGranted() {
        assertEquals(
            listOf(Step.WELCOME, Step.VPN, Step.NOTIFICATIONS, Step.BACKGROUND, Step.ALARMS, Step.USAGE, Step.SERVERS, Step.TARGETS, Step.TIPS),
            Onboarding.steps(0, env(usage = false)),
        )
        assertTrue(Step.USAGE !in Onboarding.steps(0, env(usage = true)))
    }

    @Test fun userWhoPassedVersionOneSeesUsageAndTipsWhenAccessMissing() {
        assertEquals(listOf(Step.USAGE, Step.TARGETS, Step.TIPS), Onboarding.steps(1, env(vpn = true, notif = true, battery = true, exact = true, servers = true, usage = false)))
    }

    @Test fun channelCardIsTheOnlyNewStepForThoseWhoPassedVersionTwo() {
        assertEquals(listOf(Step.TARGETS, Step.CHANNEL), Onboarding.steps(2, Onboarding.Env(true, true, true, true, true, true, false, false, true, usageGranted = true, lite = false, channelChosen = false)))
    }

    @Test fun channelCardIsNotShownInLiteOrOnceChosen() {
        assertEquals(listOf(Step.TARGETS), Onboarding.steps(2, Onboarding.Env(true, true, true, true, true, true, false, false, true, usageGranted = true, lite = true, channelChosen = false)))
        assertEquals(listOf(Step.TARGETS), Onboarding.steps(2, Onboarding.Env(true, true, true, true, true, true, false, false, true, usageGranted = true, lite = false, channelChosen = true)))
        assertTrue(Onboarding.satisfied(Step.CHANNEL, Onboarding.Env(false, false, false, false, false, false, false, false, false, lite = true, channelChosen = false)))
        assertTrue(!Onboarding.satisfied(Step.CHANNEL, Onboarding.Env(false, false, false, false, false, false, false, false, false, lite = false, channelChosen = false)))
    }

    @Test fun channelCardComesBeforeTips() {
        val s = Onboarding.steps(0, Onboarding.Env(false, true, false, false, true, false, false, false, false, channelChosen = false))
        assertEquals(listOf(Step.TIPS), s.takeLast(1))
        assertEquals(Step.CHANNEL, s[s.size - 2])
        assertEquals(Step.TARGETS, s[s.size - 3])
    }
}
