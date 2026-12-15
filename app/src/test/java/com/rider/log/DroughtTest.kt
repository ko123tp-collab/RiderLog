package com.rider.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 12/15 콜사는 운행 중 시간만: 일시 정지·퇴근을 끼면 끊고 다시 켠 시각부터 센다 */
class DroughtTest {
    private val M = 60_000L
    private fun ev(id: Long, min: Long, type: String) = Adventure.Ev(id, min * M, type, if (type == "DELIVER") 4000 else null)
    private fun sh(a: Long, b: Long?) = longArrayOf(a * M, b?.let { it * M } ?: Long.MAX_VALUE)

    @Test
    fun 운행_안에서_20분이면_돌파() {
        val evs = listOf(ev(1, 0, "ACCEPT"), ev(2, 5, "PICKUP"), ev(3, 10, "DELIVER"), ev(4, 30, "ACCEPT"))
        val b = Adventure.breaksOf(evs, listOf(sh(0, null)))
        assertEquals(1, b.size); assertEquals(20L, b[0].gapMin); assertEquals(3L, b[0].delId)
    }

    @Test
    fun 일시정지_30분_뒤_바로_잡으면_돌파_아님() {
        // 10분 완료 → 12분 일시 정지 → 42분 다시 켬 → 45분 수락: 운행 중 콜사 = 2분 + (끊김) 3분 → 다시 켠 뒤 3분
        val evs = listOf(ev(1, 0, "ACCEPT"), ev(2, 5, "PICKUP"), ev(3, 10, "DELIVER"), ev(4, 45, "ACCEPT"))
        assertEquals(0, Adventure.breaksOf(evs, listOf(sh(0, 12), sh(42, null))).size)
    }

    @Test
    fun 다시_켠_뒤_15분_넘게_콜없으면_그_시간만_돌파() {
        val evs = listOf(ev(1, 0, "ACCEPT"), ev(2, 5, "PICKUP"), ev(3, 10, "DELIVER"), ev(4, 80, "ACCEPT"))
        val b = Adventure.breaksOf(evs, listOf(sh(0, 12), sh(60, null)))
        assertEquals(1, b.size); assertEquals(20L, b[0].gapMin)
    }

    @Test
    fun 운행_밖_시각은_콜사_아님() {
        assertNull(Adventure.droughtStart(10 * M, 20 * M, listOf(sh(0, 12))))
        assertEquals(60 * M, Adventure.droughtStart(10 * M, 70 * M, listOf(sh(0, 12), sh(60, null))))
        assertEquals(10 * M, Adventure.droughtStart(10 * M, 30 * M, listOf(sh(0, null))))
    }

    @Test
    fun 들고_있는_주문이_있으면_콜사_아님() {
        val evs = listOf(ev(1, 0, "PICKUP"), ev(2, 1, "PICKUP"), ev(3, 10, "DELIVER"), ev(4, 40, "DELIVER"), ev(5, 41, "ACCEPT"))
        val b = Adventure.breaksOf(evs, listOf(sh(0, null)))
        assertEquals(0, b.size)
    }
}
