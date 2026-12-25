package com.rider.log

import android.content.Context
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.TimeZone

/**
 * 버전 6: 공식 단속 방향(cam_fixed_dir)이 자동 학습을 덮어쓰는지. 전부 가짜/시드 데이터만 쓴다.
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
        val id = camId("강남대로 양재역 남쪽") // 공식 171° (남)
        val l = CamLearn.all(ctx)[id]!!
        assertTrue(l.fixed)
        assertEquals(171f, l.dir!!, 0.5f)
    }

    @Test
    fun 반대_방향_기록이_쌓여도_공식_방향을_유지한다() {
        val id = camId("서초소방서 앞") // 공식 222° (남서)
        repeat(6) { CamLearn.record(ctx, id, 20f, 10.0) } // 북북동(20°)으로 지나간 가짜 기록
        val l = CamLearn.all(ctx)[id]!!
        assertTrue(l.fixed)
        assertEquals(222f, l.dir!!, 0.5f) // 학습(20°)이 아니라 공식(222°)
    }

    @Test
    fun 방향_없는_카메라는_학습에_맡긴다() {
        val id = camId("매헌지하차도 (코스트코 양재점 앞)") // dir=null
        val l = CamLearn.all(ctx)[id]
        assertTrue(l == null || !l.fixed) // 기록 없으면 아예 없거나, 있어도 fixed 아님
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
                assertEquals(222.0, o.getDouble("dir"), 0.5)
            }
        }
        assertTrue(found)
    }

    @Test
    fun 시드에_없는_써밋옆은_방향이_안_들어간다() {
        // 써밋옆은 마스터 폰에 직접 추가한 카메라라 시드에 없음 → cam_fixed_dir 는 9개(10 - 써밋옆)
        val d = Db.get(ctx).readableDatabase
        assertEquals(9, TestDb.count(d, "cam_fixed_dir"))
        assertNull(d.rawQuery("SELECT 1 FROM cameras WHERE name='써밋옆'", null).use { if (it.moveToFirst()) 1 else null })
    }
}
