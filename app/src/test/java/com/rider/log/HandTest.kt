package com.rider.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 12/23 가는 길에 미리 수락한 콜이 있으면 완료 뒤에도 손이 빈 게 아니다 */
class HandTest {
    private val M = 60_000L
    private fun acc(min: Long, note: String?) = Hand.E(min * M, "ACCEPT", null, note)
    private fun pick(min: Long, store: String?) = Hand.E(min * M, "PICKUP", store)

    @Test
    fun 배달_가는_길에_수락한_콜은_들고_있는_것() {
        // A 수락·픽업 → 가는 길에 B 수락 → A 완료(20분)
        val evs = listOf(acc(0, "가"), pick(5, "가"), acc(15, "나"))
        assertTrue(Hand.pendingAccept(evs, 20 * M, 25 * M))
        assertFalse(Hand.pendingAccept(evs + pick(27, "나"), 40 * M, 45 * M))
    }

    @Test
    fun 두_콜을_받고_먼저_것만_픽업해도_남은_콜을_앎() {
        assertTrue(Hand.pendingAccept(listOf(acc(0, "가"), acc(1, "나"), pick(5, "가")), 10 * M, 15 * M))
        assertTrue(Hand.pendingAccept(listOf(acc(0, "가 · 묶음:가|나"), pick(5, "나")), 10 * M, 15 * M))
    }

    @Test
    fun 한_가게_두_건_픽업이_다른_콜을_지우지_않음() {
        assertTrue(Hand.pendingAccept(listOf(acc(0, "가"), acc(1, "나"), pick(5, "가"), pick(6, "가")), 10 * M, 15 * M))
    }

    @Test
    fun 이름을_몰라도_순서로_짝지음() {
        assertFalse(Hand.pendingAccept(listOf(acc(0, null), pick(5, "가")), 10 * M, 15 * M))
        assertFalse(Hand.pendingAccept(listOf(acc(0, "옛 이름"), pick(5, "바꾼 이름")), 10 * M, 15 * M))
    }

    @Test
    fun 한_시간_넘게_픽업이_없으면_취소로_봄() {
        val evs = listOf(acc(0, "가"))
        assertTrue(Hand.pendingAccept(evs, 10 * M, 59 * M))
        assertFalse(Hand.pendingAccept(evs, 10 * M, 60 * M))
    }

    @Test
    fun 묶음이_남으면_들고_있고_취소된_픽업은_90분_뒤_잊음() {
        val del = Hand.E(10 * M, "DELIVER", "가")
        val evs = listOf(pick(4, "가"), pick(5, "나"), del)
        assertTrue(Hand.carrying(evs, 10 * M, 20 * M))
        assertFalse(Hand.carrying(evs, 10 * M, 95 * M))
        assertFalse(Hand.carrying(listOf(pick(4, "가"), del), 10 * M, 20 * M))
    }

    @Test
    fun 콜사_안내와_돌파에도_적용() {
        fun x(id: Long, min: Long, type: String, store: String? = null, note: String? = null) = Experiment.Ev(id, min * M, type, store, note)
        val held = listOf(x(1, 0, "ACCEPT", null, "가"), x(2, 5, "PICKUP", "가"), x(3, 8, "ACCEPT", null, "나"), x(4, 10, "DELIVER"))
        assertNull(Experiment.startOf(held, 0, 16 * M))
        assertNotNull(Experiment.startOf(held.filter { it.id != 3L }, 0, 16 * M))
        fun a(id: Long, min: Long, type: String, store: String? = null, note: String? = null) = Adventure.Ev(id, min * M, type, null, store, note)
        val evs = listOf(a(1, 0, "ACCEPT", null, "가"), a(2, 5, "PICKUP", "가"), a(3, 8, "ACCEPT", null, "나"), a(4, 10, "DELIVER"), a(5, 30, "ARRIVE", "나"))
        assertEquals(0, Adventure.breaksOf(evs, listOf(longArrayOf(0, Long.MAX_VALUE))).size)
    }
}
