package com.rider.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 12/11 수익 지도 머문 시급·동네별 콜 도착지 (가짜 점·배달) */
class DwellTest {
    private val M = 60_000L
    private val H = 3_600_000L
    private val T0 = 12 * H // 12시 (점심)

    // 3x4 칸: 왼쪽 두 열 = 0번 동, 오른쪽 두 열 = 1번 동
    private val g = Atlas.Grid(
        37.0, 127.0, 0.001, 0.001, 3, 4, arrayOf("0011", "0011", "0011"),
        listOf("가동", "나동"), listOf("서초구", "서초구"), intArrayOf(6, 6), doubleArrayOf(1.0, 1.0)
    )
    private val A = 4     // 1행 0열: 0번 동만 근처
    private val B = 7     // 1행 3열: 1번 동만 근처
    private val EDGE = 5  // 1행 1열: 옆 칸이 1번 동 → 두 동 모두 근처
    private val hourOf: (Long) -> Int = { ((it / H) % 24).toInt() }

    private fun pts(vararg spans: Triple<Int, Int, Int>): Pair<LongArray, IntArray> {
        val ts = ArrayList<Long>(); val cs = ArrayList<Int>()
        for ((from, to, cell) in spans) for (m in from..to) { ts.add(T0 + m * M); cs.add(cell) }
        return ts.toLongArray() to cs.toIntArray()
    }
    private fun trip(accept: Int?, pickup: Int?, deliver: Int, fare: Long?) =
        Atlas.DTrip(T0 + deliver * M, pickup?.let { T0 + it * M }, null, accept?.let { T0 + it * M }, fare)
    private fun run(p: Pair<LongArray, IntArray>, trips: List<Atlas.DTrip>) = Atlas.dwellShift(g, p.first, p.second, trips, hourOf)

    @Test
    fun 한_동네_30분_2건() {
        val r = run(pts(Triple(0, 30, A)), listOf(trip(3, 5, 12, 5000), trip(13, 15, 25, 5000)))
        val a = r[0]!![0]
        assertEquals(30 * M, a[0]); assertEquals(10000L, a[1]); assertEquals(2L, a[2]); assertEquals(2L, a[3]); assertEquals(5000L, a[4])
        assertEquals(20000.0, a[1] / (a[0].toDouble() / H), 1.0)
        assertEquals(30 * M, r[0]!![1][0]) // 점심 시간대
        assertNull(r[1])
    }

    @Test
    fun 밖에서_물고_온_콜은_완료까지_안_셈() {
        val r = run(pts(Triple(0, 60, A)), listOf(trip(-15, -10, 20, 4000)))
        val a = r[0]!![0]
        assertEquals(40 * M, a[0]); assertEquals(0L, a[1]); assertEquals(0L, a[2])
    }

    @Test
    fun 안에서_잡아_밖으로_배달하면_완료까지만() {
        val r = run(pts(Triple(0, 15, A), Triple(16, 60, B)), listOf(trip(8, 10, 40, 6000)))
        val a = r[0]!![0]
        assertEquals(40 * M, a[0]); assertEquals(6000L, a[1]); assertEquals(1L, a[2])
        // 바깥 동: 16~60분 중 그 콜을 들고 있던 40분까지는 빠지고 완료 뒤 20분만
        val b = r[1]!![0]
        assertEquals(20 * M, b[0]); assertEquals(0L, b[1])
    }

    @Test
    fun 구간_잇기와_짧은_구간() {
        assertEquals(40 * M, run(pts(Triple(0, 20, A), Triple(24, 40, A)), emptyList())[0]!![0][0])
        assertEquals(34 * M, run(pts(Triple(0, 20, A), Triple(26, 40, A)), emptyList())[0]!![0][0])
        assertNull(run(pts(Triple(0, 8, A)), emptyList())[0])
    }

    @Test
    fun 콜_없이_머문_시간도_셈() {
        val a = run(pts(Triple(0, 20, A)), emptyList())[0]!![0]
        assertEquals(20 * M, a[0]); assertEquals(0L, a[1]); assertEquals(0L, a[2])
    }

    @Test
    fun 경계_한_칸_안은_두_동_모두() {
        val r = run(pts(Triple(0, 20, EDGE)), emptyList())
        assertEquals(20 * M, r[0]!![0][0]); assertEquals(20 * M, r[1]!![0][0])
    }

    @Test
    fun 도착지_수락_거절_권외() {
        val la = 37.0 + 1.5 * 0.001; val ln = 127.0 + 0.5 * 0.001 // A 칸
        fun ev(m: Int, type: String, name: String?, note: String = "", near: Boolean = false) =
            AcceptRate.Ev(T0 + m * M, type, name, note, "baemin", if (near) la else null, if (near) ln else null)
        val evs = listOf(
            ev(0, "OFFER", "가게1", "가게1 · 배민배달, 전달지, 서울 서초구 **** (반포동)", true),
            ev(1, "REJECT", "가게1"),
            ev(5, "OFFER", "가게2", "가게2 · 배민배달, 전달지, 서울 서초구 **** (서초2동)", true),
            ev(5, "ACCEPT", "가게2"),
            ev(10, "OFFER", "B마트 역삼점", "B마트 역삼점 · B마트 #B마트", true),
            ev(15, "OFFER", "가게3", "가게3 · 배민1건", true),
            ev(15, "REJECT", "가게3"),
            ev(20, "OFFER", "가게4", "가게4 · (반포동)", false) // 위치 없음 → 안 셈
        )
        val zone = AcceptRate.Zone("시험", "baemin", setOf("서초동"), 0.8)
        val r = Atlas.dongOffers(g, evs, zone, hourOf)
        assertFalse(r.containsKey(1))
        val m = r[0]!![0]
        assertTrue(m["반포동"]!!.contentEquals(intArrayOf(0, 1, 0, Atlas.OFFER_OUT)))
        assertTrue(m["서초동"]!!.contentEquals(intArrayOf(1, 0, 0, 0)))
        assertTrue(m["#ex"]!!.contentEquals(intArrayOf(0, 0, 1, Atlas.OFFER_EXEMPT)))
        assertTrue(m["#unk"]!!.contentEquals(intArrayOf(0, 1, 0, Atlas.OFFER_UNKNOWN)))
        // 짝 맞추기는 AcceptRate 규칙 그대로
        val used = HashSet<Int>()
        assertEquals("REJECT", AcceptRate.decision(evs, 0, used)?.type)
        // 권역이 없으면 권 외 표시 없음
        assertEquals(0, Atlas.dongOffers(g, evs, null, hourOf)[0]!![0]["반포동"]!![3])
    }
}
