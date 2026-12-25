package com.rider.log

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.TimeZone

/**
 * DB 기준선. PR 2에서 버전 5(events.app 추가)로 바뀌었다. 그 밖의 칸·표는 그대로여야 한다.
 * 모든 데이터는 가짜다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DbBaselineTest {

    private lateinit var ctx: Context

    private val eventCols = listOf("id", "shift_id", "ts", "type", "lat", "lng", "store_id", "amount", "note", "source", "addr", "app")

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

    @Test
    fun 새로_만든_DB는_버전5_스키마() {
        val d = Db.get(ctx).readableDatabase
        assertEquals(6, d.version)
        assertEquals(listOf("cam_fixed_dir", "cameras", "events", "points", "shifts", "stores"), TestDb.tables(d))
        assertEquals(eventCols, TestDb.columns(d, "events"))
        assertEquals(listOf("id", "start_ts", "end_ts"), TestDb.columns(d, "shifts"))
        assertEquals(listOf("id", "name", "lat", "lng"), TestDb.columns(d, "stores"))
        assertEquals(listOf("id", "shift_id", "ts", "lat", "lng", "speed", "acc"), TestDb.columns(d, "points"))
        assertEquals(listOf("id", "name", "lat", "lng", "speed", "confirmed"), TestDb.columns(d, "cameras"))
        assertEquals(30, TestDb.count(d, "cameras"))
        // 버전 6: 공식 방향 보정 — 시드 30대 중 방향 박힌 9대(써밋옆은 시드에 없음)
        assertEquals(listOf("cam_id", "dir"), TestDb.columns(d, "cam_fixed_dir"))
        assertEquals(9, TestDb.count(d, "cam_fixed_dir"))
        // 공식 좌표로 보정됐는지 (개포주공6단지: 시드 37.4871 → 공식 37.486491) + 확인됨
        d.rawQuery("SELECT lat, lng, confirmed FROM cameras WHERE name='개포주공6단지 앞'", null).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(37.486491, c.getDouble(0), 1e-6)
            assertEquals(127.068674, c.getDouble(1), 1e-6)
            assertEquals(1, c.getInt(2))
        }
    }

    /** 버전 1 파일을 직접 만든 뒤 4로 올린다: 기존 행이 그대로 남는지 */
    @Test
    fun 버전1에서_5로_올려도_기존_행이_남는다() {
        val f = ctx.getDatabasePath("rider.db")
        f.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(f, null).use { d ->
            d.execSQL("CREATE TABLE shifts(id INTEGER PRIMARY KEY AUTOINCREMENT, start_ts INTEGER NOT NULL, end_ts INTEGER)")
            d.execSQL("CREATE TABLE stores(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, lat REAL NOT NULL, lng REAL NOT NULL)")
            d.execSQL("CREATE TABLE events(id INTEGER PRIMARY KEY AUTOINCREMENT, shift_id INTEGER NOT NULL, ts INTEGER NOT NULL, type TEXT NOT NULL, lat REAL, lng REAL, store_id INTEGER, amount INTEGER)")
            d.execSQL("CREATE TABLE points(id INTEGER PRIMARY KEY AUTOINCREMENT, shift_id INTEGER NOT NULL, ts INTEGER NOT NULL, lat REAL NOT NULL, lng REAL NOT NULL, speed REAL)")
            d.execSQL("INSERT INTO shifts(start_ts, end_ts) VALUES (1000, 2000)")
            d.execSQL("INSERT INTO stores(name, lat, lng) VALUES ('가짜가게', 37.51, 127.02)")
            d.execSQL("INSERT INTO events(shift_id, ts, type, lat, lng, store_id, amount) VALUES (1, 1500, 'DELIVER', 37.52, 127.03, 1, 3500)")
            d.execSQL("INSERT INTO points(shift_id, ts, lat, lng, speed) VALUES (1, 1200, 37.5, 127.1, 3.5)")
            d.version = 1
        }
        val d = Db.get(ctx).readableDatabase
        assertEquals(6, d.version)
        assertEquals(eventCols, TestDb.columns(d, "events"))
        assertEquals(30, TestDb.count(d, "cameras"))
        d.rawQuery("SELECT shift_id, ts, type, store_id, amount, note, source, addr, app FROM events", null).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1L, c.getLong(0)); assertEquals(1500L, c.getLong(1)); assertEquals("DELIVER", c.getString(2))
            assertEquals(1L, c.getLong(3)); assertEquals(3500, c.getInt(4))
            assertTrue(c.isNull(5)); assertTrue(c.isNull(6)); assertTrue(c.isNull(7)); assertTrue(c.isNull(8))
            assertFalse(c.moveToNext())
        }
        assertEquals(1, TestDb.count(d, "points"))
        assertEquals(1, TestDb.count(d, "shifts"))
    }

    /** 버전 3(주소 칸 없음)에서 4로 */
    @Test
    fun 버전3에서_5로_올리면_addr_app_칸만_생긴다() {
        val f = ctx.getDatabasePath("rider.db")
        f.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(f, null).use { d ->
            d.execSQL("CREATE TABLE shifts(id INTEGER PRIMARY KEY AUTOINCREMENT, start_ts INTEGER NOT NULL, end_ts INTEGER)")
            d.execSQL("CREATE TABLE stores(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, lat REAL NOT NULL, lng REAL NOT NULL)")
            d.execSQL("CREATE TABLE events(id INTEGER PRIMARY KEY AUTOINCREMENT, shift_id INTEGER NOT NULL, ts INTEGER NOT NULL, type TEXT NOT NULL, lat REAL, lng REAL, store_id INTEGER, amount INTEGER, note TEXT, source TEXT)")
            d.execSQL("CREATE TABLE points(id INTEGER PRIMARY KEY AUTOINCREMENT, shift_id INTEGER NOT NULL, ts INTEGER NOT NULL, lat REAL NOT NULL, lng REAL NOT NULL, speed REAL, acc REAL)")
            d.execSQL("CREATE TABLE cameras(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, lat REAL NOT NULL, lng REAL NOT NULL, speed INTEGER, confirmed INTEGER NOT NULL DEFAULT 0)")
            d.execSQL("INSERT INTO cameras(name, lat, lng, speed, confirmed) VALUES ('가짜카메라', 37.49, 127.01, 50, 1)")
            d.execSQL("INSERT INTO shifts(start_ts, end_ts) VALUES (1000, NULL)")
            d.execSQL("INSERT INTO events(shift_id, ts, type, note, source) VALUES (1, 1100, 'ACCEPT', '가짜가게 · 배민', 'auto')")
            d.version = 3
        }
        val d = Db.get(ctx).readableDatabase
        assertEquals(6, d.version)
        assertEquals(eventCols, TestDb.columns(d, "events"))
        assertEquals(1, TestDb.count(d, "cameras")) // 3→6 에서는 카메라를 다시 넣지 않음(이름 다른 가짜카메라는 보정 안 됨)
        d.rawQuery("SELECT note, source, addr FROM events", null).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("가짜가게 · 배민", c.getString(0)); assertEquals("auto", c.getString(1)); assertTrue(c.isNull(2))
        }
    }

    /** 화면과 업로드(days 폴더의 날짜별 json)에 쓰이는 이벤트 JSON 모양: 칸 이름·순서·null 표기 */
    @Test
    fun 이벤트_JSON_모양_기준선() {
        val db = Db.get(ctx)
        val t0 = 1_764_849_600_000L
        val sid = db.startShift(t0)
        db.addAutoEvent(sid, t0 + 1_000, "ACCEPT", null, null, null, null, "가짜가게 · 배민")
        db.addAutoEvent(sid, t0 + 2_000, "DELIVER", 37.52, 127.03, null, 3500, "A1B2")
        db.addEvent(sid, t0 + 3_000, "PICKUP", null, null)
        val o = JSONObject(db.dataJson(t0, t0 + 10_000))
        val expected = "[" +
            "{\"id\":1,\"shift\":1,\"ts\":${t0 + 1_000},\"type\":\"ACCEPT\",\"lat\":null,\"lng\":null,\"store\":null,\"amount\":null,\"note\":\"가짜가게 · 배민\",\"src\":\"auto\",\"addr\":null}," +
            "{\"id\":2,\"shift\":1,\"ts\":${t0 + 2_000},\"type\":\"DELIVER\",\"lat\":37.52,\"lng\":127.03,\"store\":null,\"amount\":3500,\"note\":\"A1B2\",\"src\":\"auto\",\"addr\":null}," +
            "{\"id\":3,\"shift\":1,\"ts\":${t0 + 3_000},\"type\":\"PICKUP\",\"lat\":null,\"lng\":null,\"store\":null,\"amount\":null,\"note\":null,\"src\":\"button\",\"addr\":null}" +
            "]"
        assertEquals(expected, o.getJSONArray("events").toString())
        assertEquals("[{\"id\":1,\"start\":$t0,\"end\":null}]", o.getJSONArray("shifts").toString())
    }

    /** 지금의 저장 단계 중복 판정 (PR 3 에서 승인된 범위로만 바뀌어야 함) */
    @Test
    fun 중복_판정_현재_동작() {
        val db = Db.get(ctx)
        val t0 = 1_764_849_600_000L
        val sid = db.startShift(t0)
        db.addAutoEvent(sid, t0, "PICKUP", null, null, null, null, "A1B2")
        assertTrue(db.hasNear(sid, "PICKUP", t0 + 59_000, 60_000))
        assertFalse(db.hasNear(sid, "PICKUP", t0 + 61_000, 60_000))
        assertFalse(db.hasNear(sid, "ARRIVE", t0 + 1_000, 60_000))

        db.addAutoEvent(sid, t0 + 100_000, "DELIVER", null, null, null, 3500, "A1B2")
        assertTrue(db.isDupDeliver(sid, t0 + 200_000, 3500, "A1B2"))   // 같은 코드
        assertTrue(db.isDupDeliver(sid, t0 + 200_000, 3500, null))     // 코드 없음
        assertFalse(db.isDupDeliver(sid, t0 + 200_000, 3500, "C3D4"))  // 다른 코드
        assertFalse(db.isDupDeliver(sid, t0 + 200_000, 4000, "A1B2"))  // 다른 금액
        assertFalse(db.isDupDeliver(sid, t0 + 401_000, 3500, null))    // 5분 밖
        assertFalse(db.isDupDeliver(sid, t0 + 200_000, null, null))    // 금액 없음
    }

    @Test
    fun 거리_계산() {
        assertEquals(0.0, Db.dist(37.5, 127.0, 37.5, 127.0), 1e-9)
        val d = Db.dist(37.5, 127.0, 37.51, 127.0) // 위도 0.01도 ≈ 1.11km
        assertTrue(d in 1100.0..1125.0)
    }
}
