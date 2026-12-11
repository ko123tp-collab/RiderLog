package com.rider.log

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

/** 12/11 배민 '거절률' 화면 공식: 거절률 = 권 내 거절 ÷ (완료 + 권 내 거절). 권 외 거절·B마트·시간외 완료는 빠짐 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AcceptRateTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() { TestDb.reset(); ctx.deleteDatabase("rider.db") }
    @After fun tearDown() { TestDb.reset() }

    private fun at(h: Int, m: Int): Long = Calendar.getInstance(TimeZone.getTimeZone("Asia/Seoul")).apply {
        set(2026, Calendar.DECEMBER, 11, h, m, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun 배민_공식() {
        AcceptRate.setZone(ctx, "배민 서초A")
        val db = Db.get(ctx)
        val s = db.startShift(at(9, 0))
        // 완료 8건 (그중 B마트 1건, 새벽은 없음) → 분모 완료 7
        for (i in 0 until 7) db.addAutoEvent(s, at(10, i * 5), "DELIVER", null, null, null, 5000, "가짜국밥$i · 완료")
        db.addAutoEvent(s, at(11, 0), "DELIVER", null, null, null, 3000, "B마트 역삼 · 완료")
        // 권 내 거절 1 (서초동 지점 → 방배동), 권 외 거절 1 (→ 반포동)
        db.addAutoEvent(s, at(12, 0), "OFFER", null, null, null, 6000, "가짜피자 서초점 · 배민배달, 전달지, 서울 서초구 **** (방배동)")
        db.addAutoEvent(s, at(12, 0) + 3000, "REJECT", null, null, null, null, "가짜피자 서초점 · 거절")
        db.addAutoEvent(s, at(12, 10), "OFFER", null, null, null, 6000, "가짜치킨 서초점 · 배민배달, 전달지, 서울 서초구 **** (반포동)")
        db.addAutoEvent(s, at(12, 10) + 3000, "REJECT", null, null, null, null, "가짜치킨 서초점 · 거절")
        val j = AcceptRate.live(ctx, at(13, 0))
        assertEquals(7, j.getInt("done"))
        assertEquals(1, j.getInt("inReject"))
        assertEquals(1, j.getInt("outReject"))
        assertEquals(87.5, j.getDouble("rate"), 0.01)   // 1 − 1/(7+1)
        assertEquals(0, j.getInt("spare"))             // 7 × 0.25 = 1.75 → 1 − 1
    }
}
