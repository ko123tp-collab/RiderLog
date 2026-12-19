package com.rider.log

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** 일시정지 중 배민 기록 (2026-12-19): 수락·완료는 가장 최근 운행에 넣고, 콜 배너·거절은 안 넣고, 같은 완료는 한 번만 */
@RunWith(RobolectricTestRunner::class)
class PausedSinkTest {
    @Before fun setUp() = TestDb.reset()
    @After fun tearDown() = TestDb.reset()

    @Test fun keepsWorkEventsOnly() {
        val ctx = RuntimeEnvironment.getApplication()
        val db = Db.get(ctx)
        val shift = db.startShift(1_000_000L)
        db.writableDatabase.execSQL("UPDATE shifts SET end_ts=2000000 WHERE id=$shift")   // 일시정지(운행 닫힘)
        val sink = PausedSink(ctx, "baemin")
        sink.autoEvent("OFFER", 2_100_000L, "가게", 5000, null, null)
        sink.autoEvent("REJECT", 2_110_000L, "가게", null, null, null)
        sink.autoEvent("ACCEPT", 2_200_000L, "교촌치킨 역삼점", null, "A1B2", null)
        sink.autoEvent("DELIVER", 2_900_000L, "교촌치킨 역삼점", 5200, "A1B2", null)
        sink.autoEvent("DELIVER", 2_905_000L, "교촌치킨 역삼점", 5200, "A1B2", null)   // 같은 완료 다시 읽힘
        val n = db.readableDatabase.rawQuery("SELECT type, shift_id, lat FROM events ORDER BY ts", null).use { c ->
            val out = ArrayList<String>()
            while (c.moveToNext()) { out.add(c.getString(0)); assertEquals(shift, c.getLong(1)); assertEquals(true, c.isNull(2)) }
            out
        }
        assertEquals(listOf("ACCEPT", "DELIVER"), n)
    }
}
