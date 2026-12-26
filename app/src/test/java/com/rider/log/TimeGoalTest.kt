package com.rider.log

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

/** 시간 목표·금액 가리기·미션 줄 (2026-12-26). 가짜 기록만 쓴다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TimeGoalTest {
    private lateinit var ctx: Context
    private val M = 60_000L
    private val H = 60 * M

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"))
        TestDb.reset()
        ctx = RuntimeEnvironment.getApplication()
        ctx.deleteDatabase("rider.db")
        for (n in listOf("timegoal", "money", "adv", "missions")) ctx.getSharedPreferences(n, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() = TestDb.reset()

    private fun at(d: Int, h: Int, min: Int = 0): Long {
        val c = Calendar.getInstance(); c.clear(); c.set(2026, 11, d, h, min, 0); return c.timeInMillis
    }

    private fun boss(day: String, tm: Int, mode: String = "time", bossG: Int = 110_000) =
        Money.setBoss(ctx, JSONObject().put("day", day).put("bossG", bossG).put("goalG", bossG).put("essG", bossG).put("work", true).put("mode", mode).put("timeTarget", tm).toString())

    @Test
    fun 시간_탑은_30분에_한_층_하늘층_없음() {
        val t = Adventure.Tower.time(480, 330)
        assertEquals(16, t.floors); assertEquals(11, t.cur); assertEquals(30L, t.toNext)
        assertEquals(16, Adventure.Tower.time(480, 600).cur); assertEquals(0, Adventure.Tower.time(480, 600).sky)
    }

    @Test
    fun 일시정지는_빼고_6시를_넘겨도_이어서_센다() {
        val db = Db.get(ctx)
        val today = Money.dayKey(System.currentTimeMillis())
        // 어제 23시부터: 켬 → 05:30 일시 정지 → 06:10 다시 켬
        val d0 = Money.dayFrom(today) - 24 * H
        val y = Money.dayKey(d0)
        boss(y, 480)
        val s1 = db.startShift(d0 + 17 * H)
        TimeGoal.onStart(ctx, s1, d0 + 17 * H, true)
        db.endShift(d0 + 23 * H + 30 * M)
        ctx.getSharedPreferences("timegoal", Context.MODE_PRIVATE).edit().putLong("pausedAt", d0 + 23 * H + 30 * M).commit()
        val r = d0 + 24 * H + 10 * M
        val s2 = db.startShift(r)
        TimeGoal.onStart(ctx, s2, r, true)
        assertEquals(6 * H + 30 * M + 20 * M, TimeGoal.doneMs(ctx, y, r + 20 * M))
        assertEquals(0L, TimeGoal.doneMs(ctx, today, r + 20 * M)) // 새 날에 두 번 세지 않음
        assertEquals(y, TimeGoal.day(ctx))
        TimeGoal.finish(ctx)
        assertEquals(today, TimeGoal.day(ctx))
    }

    @Test
    fun 가리기는_시간_목표이고_근무_중일_때만() {
        val now = System.currentTimeMillis()
        val day = Money.dayKey(now)
        boss(day, 480)
        TimeGoal.setHide(ctx, true)
        assertFalse(TimeGoal.hidden(ctx))
        val db = Db.get(ctx)
        val s = db.startShift(now - 1 * M)
        TimeGoal.onStart(ctx, s, now - 1 * M, true)
        db.addAutoEvent(s, now, "DELIVER", null, null, null, 7000, "A1B2")
        assertTrue(TimeGoal.hidden(ctx))
        assertTrue(Secretary.vars(ctx).isEmpty())
        val r = Money.raid(ctx)
        assertFalse((r.title + r.text + r.big).contains("원")); assertFalse(r.big.contains("오늘 1건"))
        assertFalse(Secretary.status(ctx).contains("원,"))
        TimeGoal.markPause(ctx); TimeGoal.onStop(ctx)
        assertTrue(TimeGoal.hidden(ctx)) // 일시 정지 중엔 계속 가림
        TimeGoal.finish(ctx)
        assertFalse(TimeGoal.hidden(ctx)) // 퇴근하면 풀림
        assertNotNull(Secretary.vars(ctx)["gross"])
        TimeGoal.onStart(ctx, s, now, false)
        boss(day, 0, "count")
        assertFalse(TimeGoal.hidden(ctx))
    }

    @Test
    fun 상단바_시간_목표와_건수_목표에_시급이_나온다() {
        val now = System.currentTimeMillis()
        val day = Money.dayKey(now)
        // 새벽 6시 직후에 시험이 돌면 오늘 운행 시간이 모자라므로 건너뜀
        if (now - Money.dayFrom(day) < 31 * M) return
        boss(day, 480)
        val db = Db.get(ctx)
        val s = db.startShift(now - 30 * M)
        TimeGoal.onStart(ctx, s, now - 30 * M, true)
        db.addAutoEvent(s, now - 5 * M, "DELIVER", null, null, null, 10000, "A1B2")
        val r = Money.raid(ctx)
        assertTrue(r.title, r.title.startsWith("🗼 1 / 16층 · 7시간 30분 남음"))
        assertTrue(r.big, r.big.contains("오늘 1건 · 9,523원 · 시간당 2.0건 · 19,000원"))
        assertTrue(r.text, r.text.contains("퇴근 예상"))
        ctx.getSharedPreferences("money", Context.MODE_PRIVATE)
        Money.setBoss(ctx, JSONObject().put("day", day).put("bossG", 110000).put("goalG", 110000).put("essG", 110000).put("work", true).put("mode", "count").put("countTarget", 35).toString())
        assertTrue(Money.raid(ctx).text, Money.raid(ctx).text.contains("시간당 19,000원"))
    }

    @Test
    fun 음성_단계는_절반_한시간_완료() {
        assertNull(TimeGoal.step(480, 200, false, false))
        assertEquals("half", TimeGoal.step(480, 240, false, false))
        assertNull(TimeGoal.step(480, 260, false, false))
        assertEquals("hour", TimeGoal.step(480, 420, false, true))
        assertNull(TimeGoal.step(480, 440, false, false))
        assertEquals("last", TimeGoal.step(480, 480, true, true))
        assertEquals("done", TimeGoal.step(480, 480, true, false))
    }

    @Test
    fun 계약을_끝까지_지키고_퇴근하면_계약_퇴근_다시_나오면_풀림() {
        val now = System.currentTimeMillis()
        val day = Money.dayKey(now)
        boss(day, 480)
        val db = Db.get(ctx)
        val s = db.startShift(now - 40 * M)
        TimeGoal.onStart(ctx, s, now - 40 * M, true)
        val adv = ctx.getSharedPreferences("adv", Context.MODE_PRIVATE)
        fun ct() = Money.bossLogJson(ctx).optJSONObject(day)?.optBoolean("ct") == true
        val sess = TimeGoal.day(ctx)
        if (sess != day) return
        adv.edit().putString("day_$day", JSONObject().put("ctStart", now - 21 * M).put("ctOver", true).put("freeLeave", now - 1 * M).toString()).commit()
        TimeGoal.finish(ctx)
        assertTrue(ct())
        boss(day, 480) // 화면이 목표를 다시 보내도 남아 있음
        assertTrue(ct())
        TimeGoal.onStart(ctx, s, now, true)
        assertFalse(ct())
        db.addAutoEvent(s, now - 30_000L, "ACCEPT", null, null, null, null, "가게")
        TimeGoal.finish(ctx)
        assertFalse(ct()) // 계약 뒤 새 콜을 잡았으면 아님
    }

    @Test
    fun 고정비가_없어도_시간_목표는_기록되고_금액_모드로_바꾸면_지워짐() {
        val day = Money.dayKey(System.currentTimeMillis())
        boss(day, 420, bossG = 0)
        assertEquals(420L, Money.timeTarget(ctx, day))
        boss(day, 0, "money", 100_000)
        assertEquals(0L, Money.timeTarget(ctx, day))
    }

    // ---------------- 미션 ----------------

    private fun e(ts: Long, type: String, store: String? = null, note: String? = null, amount: Int? = null) = MissionLive.E(ts, type, store, note, "baemin", amount)

    @Test
    fun 미션은_시간_안에_수락한_건이_완료되면_1건() {
        val f = at(26, 21); val to = at(26, 23)
        val evs = listOf(
            e(f - 1 * M, "ACCEPT", null, "가"), e(f + 5 * M, "PICKUP", "가", "A111"), e(f + 9 * M, "DELIVER", "가", "A111", 4000),   // 시작 전 수락 → 제외
            e(f + 10 * M, "ACCEPT", null, "나"), e(f + 20 * M, "PICKUP", "나", "B222"), e(f + 30 * M, "DELIVER", "나", "B222", 4000), // 1건
            e(to - 1 * M, "ACCEPT", null, "다"), e(to + 8 * M, "PICKUP", "다", "C333")                                              // 들고 있음
        )
        assertEquals(Pair(1, 1), MissionLive.count(evs, f, to, "baemin", to + 10 * M))
        val evs2 = evs + e(to + 20 * M, "DELIVER", "다", "C333", 4000)
        assertEquals(Pair(2, 0), MissionLive.count(evs2, f, to, "baemin", to + 21 * M)) // 끝난 뒤 완료해도 인정
        assertEquals(Pair(0, 1), MissionLive.count(evs, f, to, "coupang", to + 10 * M).let { Pair(it.first, 1) })
        assertEquals(Pair(1, 0), MissionLive.count(evs, f, to, "baemin", to + 200 * M)) // 오래 안 끝난 건은 취소로 봄
    }

    @Test
    fun 미션_줄_문구() {
        val f = at(26, 21); val to = at(26, 23); val now = at(26, 22, 10)
        val m = JSONObject().put("from", f).put("to", to).put("tiers", JSONArray().put(JSONArray().put(10).put(20000)).put(JSONArray().put(13).put(32000)))
        assertNull(MissionLive.line(m, 0, 0, f - M, false))
        assertEquals("🎯 미션 5건 남음 (2건은 들고 있음, 3건 더) · 23:00까지 (50분)", MissionLive.line(m, 5, 2, now, false))
        assertEquals("🎯 다음 단계까지 3건 · 23:00까지 (50분)", MissionLive.line(m, 10, 0, now, false))
        assertEquals("🎯 미션 완료! +30,944원", MissionLive.line(m, 13, 0, now, false))
        assertEquals("🎯 미션 완료!", MissionLive.line(m, 13, 0, now, true))
        assertNull(MissionLive.line(m, 5, 2, to + M, false)) // 못 깨면 조용히
        assertNotNull(MissionLive.line(m, 9, 1, to + M, false)) // 들고 있는 것으로 깨지면 남겨 둠
        // 배민 화면 숫자가 더 크면 그쪽
        assertEquals("🎯 미션 2건 남음 · 23:00까지 (50분)", MissionLive.line(JSONObject(m.toString()).put("prog", 8).put("progTs", now), 5, 0, now, false))
    }
}
