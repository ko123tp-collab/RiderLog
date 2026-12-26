package com.rider.log

import android.content.Context
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.TimeZone

/**
 * 버전 7: 고정 단속 방향(cam_fixed_dir)이 자동 학습을 덮어쓰는지. 전부 가짜/시드 데이터만 쓴다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CamFixedDirTest {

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

    private fun camId(name: String): Long =
        Db.get(ctx).readableDatabase.rawQuery("SELECT id FROM cameras WHERE name=?", arrayOf(name)).use { c ->
            assertTrue("카메라 없음: $name", c.moveToFirst()); c.getLong(0)
        }

    @Test
    fun 공식_방향이_있으면_fixed_로_나온다() {
        val id = camId("강남대로 양재역 남쪽") // 고정 171° (남)
        val l = CamLearn.all(ctx)[id]!!
        assertTrue(l.fixed)
        assertEquals(171f, l.dir!!, 0.5f)
    }

    @Test
    fun 반대_방향_기록이_쌓여도_공식_방향을_유지한다() {
        val id = camId("서초소방서 앞") // 고정 271° (서)
        repeat(6) { CamLearn.record(ctx, id, 20f, 10.0) } // 북북동(20°)으로 지나간 가짜 기록
        val l = CamLearn.all(ctx)[id]!!
        assertTrue(l.fixed)
        assertEquals(271f, l.dir!!, 0.5f) // 학습(20°)이 아니라 고정(271°)
    }

    @Test
    fun 직접_추가한_카메라는_학습에_맡긴다() {
        val id = Db.get(ctx).addCamera("내가 추가한 카메라", 37.5, 127.0, 50)
        val l = CamLearn.all(ctx)[id]
        assertTrue(l == null || !l.fixed)
    }

    @Test
    fun annotate_에_공식방향이_표시된다() {
        val db = Db.get(ctx)
        val arr = JSONArray(CamLearn.annotate(ctx, db.camerasJson()))
        var found = false
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.getString("name") == "서초소방서 앞") {
                found = true
                assertTrue(o.optBoolean("fixedDir"))
                assertEquals(271.0, o.getDouble("dir"), 0.5)
            }
        }
        assertTrue(found)
    }

    /** 버전 6 폰(마스터 폰처럼 30대 + 직접 추가한 것)을 올리면 고정값으로 맞고 겹쳐 들어가지 않는다 */
    @Test
    fun 버전6에서_올리면_이름이_같은_것은_고치고_없는_것만_넣는다() {
        val w = Db.get(ctx).writableDatabase
        w.execSQL("DELETE FROM cameras WHERE name='써밋옆'") // 배포용 버전 6 에는 없던 카메라
        w.execSQL("UPDATE cameras SET lat=37.4, lng=127.4, speed=30")
        w.execSQL("DELETE FROM cam_fixed_dir")
        w.execSQL("INSERT INTO cameras(name, lat, lng, speed, confirmed) VALUES ('우리집 앞', 37.45, 127.05, 40, 1)")
        val oldId = camId("신반포역")
        w.version = 6
        TestDb.reset()
        val d = Db.get(ctx).readableDatabase
        assertEquals(7, d.version)
        assertEquals(32, TestDb.count(d, "cameras"))
        assertEquals(31, TestDb.count(d, "cam_fixed_dir"))
        assertEquals(oldId, camId("신반포역"))
        d.rawQuery("SELECT lat, lng, speed FROM cameras WHERE name='신반포역'", null).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(37.5035213, c.getDouble(0), 1e-7); assertEquals(126.9956808, c.getDouble(1), 1e-7); assertEquals(50, c.getInt(2))
        }
        d.rawQuery("SELECT lat, speed FROM cameras WHERE name='우리집 앞'", null).use { c ->
            assertTrue(c.moveToFirst()); assertEquals(37.45, c.getDouble(0), 1e-9); assertEquals(40, c.getInt(1))
        }
    }
}
