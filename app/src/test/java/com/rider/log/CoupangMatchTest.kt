package com.rider.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 쿠팡: 같은 가게 2건(같은 금액)의 완료가 연달아 와도 둘 다, 맞는 번호로 기록되는지 (가짜 화면) */
class CoupangMatchTest {
    private class Rec : Recognizer.Sink {
        val out = ArrayList<String>()
        override fun autoEvent(type: String, ts: Long, store: String?, amount: Int?, note: String?, addr: String?) {
            out.add("$type|$store|$amount|$note")
        }
        override fun autoEndShift() {}
    }

    private fun s(vararg t: String) = t.map { Recognizer.N(null, it) }

    @Test
    fun 같은_가게_같은_금액_연속_완료() {
        val r = CoupangRecognizer()
        val k = Rec()
        var t = 1_764_849_600_000L
        for (c in listOf("111111", "222222")) {
            r.onScreen(s("픽업", c, "가짜국밥", "매장 도착"), t, k); t += 60_000
            r.onScreen(s("픽업", c, "가짜국밥", "밀어서 픽업 완료"), t, k); t += 60_000
        }
        r.onScreen(s("고객님께 배달중", "111111"), t, k); t += 10_000
        r.onScreen(s("고객님께 배달중", "222222"), t, k); t += 300_000
        r.onScreen(s("가짜국밥 배달 완료\n3,000원"), t, k); t += 30_000
        r.onScreen(s("가짜국밥 배달 완료\n3,000원"), t, k)
        assertEquals(
            listOf(
                "ARRIVE|가짜국밥|null|111111", "ARRIVE|가짜국밥|null|222222",
                "PICKUP|가짜국밥|null|111111", "PICKUP|가짜국밥|null|222222",
                "DELIVER|가짜국밥|3000|222222", "DELIVER|가짜국밥|3000|111111"
            ).joinToString("\n"),
            k.out.joinToString("\n")
        )
    }

    @Test
    fun 주문번호_꺼내기() {
        assertEquals("A1B2", Db.orderCode("A1B2"))
        assertEquals("123456", Db.orderCode("123456"))
        assertEquals("12AB34", Db.orderCode("12AB34 · 추정"))
        assertNull(Db.orderCode("ABCDEF"))
        assertNull(Db.orderCode("가짜가게 · 배민"))
        assertNull(Db.orderCode(null))
    }
}
