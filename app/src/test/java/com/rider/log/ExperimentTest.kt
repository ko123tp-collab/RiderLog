package com.rider.log

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 12/17 실험 퀘스트: 외곽 콜사 감지(완료 뒤 5분 무수락, 손이 빈 상태), A/B 후보(10분 안), 따름 판정 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExperimentTest {
    private val M = 60_000L
    private fun ev(id: Long, min: Long, type: String) = Experiment.Ev(id, min * M, type)

    @Test
    fun 완료_뒤_5분_무수락이면_시작() {
        val evs = listOf(ev(1, 0, "ACCEPT"), ev(2, 5, "PICKUP"), ev(3, 10, "DELIVER"))
        assertNull(Experiment.startOf(evs, 0, 14 * M))
        val s = Experiment.startOf(evs, 0, 15 * M)
        assertNotNull(s); assertEquals(3L, s!!.first.id); assertEquals(15 * M, s.second)
    }

    @Test
    fun 수락했거나_묶음이_남아_있으면_아님() {
        assertNull(Experiment.startOf(listOf(ev(1, 0, "ACCEPT"), ev(2, 5, "PICKUP"), ev(3, 10, "DELIVER"), ev(4, 12, "ACCEPT")), 0, 20 * M))
        // 픽업 2건 중 1건만 완료 → 아직 들고 있음
        assertNull(Experiment.startOf(listOf(ev(1, 0, "ACCEPT"), ev(2, 5, "PICKUP"), ev(3, 6, "PICKUP"), ev(4, 10, "DELIVER")), 0, 20 * M))
    }

    @Test
    fun 운행을_다시_켜면_켠_시각부터_5분() {
        val evs = listOf(ev(1, 0, "ACCEPT"), ev(2, 5, "PICKUP"), ev(3, 10, "DELIVER"))
        assertNull(Experiment.startOf(evs, 30 * M, 33 * M))
        assertEquals(35 * M, Experiment.startOf(evs, 30 * M, 35 * M)!!.second)
    }

    private fun cand(lat: Double, lng: Double, dong: String, hourCount: Int, hour: Int = 12) =
        Experiment.Cand(lat, lng, dong, null, IntArray(24).also { it[hour] = hourCount }, IntArray(24))

    @Test
    fun A는_가장_가까운_곳_B는_콜이_가장_많던_곳() {
        val here = doubleArrayOf(37.4836, 126.9945)
        val near = cand(37.4870, 126.9990, "방배본동", 1)      // 약 0.6km
        val busy = cand(37.4920, 127.0080, "서초3동", 9)       // 약 1.5km
        val far = cand(37.5300, 127.0500, "신사동", 50)        // 10분 넘음 → 후보 아님
        val ch = Experiment.choose(listOf(near, busy, far), here[0], here[1], 5.0, false, 12)
        assertTrue(ch.a!!.cand === near)
        assertTrue(ch.b!!.cand === busy)
        assertFalse(ch.single)
        // 후보가 하나면 단일 후보
        assertTrue(Experiment.choose(listOf(near), here[0], here[1], 5.0, false, 12).single)
        // 10분 안 후보가 없으면 둘 다 없음
        assertNull(Experiment.choose(listOf(far), here[0], here[1], 5.0, false, 12).a)
    }

    @Test
    fun 이동_시간은_직선x13_나누기_평균속도() {
        // 1,000m × 1.3 ÷ 5m/s = 260초 → 5분(올림)
        val c = cand(37.4836 + 1000.0 / 111_195.0, 126.9945, "x", 0)
        assertEquals(5, Experiment.travelMin(37.4836, 126.9945, c, 5.0))
    }

    @Test
    fun 따름은_절반_이상_줄거나_500m_안() {
        assertTrue(Experiment.followed(2000.0, 999.0))
        assertTrue(Experiment.followed(800.0, 450.0))
        assertFalse(Experiment.followed(2000.0, 1200.0))
    }

    @Test
    fun 분류에_없는_동은_외곽() {
        val e = JSONObject("""{"dongs":{"서초3동":{"outer":false},"방배1동":{"outer":true}}}""")
        assertFalse(Experiment.isOuter(e, "서초3동"))
        assertTrue(Experiment.isOuter(e, "방배1동"))
        assertTrue(Experiment.isOuter(e, "신사동"))
        assertTrue(Experiment.isOuter(e, null))
    }
}
