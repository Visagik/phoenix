package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class SwitchTimingTest {
    @Test fun startTextShowsWaitOnlyWhenNoticeable() {
        assertEquals("начинаю (просит: проверка связи, ждал очереди 57 с)", SwitchTiming.startText("проверка связи", 57_400))
        assertEquals("начинаю (просит: проверка связи)", SwitchTiming.startText("проверка связи", 400))
        assertEquals("начинаю (просит: не указано)", SwitchTiming.startText("", 0))
    }

    @Test fun prepLineOnlyFromThreeSeconds() {
        assertNull(SwitchTiming.prepText(2_999, 10))
        assertEquals("подготовка 13 с (конфигов 8219)", SwitchTiming.prepText(13_000, 8219))
    }

    // метки — начала пяти этапов в мс от начала смены; конец последнего этапа — prepMs
    @Test fun prepLineWithStagesShortIsSilent() {
        assertNull(SwitchTiming.prepText(2_999, 10, listOf(0L, 500, 1_000, 1_500, 2_000)))
    }

    @Test fun prepLineWithStagesWritesLongOnes() {
        // загрузка 2 с, очередь 370 с, порядок 5 с; разнообразие и оценка по 0,2 с не пишутся
        val marks = listOf(0L, 2_000, 372_000, 377_000, 377_200)
        assertEquals(
            "подготовка 377 с (конфигов 6838; загрузка 2 с, очередь 370 с, порядок 5 с)",
            SwitchTiming.prepText(377_400, 6838, marks),
        )
    }

    @Test fun prepLineShowsTimeBeforeFirstMarkAsRest() {
        val marks = listOf(4_000L, 5_000, 6_000, 7_000, 7_100)
        assertEquals(
            "подготовка 20 с (конфигов 100; загрузка 1 с, очередь 1 с, порядок 1 с, оценка 12 с, прочее 4 с)",
            SwitchTiming.prepText(20_000, 100, marks),
        )
    }

    @Test fun prepLineWithoutMarksIsAllRest() {
        assertEquals("подготовка 7 с (конфигов 5; прочее 7 с)", SwitchTiming.prepText(7_000, 5, emptyList()))
    }

    @Test fun evaluationStageWrittenFromOneSecondOnly() {
        val marks = listOf(0L, 100, 200, 300, 400)
        assertEquals("подготовка 3 с (конфигов 7; оценка 3 с)", SwitchTiming.prepText(3_400, 7, marks))
        // оценка 0,2 с: этап не пишется; остальные тоже короче секунды, «прочего» нет
        assertEquals("подготовка 3 с (конфигов 7)", SwitchTiming.prepText(3_000, 7, listOf(0L, 900, 1_800, 2_700, 2_800)))
    }

    @Test fun hangInEvaluationIsNotRest() {
        val marks = listOf(0L, 100, 200, 300, 400)
        val line = SwitchTiming.prepText(300_400, 6838, marks)
        assertEquals("подготовка 300 с (конфигов 6838; оценка 300 с)", line)
        assertFalse(line!!.contains("прочее"))
    }

    @Test fun textSkipsSmallParts() {
        assertEquals("подготовка 13 с, поиск 51 с, всего 64 с", SwitchTiming.text(13_000, 51_000))
        assertEquals("поиск 20 с, всего 20 с", SwitchTiming.text(300, 20_000))
        assertEquals("всего 0 с", SwitchTiming.text(0, 0))
    }
}
