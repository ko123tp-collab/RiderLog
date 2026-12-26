package com.rider.log

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.TimeZone

/** PR 2: 버전 4 → 5 업그레이드, 업데이트 전 백업, 복구, 실패 시 되돌림. 가짜 데이터만 쓴다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DbMigrationTest {

    private lateinit var ctx: Context

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"))
        TestDb.reset()
        ctx = RuntimeEnvironment.getApplication()
        ctx.deleteDatabase("rider.db")
        Db.backupDir(ctx).deleteRecursively()
    }

    @After
    fun tearDown() {
        TestDb.reset()
    }

    private fun sha(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(f.readBytes())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 표 전체를 글자로 (칸 순서대로, rowid 순서) */
    private fun dump(d: SQLiteDatabase, table: String, cols: String = "*"): String =
        d.rawQuery("SELECT $cols FROM $table ORDER BY rowid", null).use { c ->
            val sb = StringBuilder()
            while (c.moveToNext()) {
                for (i in 0 until c.columnCount) sb.append(if (c.isNull(i)) "∅" else c.getString(i)).append('|')
                sb.append('\n')
            }
            sb.toString()
        }

    /** 버전 4 앱이 만든 것과 같은 구조의 가짜 DB 파일 */
    private fun makeV4(extraAppColumn: Boolean = false): File {
        val f = ctx.getDatabasePath("rider.db")
        f.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(f, null).use { d ->
            d.execSQL("CREATE TABLE shifts(id INTEGER PRIMARY KEY AUTOINCREMENT, start_ts INTEGER NOT NULL, end_ts INTEGER)")
            d.execSQL("CREATE TABLE stores(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, lat REAL NOT NULL, lng REAL NOT NULL)")
            d.execSQL("CREATE TABLE events(id INTEGER PRIMARY KEY AUTOINCREMENT, shift_id INTEGER NOT NULL, ts INTEGER NOT NULL, type TEXT NOT NULL, lat REAL, lng REAL, store_id INTEGER, amount INTEGER, note TEXT, source TEXT, addr TEXT" + (if (extraAppColumn) ", app TEXT" else "") + ")")
            d.execSQL("CREATE TABLE points(id INTEGER PRIMARY KEY AUTOINCREMENT, shift_id INTEGER NOT NULL, ts INTEGER NOT NULL, lat REAL NOT NULL, lng REAL NOT NULL, speed REAL, acc REAL)")
            d.execSQL("CREATE INDEX idx_events_ts ON events(ts)")
            d.execSQL("CREATE INDEX idx_points_ts ON points(ts)")
            d.execSQL("CREATE TABLE cameras(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, lat REAL NOT NULL, lng REAL NOT NULL, speed INTEGER, confirmed INTEGER NOT NULL DEFAULT 0)")
            d.execSQL("INSERT INTO cameras(name, lat, lng, speed, confirmed) VALUES ('가짜카메라', 37.49, 127.01, 50, 1)")
            d.execSQL("INSERT INTO stores(name, lat, lng) VALUES ('가짜가게', 37.51, 127.02)")
            for (s in 1..3) {
                d.execSQL("INSERT INTO shifts(start_ts, end_ts) VALUES (${s * 100000}, ${s * 100000 + 50000})")
                d.execSQL("INSERT INTO events(shift_id, ts, type, lat, lng, store_id, amount, note, source, addr) VALUES ($s, ${s * 100000 + 10}, 'ACCEPT', NULL, NULL, NULL, NULL, '가짜가게 · 배민', 'auto', '가짜로 1')")
                d.execSQL("INSERT INTO events(shift_id, ts, type, lat, lng, store_id, amount, note, source, addr) VALUES ($s, ${s * 100000 + 20}, 'PICKUP', 37.51, 127.02, 1, NULL, 'A1B$s', NULL, NULL)")
                d.execSQL("INSERT INTO events(shift_id, ts, type, lat, lng, store_id, amount, note, source, addr) VALUES ($s, ${s * 100000 + 30}, 'DELIVER', 37.52, 127.03, NULL, 3500, 'A1B$s', 'auto', NULL)")
                d.execSQL("INSERT INTO points(shift_id, ts, lat, lng, speed, acc) VALUES ($s, ${s * 100000 + 5}, 37.5, 127.1, 3.5, 8.0)")
            }
            d.version = 4
        }
        return f
    }

    @Test
    fun 버전4에서_5로_올리면_기존_값은_그대로고_app_칸만_생긴다() {
        val f = makeV4()
        val before = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY).use { d ->
            listOf("shifts", "stores", "points", "cameras").associateWith { dump(d, it) } +
                mapOf("events" to dump(d, "events"))
        }
        val db = Db.get(ctx)
        val d = db.readableDatabase
        assertEquals(7, d.version)
        assertNull(Db.blocked)
        for (t in listOf("shifts", "stores", "points")) assertEquals(t, before[t], dump(d, t))
        // 직접 추가한 카메라는 그대로, 고정 카메라 31대는 새로 들어감
        d.rawQuery("SELECT id, lat, lng, speed, confirmed FROM cameras WHERE name='가짜카메라'", null).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1L, c.getLong(0)); assertEquals(37.49, c.getDouble(1), 1e-9); assertEquals(127.01, c.getDouble(2), 1e-9)
            assertEquals(50, c.getInt(3)); assertEquals(1, c.getInt(4))
        }
        assertEquals(32, TestDb.count(d, "cameras"))
        assertEquals(before["events"], dump(d, "events", "id, shift_id, ts, type, lat, lng, store_id, amount, note, source, addr"))
        assertEquals(9, d.rawQuery("SELECT COUNT(*) FROM events WHERE app IS NULL", null).use { c -> c.moveToFirst(); c.getInt(0) })
    }

    @Test
    fun 업그레이드_전에_원본과_같은_백업을_만들고_다시_만들지_않는다() {
        val f = makeV4()
        val origSha = sha(f)
        val origLen = f.length()
        Db.get(ctx).readableDatabase
        val baks = Db.backups(ctx)
        assertEquals(1, baks.size)
        assertTrue(baks[0].name.startsWith("rider.db.v4.") && baks[0].name.endsWith(".bak"))
        assertEquals(origLen, baks[0].length())
        assertEquals(origSha, sha(baks[0]))
        assertFalse(Db.backupDir(ctx).listFiles()!!.any { it.name.endsWith(".tmp") })

        // 이미 5면 다시 백업하지 않음
        TestDb.reset()
        Db.get(ctx).readableDatabase
        assertEquals(1, Db.backups(ctx).size)
    }

    @Test
    fun 백업으로_되돌리면_원본과_같고_다시_열면_다시_업그레이드된다() {
        val f = makeV4()
        val origSha = sha(f)
        val db = Db.get(ctx)
        db.addAutoEvent(1, 999_999, "DELIVER", null, null, null, 4000, "Z9Z9", null, "coupang")
        val bak = Db.backups(ctx).first()
        assertTrue(Db.restoreBackup(ctx, bak))
        assertEquals(origSha, sha(f))
        assertFalse(File(f.path + "-wal").exists() && File(f.path + "-wal").length() > 0)
        SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY).use { assertEquals(4, it.version) }
        assertEquals(7, Db.get(ctx).readableDatabase.version)
        assertEquals(1, Db.backups(ctx).size)
    }

    @Test
    fun 업그레이드가_실패하면_버전4_그대로_두고_기록은_계속된다() {
        val f = makeV4(extraAppColumn = true) // ALTER TABLE 이 '이미 있는 칸'으로 실패하게 만든 파일
        val before = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY).use { dump(it, "events") }
        val db = Db.get(ctx)
        assertEquals("update_failed", Db.blocked)
        val d = db.readableDatabase
        assertEquals(4, d.version)
        assertEquals(before, dump(d, "events"))
        // 미룬 상태에서도 기록은 저장된다 (app 은 쓰지 않음)
        val id = db.addAutoEvent(1, 999_999, "DELIVER", null, null, null, 4000, "Z9Z9", null, "baemin")
        assertTrue(id > 0)
        val ev = JSONObject(db.dataJson(999_000, 1_000_000)).getJSONArray("events").getJSONObject(0)
        assertFalse(ev.has("app"))
        assertEquals(1, Db.backups(ctx).size) // 백업은 이미 있음 → 다음 실행 때 다시 만들지 않음
    }

    @Test
    fun 새_기록에는_app이_남고_JSON에는_값이_있을_때만_나온다() {
        val db = Db.get(ctx)
        val t0 = 1_764_849_600_000L
        val sid = db.startShift(t0)
        db.addAutoEvent(sid, t0 + 1_000, "DELIVER", null, null, null, 3500, "A1B2", null, "baemin")
        db.addAutoEvent(sid, t0 + 2_000, "DELIVER", null, null, null, 4100, "123456", null, "coupang")
        db.addEvent(sid, t0 + 3_000, "PICKUP", null, null)
        db.addEvent(sid, t0 + 4_000, "PICKUP", null, null, "baemin")
        val evs = JSONObject(db.dataJson(t0, t0 + 10_000)).getJSONArray("events")
        assertEquals("baemin", evs.getJSONObject(0).getString("app"))
        assertEquals("coupang", evs.getJSONObject(1).getString("app"))
        assertFalse(evs.getJSONObject(2).has("app"))
        assertEquals("baemin", evs.getJSONObject(3).getString("app"))
        assertTrue(evs.getJSONObject(0).toString().endsWith(",\"addr\":null,\"app\":\"baemin\"}"))
    }
}
