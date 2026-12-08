package com.rider.log

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** v113 배너 게이지 읽기·지인 게이지 오차 요약 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GaugeTest {
    private val dark = 0xFFE8590C.toInt()  // 진한 주황 (지난 시간)
    private val light = 0xFFFFC9A0.toInt() // 연한 주황

    private fun row(w: Int, cut: Int) = IntArray(w) { if (it < cut) dark else light }

    @Test
    fun 진한_쪽이_끝나는_지점이_지난_비율() {
        assertEquals(0.30, Gauge.ratio(row(1000, 300))!!, 0.01)
        assertEquals(0.75, Gauge.ratio(row(1000, 750))!!, 0.01)
    }

    @Test
    fun 오른쪽_아이콘은_빼고_잼() {
        val r = IntArray(1000) { if (it < 200) dark else if (it in 840..980) 0xFF7A2E00.toInt() else light }
        assertNull(Gauge.ratio(r))                       // 아이콘까지 훑으면 모양이 깨짐
        assertEquals(0.20, Gauge.ratio(r, 830)!!, 0.01)  // 아이콘 앞까지만
    }

    @Test
    fun 대비가_없거나_모양이_다르면_못_잼() {
        assertNull(Gauge.ratio(IntArray(1000) { light }))
        assertNull(Gauge.ratio(IntArray(1000) { if (it < 300) light else dark })) // 왼쪽이 연하면 게이지가 아님
    }

    @Test
    fun 지인_게이지_오차_요약() {
        fun ev(ts: Long, type: String, note: String) = JSONObject().put("ts", ts).put("type", type).put("note", note)
        val evs = JSONArray()
            .put(ev(0, "NOTIFY", "+2초"))                             // 게이지 시작 -2초
            .put(ev(10_000, "OFFER", "가짜 · 배민1건 #대기10초 #29초")) // 카드 시작 10-11 = -1초 → 오차 1초
            .put(ev(60_000, "NOTIFY", ""))                             // 추정(못 잼) → 비교 안 함
            .put(ev(65_000, "OFFER", "가짜 · 배민1건 #대기5초 #35초"))
            .put(ev(100_000, "NOTIFY", "+0초"))
            .put(ev(103_000, "OFFER", "가짜 · 배민1건 #대기3초 #34초")) // 카드 시작 97 → 오차 3초
        val g = Share.gaugeCheck(evs)
        assertEquals(2, g.getInt("n"))
        assertEquals(2.0, g.getDouble("err"), 0.001)
    }
}
