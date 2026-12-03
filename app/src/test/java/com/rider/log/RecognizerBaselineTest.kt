package com.rider.log

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 배민 인식기 기준선. 규칙에 맞춰 만든 가짜 화면 글자를 순서대로 넣고 나온 기록을 비교한다.
 * (실제 화면 기록은 쓰지 않는다.) PR 3 이후에도 이 결과는 같아야 한다.
 */
class RecognizerBaselineTest {

    private class Rec : Recognizer.Sink {
        val out = ArrayList<String>()
        var t0 = 0L
        override fun autoEvent(type: String, ts: Long, store: String?, amount: Int?, note: String?, addr: String?) {
            out.add(listOf(type, (ts - t0).toString(), store, amount?.toString(), note, addr).joinToString("|"))
        }
        override fun autoEndShift() {
            out.add("END")
        }
    }

    private fun n(t: String) = Recognizer.N(null, t)
    private fun id(i: String, t: String = "") = Recognizer.N(i, t)

    private fun callCard(store: String, fare: String, sec: String, btn: String, drop: String?): List<Recognizer.N> {
        val l = arrayListOf(id("신규배차_카드"), n("배민1건"), n("픽업지"), n(store))
        if (drop != null) { l.add(n("전달지")); l.add(n(drop)) }
        l.addAll(listOf(n("배달료"), n(fare), n(sec), id("신규배차_수락버튼"), n(btn)))
        return l
    }

    private fun order(store: String, code: String, cta: List<Recognizer.N>, extra: List<Recognizer.N> = emptyList()) =
        listOf(n("가게명"), n(store), n("주문정보"), n(code), id("ai-mode-delivery-status-cta-button")) + cta + extra

    @Test
    fun 단건_수락부터_완료까지_그리고_시간초과_거절() {
        val r = Recognizer()
        val s = Rec()
        val t0 = 1_764_849_600_000L
        s.t0 = t0
        val seq: List<Pair<Long, List<Recognizer.N>>> = listOf(
            0L to callCard("가짜치킨", "3,500원", "25초", "수락", "가짜로 12"),
            3_000L to callCard("가짜치킨", "3,500원", "22초", "배차 수락됨", "가짜로 12"),
            60_000L to order("가짜치킨", "A1B2", listOf(n("가게 도착"))),
            180_000L to order("가짜치킨", "A1B2", listOf(n("픽업 완료")), listOf(n("조리완료"))),
            300_000L to order("가짜치킨", "A1B2", listOf(id("react-button-loading-progress-img"))),
            302_000L to order("가짜치킨", "A1B2", listOf(n("전달 완료"))),
            900_000L to listOf(n("배달완료"), n("배달료"), n("3,500원")),
            960_000L to callCard("가짜분식", "4,000원", "2초", "수락", null),
            975_000L to listOf(n("대기 중")),
            1_000_000L to listOf(id("운행종료팝업_확인버튼")),
            1_010_000L to listOf(id("start-work-button"))
        )
        for ((dt, nodes) in seq) r.onScreen(nodes, t0 + dt, s)

        val expected = listOf(
            "OFFER|0|가짜치킨|3500|배민1건|가짜로 12",
            "ACCEPT|3000|가짜치킨|3500|null|가짜로 12",
            "ARRIVE|180000|가짜치킨|null|A1B2|null",
            "READY|180000|가짜치킨|null|A1B2|null",
            "PICKUP|300000|가짜치킨|null|A1B2|null",
            "DELIVER|900000|가짜치킨|3500|A1B2|가짜로 12",
            "OFFER|960000|가짜분식|4000|배민1건|null",
            "REJECT|975000|가짜분식|null|시간초과|null",
            "END"
        )
        assertEquals(expected.joinToString("\n"), s.out.joinToString("\n"))
    }
}
