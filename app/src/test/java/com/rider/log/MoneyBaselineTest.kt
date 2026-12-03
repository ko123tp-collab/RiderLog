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

/** 실수령(보스·탑·비서 기준) 계산 기준선: Money.dayGross. 가짜 이벤트만 쓴다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MoneyBaselineTest {

    private lateinit var ctx: Context

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"))
        TestDb.reset()
        ctx = RuntimeEnvironment.getApplication()
        ctx.deleteDatabase("rider.db")
    }

    @After
    fun tearDown() {
        TestDb.reset()
    }

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int = 0): Long {
        val c = Calendar.getInstance()
        c.clear()
        c.set(y, m - 1, d, h, min, 0)
        return c.timeInMillis
    }

    @Test
    fun 실수령은_배달료에서_차감률과_건당77원을_뺀_값() {
        val db = Db.get(ctx)
        val sid = db.startShift(at(2026, 12, 4, 18))
        db.addAutoEvent(sid, at(2026, 12, 4, 19), "DELIVER", null, null, null, 3000, "A1B2")
        db.addAutoEvent(sid, at(2026, 12, 4, 23), "DELIVER", null, null, null, 4500, "C3D4")
        db.addAutoEvent(sid, at(2026, 12, 5, 5, 59), "DELIVER", null, null, null, null, null) // 금액 없는 완료도 77원 대상
        db.addAutoEvent(sid, at(2026, 12, 5, 6, 0), "DELIVER", null, null, null, 9000, "E5F6") // 다음 근무일
        db.addAutoEvent(sid, at(2026, 12, 4, 20), "PICKUP", null, null, null, null, "A1B2")

        assertEquals(77, Money.FEE_PER_CALL)
        assertEquals(0.04, Money.feeRate(ctx), 1e-6) // 배운 값이 없으면 4% (float 저장값)
        assertEquals(7500L, Money.dayRaw(ctx, "2026-12-04"))
        // round(7500 × 0.96) − 77 × 3 = 7200 − 231
        assertEquals(6969L, Money.dayGross(ctx, "2026-12-04"))
        // round(9000 × 0.96) − 77 = 8640 − 77
        assertEquals(8563L, Money.dayGross(ctx, "2026-12-05"))
        assertEquals(0L, Money.dayGross(ctx, "2026-12-06"))
    }

    @Test
    fun 쿠팡_완료는_77원을_빼지_않는다() {
        val db = Db.get(ctx)
        val sid = db.startShift(at(2026, 12, 4, 18))
        db.addAutoEvent(sid, at(2026, 12, 4, 19), "DELIVER", null, null, null, 3000, "A1B2", null, "baemin")
        db.addAutoEvent(sid, at(2026, 12, 4, 20), "DELIVER", null, null, null, 4000, "123456", null, "coupang")
        db.addAutoEvent(sid, at(2026, 12, 4, 21), "DELIVER", null, null, null, 2000, null) // 업데이트 전 방식(미확인)
        // round(9000 × 0.96) − 77 × 2(배민 1 + 미확인 1) = 8640 − 154
        assertEquals(8486L, Money.dayGross(ctx, "2026-12-04"))
    }

    @Test
    fun 실수령은_음수가_되지_않는다() {
        val db = Db.get(ctx)
        val sid = db.startShift(at(2026, 12, 4, 18))
        db.addAutoEvent(sid, at(2026, 12, 4, 19), "DELIVER", null, null, null, null, null)
        assertEquals(0L, Money.dayGross(ctx, "2026-12-04"))
    }
}
