package com.rider.log

import org.junit.Assert.assertEquals
import org.junit.Test

/** 건수 모드 탑: 한 층 5건, 마지막 층만 남은 건수 (명세 2.7.3) */
class CountTowerTest {
    @Test
    fun 층수와_현재_층() {
        assertEquals(6, Adventure.Tower.count(30, 0).floors)
        assertEquals(7, Adventure.Tower.count(32, 0).floors)
        assertEquals(1, Adventure.Tower.count(3, 0).floors)
        assertEquals(1, Adventure.Tower.count(1, 0).floors)
        val t = Adventure.Tower.count(32, 30)
        assertEquals(6, t.cur); assertEquals(2L, t.toNext)
        assertEquals(5, Adventure.Tower.count(30, 29).cur)
        assertEquals(6, Adventure.Tower.count(30, 30).cur)
        assertEquals(2, Adventure.Tower.count(30, 40).sky)
        assertEquals(1L, Adventure.Tower.count(5, 4).toNext)
        assertEquals(0, Adventure.Tower.count(3, 2).cur)
    }

    @Test
    fun 금액_탑은_그대로() {
        val t = Adventure.Tower(95_000, 95_000, 52_000)
        assertEquals(10, t.floors); assertEquals(5, t.cur); assertEquals(8_000L, t.toNext)
    }
}
