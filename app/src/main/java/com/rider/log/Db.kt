package com.rider.log

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 모든 기록은 폰 안의 SQLite 파일 하나에 저장된다.
 * 버전 5: events.app ('baemin' | 'coupang' | NULL=미확인). 버전 4 이하에서 올릴 때는 먼저 파일 백업.
 * 버전 6: 카메라 공식 좌표·단속 방향 보정(2026-10-20 경찰청 표준데이터). cam_fixed_dir 표 추가, 이름 기준 보정.
 * 버전 7: 후면 카메라 31대 좌표·제한속도·단속 방향을 고정 목록으로 맞춤(표 모양은 그대로).
 * version 이 5보다 작게 열린 경우(백업 실패로 업그레이드를 미룬 경우) app 칸이 없으므로 쓰지 않는다.
 */
class Db private constructor(ctx: Context, private val ver: Int) : SQLiteOpenHelper(ctx, "rider.db", null, ver) {

    /** app 칸이 있는지 (업그레이드를 미룬 경우 false) */
    private val hasApp get() = ver >= 5

    /** events.app 칸을 쓸 수 있는지 */
    val appReady: Boolean get() = hasApp

    companion object {
        const val VERSION = 7

        @Volatile
        private var inst: Db? = null

        /** 업그레이드를 미룬 이유 (null 이면 정상). 화면에 안내용 */
        @Volatile
        var blocked: String? = null
            private set

        /**
         * 처음 열 때(이 프로세스에서 한 번) 백업 → 업그레이드 순서로 연다.
         * 모든 DB 접근은 Db.get 을 거치고 앱은 한 프로세스라서, 이 synchronized 안에서는
         * 다른 연결이 없다(동시 접근 통제). 다른 호출은 백업이 끝날 때까지 기다린다.
         */
        fun get(ctx: Context): Db =
            inst ?: synchronized(this) { inst ?: open(ctx.applicationContext).also { inst = it } }

        private fun open(app: Context): Db {
            val r = backupBeforeUpgrade(app)
            if (r != null) {
                blocked = r
                return Db(app, maxOf(4, fileVersion(app)))
            }
            val db = Db(app, VERSION)
            try {
                db.writableDatabase // 여기서 업그레이드 (실패하면 SQLite 트랜잭션이 되돌림)
            } catch (e: Exception) {
                try { db.close() } catch (x: Exception) {}
                blocked = "update_failed"
                return Db(app, maxOf(4, fileVersion(app)))
            }
            blocked = null
            cleanOldBackups(app)
            return db
        }

        /** 지금 파일의 user_version (파일 없으면 0). 쓰기 가능한 연결로 열어 읽고 바로 닫는다 */
        private fun fileVersion(app: Context): Int {
            val f = app.getDatabasePath("rider.db")
            if (!f.exists()) return 0
            return try {
                SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.version }
            } catch (e: Exception) { 0 }
        }

        fun backupDir(app: Context) = File(app.filesDir, "backup")

        private fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { ins ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = ins.read(buf); if (n <= 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        /**
         * 버전 5보다 낮은 rider.db 가 있으면 업그레이드 전에 복사해 둔다.
         * 1) 쓰기 가능한 연결로 열어 버전 확인 2) 같은 연결에서 WAL 체크포인트(TRUNCATE) 3) 연결을 닫은 뒤
         * 4) 임시 파일로 복사 → 크기·SHA-256 비교 → 이름 바꾸기. 같은 버전 백업이 이미 있으면 건너뛴다.
         * @return null = 업그레이드해도 됨, "no_space" / "backup_failed" = 업그레이드하지 말 것
         */
        fun backupBeforeUpgrade(app: Context): String? {
            val f = app.getDatabasePath("rider.db")
            if (!f.exists()) return null
            val dir = backupDir(app)
            try {
                var old = 0
                var busy = 0
                SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READWRITE).use { d ->
                    old = d.version
                    if (old in 1 until VERSION) {
                        d.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { c -> if (c.moveToFirst()) busy = c.getInt(0) }
                    }
                }
                if (old >= VERSION || old <= 0) return null
                if (busy != 0) return "backup_failed"
                val wal = File(f.path + "-wal")
                if (wal.exists() && wal.length() > 0) return "backup_failed" // 체크포인트가 다 안 됨
                if (dir.listFiles()?.any { it.name.startsWith("rider.db.v$old.") && it.name.endsWith(".bak") } == true) return null
                if (!dir.exists() && !dir.mkdirs()) return "backup_failed"
                if (dir.usableSpace < (f.length() * 1.2).toLong()) return "no_space"
                val stamp = SimpleDateFormat("yyyyMMddHHmm", Locale.US).format(Date())
                val tmp = File(dir, "rider.db.v$old.$stamp.tmp")
                val out = File(dir, "rider.db.v$old.$stamp.bak")
                f.inputStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                if (tmp.length() != f.length() || sha256(tmp) != sha256(f) || !tmp.renameTo(out)) {
                    tmp.delete()
                    return "backup_failed"
                }
                return null
            } catch (e: Exception) {
                return if (e.message?.contains("ENOSPC") == true || e.message?.contains("No space") == true) "no_space" else "backup_failed"
            }
        }

        /** 업그레이드에 성공한 뒤 14일 지난 백업은 지운다 */
        private fun cleanOldBackups(app: Context) {
            val limit = System.currentTimeMillis() - 14L * 86400_000L
            backupDir(app).listFiles()?.forEach { if (it.name.endsWith(".bak") && it.lastModified() < limit) it.delete() }
        }

        /** 백업 목록 (진단 화면용) */
        fun backups(app: Context): List<File> = backupDir(app).listFiles()?.filter { it.name.endsWith(".bak") }?.sortedBy { it.name } ?: emptyList()

        /**
         * 백업 파일을 rider.db 로 되돌린다(내부용, 시험과 안내된 복구 절차에서만).
         * 열려 있는 연결을 닫고, -wal/-shm 을 지운 뒤 복사한다. 다음 Db.get 때 다시 업그레이드된다.
         */
        fun restoreBackup(ctx: Context, bak: File): Boolean = synchronized(this) {
            val app = ctx.applicationContext
            inst?.close()
            inst = null
            val f = app.getDatabasePath("rider.db")
            File(f.path + "-wal").delete()
            File(f.path + "-shm").delete()
            val tmp = File(f.path + ".restore")
            bak.inputStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            if (tmp.length() != bak.length()) { tmp.delete(); return false }
            f.delete()
            tmp.renameTo(f)
        }

        /** 이 거리 안이면 같은 가게로 인식 (미터) */
        const val STORE_RADIUS_M = 60.0

        private val codeRe = Regex("^([A-Z0-9]{4}|(?=[0-9A-Z]*\\d)[0-9A-Z]{6})(?: · 추정)?$")

        /** 메모에서 주문번호(배민 4자리, 쿠팡 6자리)를 꺼냄. 없으면 null */
        fun orderCode(note: String?): String? = note?.let { codeRe.find(it)?.groupValues?.get(1) }

        fun dist(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
            val r = 6371000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLng = Math.toRadians(lng2 - lng1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2) * sin(dLng / 2)
            return 2 * r * atan2(sqrt(a), sqrt(1 - a))
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE shifts(id INTEGER PRIMARY KEY AUTOINCREMENT, start_ts INTEGER NOT NULL, end_ts INTEGER)")
        db.execSQL("CREATE TABLE stores(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, lat REAL NOT NULL, lng REAL NOT NULL)")
        db.execSQL("CREATE TABLE events(id INTEGER PRIMARY KEY AUTOINCREMENT, shift_id INTEGER NOT NULL, ts INTEGER NOT NULL, type TEXT NOT NULL, lat REAL, lng REAL, store_id INTEGER, amount INTEGER, note TEXT, source TEXT, addr TEXT" + (if (hasApp) ", app TEXT" else "") + ")")
        db.execSQL("CREATE TABLE points(id INTEGER PRIMARY KEY AUTOINCREMENT, shift_id INTEGER NOT NULL, ts INTEGER NOT NULL, lat REAL NOT NULL, lng REAL NOT NULL, speed REAL, acc REAL)")
        db.execSQL("CREATE INDEX idx_events_ts ON events(ts)")
        db.execSQL("CREATE INDEX idx_points_ts ON points(ts)")
        createCameras(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE points ADD COLUMN acc REAL")
            createCameras(db)
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE events ADD COLUMN note TEXT")
            db.execSQL("ALTER TABLE events ADD COLUMN source TEXT")
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE events ADD COLUMN addr TEXT")
        }
        if (oldVersion < 5 && newVersion >= 5) {
            // 기존 행은 채우지 않는다 (NULL = 업데이트 전 기록, 플랫폼 미확인)
            db.execSQL("ALTER TABLE events ADD COLUMN app TEXT")
        }
        if (oldVersion < 7) {
            // 후면 카메라 고정 목록 적용 (이름 기준, 직접 추가한 카메라는 그대로)
            applyFixedCameras(db)
        }
    }

    // ---------- 후면 단속 카메라 ----------

    /** 고정 카메라 한 대: 좌표, 제한속도(km), 단속 방향(차가 가는 방향, 북=0°) */
    private data class FixedCam(val name: String, val lat: Double, val lng: Double, val speed: Int, val dir: Int)

    /**
     * 강남·서초 후면 단속 카메라 고정 목록 (버전 7, 2026-12-26 PC 편집 페이지에서 거리뷰로 31대 모두 확인).
     * 개인용·배포용이 같은 값을 쓴다. 방향은 부채꼴(±60°)이라 반대 방향으로 갈 때는 안 울린다.
     * 고칠 때: riderlog-app/cams/ 에서 내보낸 값으로 바꾸고 VERSION 을 올려 applyFixedCameras 를 다시 부른다.
     */
    private val fixedCameras = listOf(
        FixedCam("매헌지하차도 (코스트코 양재점 앞)", 37.4610631, 127.0370285, 50, 53),
        FixedCam("강남대로 양재역 남쪽", 37.4786205, 127.0382654, 50, 171),
        FixedCam("남부터미널역 사거리", 37.4833285, 127.0171946, 50, 156),
        FixedCam("효령로 국제전자센터 북쪽", 37.485309, 127.017888, 50, 81),
        FixedCam("남부순환로 서울연구원 앞", 37.4827169, 127.0213666, 60, 86),
        FixedCam("서초3동 SC제일은행 앞", 37.4873836, 127.0096753, 50, 160),
        FixedCam("서운로 서운중학교 북쪽", 37.4950529, 127.0252682, 30, 329),
        FixedCam("서이초등학교 서쪽", 37.4913969, 127.0247273, 30, 70),
        FixedCam("방배본동 주민센터 남쪽", 37.4916604, 126.9873507, 30, 237),
        FixedCam("방배초등학교 앞 (7호선 내방역 서쪽)", 37.4856613, 126.9855347, 50, 85),
        FixedCam("방배1동 주민센터 앞", 37.4835919, 126.996147, 50, 156),
        FixedCam("방배역 북쪽", 37.4812224, 126.9964773, 50, 245),
        FixedCam("이수중학교 앞", 37.4811432, 126.9883725, 30, 331),
        FixedCam("방배 2호선 남쪽 (동덕여고 서쪽)", 37.4754744, 126.9878354, 50, 284),
        FixedCam("잠원동 라이프미성2차 앞", 37.5230945, 127.0200412, 50, 239),
        FixedCam("잠원로 오티에르반포 앞 ①", 37.5201727, 127.0143622, 50, 234),
        FixedCam("잠원로 오티에르반포 앞 ②", 37.5196071, 127.0138504, 50, 55),
        FixedCam("잠원역 서쪽", 37.5124273, 127.0106965, 30, 60),
        FixedCam("반포역 서쪽 ①", 37.5077203, 127.0094274, 50, 248),
        FixedCam("반포역 ②", 37.5078796, 127.0111819, 50, 77),
        FixedCam("신반포2차 앞 (반포한강공원 방향)", 37.507807, 126.999576, 50, 163),
        FixedCam("신반포역", 37.5035213, 126.9956808, 50, 243),
        FixedCam("서울세화초 북쪽", 37.5023495, 126.9912224, 50, 249),
        FixedCam("서초소방서 앞", 37.49827, 126.991416, 50, 271),
        FixedCam("학동초등학교 앞", 37.5127169, 127.0428825, 50, 165),
        FixedCam("역삼 아르누보씨티 북쪽", 37.5045755, 127.0417038, 50, 156),
        FixedCam("대치4동 (선릉역 남쪽)", 37.5013147, 127.0530136, 50, 249),
        FixedCam("강남세브란스병원 앞", 37.4939126, 127.0461939, 50, 68),
        FixedCam("개포우성1차 앞 (양재천)", 37.4902551, 127.0621339, 30, 255),
        FixedCam("개포주공6단지 앞", 37.486491, 127.068674, 30, 81),
        FixedCam("써밋옆", 37.5022864, 127.0235752, 30, 161)
    )

    private fun createCameras(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS cameras(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, lat REAL NOT NULL, lng REAL NOT NULL, speed INTEGER, confirmed INTEGER NOT NULL DEFAULT 0)")
        applyFixedCameras(db)
    }

    /** 이름이 같은 카메라는 고정값으로 맞추고, 없으면 넣는다. 사용자가 직접 추가한(이름이 다른) 카메라는 건드리지 않는다. */
    private fun applyFixedCameras(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS cam_fixed_dir(cam_id INTEGER PRIMARY KEY, dir INTEGER NOT NULL)")
        for (f in fixedCameras) {
            val cv = ContentValues()
            cv.put("lat", f.lat)
            cv.put("lng", f.lng)
            cv.put("speed", f.speed)
            cv.put("confirmed", 1)
            val old = db.rawQuery("SELECT id FROM cameras WHERE name=? ORDER BY id LIMIT 1", arrayOf(f.name)).use { c -> if (c.moveToFirst()) c.getLong(0) else -1L }
            val id = if (old >= 0) {
                db.update("cameras", cv, "id=?", arrayOf(old.toString()))
                old
            } else {
                cv.put("name", f.name)
                db.insertOrThrow("cameras", null, cv)
            }
            db.execSQL("INSERT OR REPLACE INTO cam_fixed_dir(cam_id, dir) VALUES(?, ?)", arrayOf<Any>(id, f.dir))
        }
    }

    data class Cam(val id: Long, val name: String, val lat: Double, val lng: Double, val speed: Int, val confirmed: Boolean)

    fun cameras(): List<Cam> {
        val out = ArrayList<Cam>()
        readableDatabase.rawQuery("SELECT id, name, lat, lng, speed, confirmed FROM cameras ORDER BY id", null).use { c ->
            while (c.moveToNext()) {
                out.add(Cam(c.getLong(0), c.getString(1), c.getDouble(2), c.getDouble(3), if (c.isNull(4)) 0 else c.getInt(4), c.getInt(5) == 1))
            }
        }
        return out
    }

    fun camerasJson(): String {
        val arr = JSONArray()
        for (k in cameras()) {
            arr.put(
                JSONObject().put("id", k.id).put("name", k.name).put("lat", k.lat).put("lng", k.lng)
                    .put("speed", k.speed).put("confirmed", k.confirmed)
            )
        }
        return arr.toString()
    }

    fun addCamera(name: String, lat: Double, lng: Double, speed: Int): Long {
        val cv = ContentValues()
        cv.put("name", name)
        cv.put("lat", lat)
        cv.put("lng", lng)
        cv.put("speed", speed)
        cv.put("confirmed", 1)
        return writableDatabase.insert("cameras", null, cv)
    }

    fun updateCamera(id: Long, json: String) {
        val j = JSONObject(json)
        val cv = ContentValues()
        if (j.has("name")) cv.put("name", j.getString("name"))
        if (j.has("lat")) cv.put("lat", j.getDouble("lat"))
        if (j.has("lng")) cv.put("lng", j.getDouble("lng"))
        if (j.has("speed")) cv.put("speed", j.getInt("speed"))
        if (j.has("confirmed")) cv.put("confirmed", if (j.getBoolean("confirmed")) 1 else 0)
        if (cv.size() > 0) writableDatabase.update("cameras", cv, "id=?", arrayOf(id.toString()))
    }

    fun deleteCamera(id: Long) {
        writableDatabase.delete("cameras", "id=?", arrayOf(id.toString()))
    }

    /** 사용자가 지도에서 지정한 단속 방향(°)을 저장. 공식 보정값과 같은 표를 쓴다. */
    fun setCamDir(id: Long, dir: Int) {
        writableDatabase.execSQL("CREATE TABLE IF NOT EXISTS cam_fixed_dir(cam_id INTEGER PRIMARY KEY, dir INTEGER NOT NULL)")
        writableDatabase.execSQL("INSERT OR REPLACE INTO cam_fixed_dir(cam_id, dir) VALUES(?, ?)", arrayOf<Any>(id, ((dir % 360) + 360) % 360))
    }

    /** 지정 방향을 지워 자동 학습으로 되돌린다. */
    fun clearCamDir(id: Long) {
        try { writableDatabase.execSQL("DELETE FROM cam_fixed_dir WHERE cam_id=?", arrayOf<Any>(id)) } catch (e: Exception) {}
    }

    // ---------- 운행 ----------

    fun openShiftId(): Long? {
        readableDatabase.rawQuery("SELECT id FROM shifts WHERE end_ts IS NULL ORDER BY id DESC LIMIT 1", null).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else null
        }
    }

    /** 가장 최근 운행(열려 있든 닫혔든). 일시정지·운행 밖 배민 기록을 붙일 곳 (2026-12-19) */
    fun lastShiftId(): Long? {
        readableDatabase.rawQuery("SELECT id FROM shifts ORDER BY id DESC LIMIT 1", null).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else null
        }
    }

    fun firstShiftStart(): Long? {
        readableDatabase.rawQuery("SELECT MIN(start_ts) FROM shifts", null).use { c ->
            return if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }

    /** 이 운행의 마지막 배달 기록 시각 (없으면 0) */
    fun lastWorkEvent(id: Long): Long =
        readableDatabase.rawQuery("SELECT MAX(ts) FROM events WHERE shift_id=? AND type IN ('ACCEPT','ARRIVE','READY','PICKUP','DELIVER')", arrayOf(id.toString())).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L }

    fun openShiftStart(): Long? {
        readableDatabase.rawQuery("SELECT start_ts FROM shifts WHERE end_ts IS NULL ORDER BY id DESC LIMIT 1", null).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else null
        }
    }

    fun startShift(ts: Long): Long {
        openShiftId()?.let { return it }
        val cv = ContentValues()
        cv.put("start_ts", ts)
        return writableDatabase.insert("shifts", null, cv)
    }

    /** 이 운행에 기록된 이벤트 수 (카메라 통과 기록은 빼고) */
    fun shiftActivity(id: Long): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM events WHERE shift_id=? AND type<>'CAMPASS'", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }

    /** 테스트로 켰다 끈 운행을 통째로 지움 (운행·GPS·카메라 통과 기록) */
    fun deleteShift(id: Long) {
        val d = writableDatabase
        d.beginTransaction()
        try {
            val a = arrayOf(id.toString())
            d.delete("events", "shift_id=?", a)
            d.delete("points", "shift_id=?", a)
            try { d.delete("trips", "shift_id=?", a) } catch (e: Exception) {}
            d.delete("shifts", "id=?", a)
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    /** 예전에 남은 테스트 운행 정리: 5분 미만 + 배달 기록 하나도 없는 운행. 지운 개수 */
    fun purgeTestShifts(): Int {
        val ids = ArrayList<Long>()
        readableDatabase.rawQuery(
            "SELECT s.id FROM shifts s WHERE s.end_ts IS NOT NULL AND s.end_ts - s.start_ts < 300000 " +
                "AND NOT EXISTS (SELECT 1 FROM events e WHERE e.shift_id = s.id AND e.type <> 'CAMPASS')", null
        ).use { c -> while (c.moveToNext()) ids.add(c.getLong(0)) }
        for (i in ids) deleteShift(i)
        return ids.size
    }

    /** 같은 배달 완료가 다시 읽힌 것인지: 5분 안에 같은 금액, 주문코드가 없거나 같음 */
    fun isDupDeliver(shift: Long, ts: Long, amount: Int?, note: String?): Boolean {
        if (amount == null) return false
        readableDatabase.rawQuery(
            "SELECT note FROM events WHERE shift_id=? AND type='DELIVER' AND amount=? AND ts BETWEEN ? AND ?",
            arrayOf(shift.toString(), amount.toString(), (ts - 300_000L).toString(), (ts + 1000L).toString())
        ).use { c ->
            while (c.moveToNext()) {
                val n = if (c.isNull(0)) null else c.getString(0)
                if (note == null || n == null || (orderCode(n) ?: n) == (orderCode(note) ?: note)) return true
            }
        }
        return false
    }

    /** 같은 금액(가게를 알면 같은 가게) 완료가 ±window 안에 있으면 true */
    fun hasDeliverLike(shift: Long, ts: Long, amount: Int?, storeId: Long?, window: Long): Boolean {
        if (amount == null) return false
        val q = "SELECT 1 FROM events WHERE shift_id=? AND type='DELIVER' AND amount=? AND ts BETWEEN ? AND ?" +
            (if (storeId != null) " AND (store_id=? OR store_id IS NULL)" else "") + " LIMIT 1"
        val args = arrayListOf(shift.toString(), amount.toString(), (ts - window).toString(), (ts + window).toString())
        if (storeId != null) args.add(storeId.toString())
        readableDatabase.rawQuery(q, args.toTypedArray()).use { c -> return c.moveToFirst() }
    }

    /** 이미 쌓인 중복 완료 지우기 (코드 없는 완료가 5분 안 같은 금액 완료 뒤에 있으면) */
    fun purgeDupDelivers(): Int {
        val ids = ArrayList<Long>()
        readableDatabase.rawQuery(
            "SELECT a.id FROM events a WHERE a.type='DELIVER' AND a.note IS NULL AND a.amount IS NOT NULL AND EXISTS (SELECT 1 FROM events b WHERE b.type='DELIVER' AND b.id<>a.id AND b.amount=a.amount AND b.ts<=a.ts AND b.ts>=a.ts-300000)", null
        ).use { c -> while (c.moveToNext()) ids.add(c.getLong(0)) }
        for (i in ids) writableDatabase.delete("events", "id=?", arrayOf(i.toString()))
        return ids.size
    }

    fun endShift(ts: Long) {
        val cv = ContentValues()
        cv.put("end_ts", ts)
        writableDatabase.update("shifts", cv, "end_ts IS NULL", null)
    }

    // ---------- GPS ----------

    fun addPoint(shift: Long, ts: Long, lat: Double, lng: Double, speed: Float?, acc: Float? = null) {
        val cv = ContentValues()
        if (acc != null) cv.put("acc", acc.toDouble())
        cv.put("shift_id", shift)
        cv.put("ts", ts)
        cv.put("lat", lat)
        cv.put("lng", lng)
        if (speed != null) cv.put("speed", speed.toDouble())
        writableDatabase.insert("points", null, cv)
    }

    // ---------- 버튼 기록 ----------

    /** 같은 종류 기록이 ±window 안에 이미 있으면 true (오버레이 버튼과 자동 인식 중복 방지) */
    /**
     * 주문번호가 있으면 같은 번호(또는 번호 없는 버튼 기록)만 중복으로 본다.
     * 묶음 배달에서 다른 주문의 같은 단계가 60초 안에 연달아 와도 버리지 않기 위해서.
     */
    fun hasNear(shift: Long, type: String, ts: Long, window: Long, code: String?): Boolean {
        if (code == null) return hasNear(shift, type, ts, window)
        readableDatabase.rawQuery(
            "SELECT 1 FROM events WHERE shift_id=? AND type=? AND ts BETWEEN ? AND ? AND (source IS NULL OR note=? OR note=?) LIMIT 1",
            arrayOf(shift.toString(), type, (ts - window).toString(), (ts + window).toString(), code, "$code · 추정")
        ).use { c -> return c.moveToFirst() }
    }

    fun hasNear(shift: Long, type: String, ts: Long, window: Long): Boolean {
        readableDatabase.rawQuery(
            "SELECT 1 FROM events WHERE shift_id=? AND type=? AND ts BETWEEN ? AND ? LIMIT 1",
            arrayOf(shift.toString(), type, (ts - window).toString(), (ts + window).toString())
        ).use { c -> return c.moveToFirst() }
    }

    fun storeByName(name: String): Long? {
        readableDatabase.rawQuery("SELECT id FROM stores WHERE name=? ORDER BY id LIMIT 1", arrayOf(name)).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else null
        }
    }

    /** 고객 전달지 주소는 7일 지나면 지움 (오배달 확인용으로만 잠시 보관) */
    fun purgeDropAddresses() {
        val cv = ContentValues()
        cv.putNull("addr")
        writableDatabase.update(
            "events", cv, "addr IS NOT NULL AND type IN ('OFFER','ACCEPT','DELIVER') AND ts < ?",
            arrayOf((System.currentTimeMillis() - 7 * 24 * 3600_000L).toString())
        )
    }

    fun addAutoEvent(shift: Long, ts: Long, type: String, lat: Double?, lng: Double?, storeId: Long?, amount: Int?, note: String?, addr: String? = null, app: String? = null): Long {
        val cv = ContentValues()
        if (addr != null) cv.put("addr", addr)
        if (app != null && hasApp) cv.put("app", app)
        cv.put("shift_id", shift)
        cv.put("ts", ts)
        cv.put("type", type)
        if (lat != null) cv.put("lat", lat)
        if (lng != null) cv.put("lng", lng)
        if (storeId != null) cv.put("store_id", storeId)
        if (amount != null) cv.put("amount", amount)
        if (note != null) cv.put("note", note)
        cv.put("source", "auto")
        return writableDatabase.insert("events", null, cv)
    }

    fun addEvent(shift: Long, ts: Long, type: String, lat: Double?, lng: Double?, app: String? = null): Long {
        val cv = ContentValues()
        if (app != null && hasApp) cv.put("app", app)
        cv.put("shift_id", shift)
        cv.put("ts", ts)
        cv.put("type", type)
        if (lat != null) cv.put("lat", lat)
        if (lng != null) cv.put("lng", lng)
        return writableDatabase.insert("events", null, cv)
    }

    fun setEventStore(eventId: Long, storeId: Long) {
        val cv = ContentValues()
        cv.put("store_id", storeId)
        writableDatabase.update("events", cv, "id=?", arrayOf(eventId.toString()))
    }

    fun setAmount(eventId: Long, amount: Int?) {
        val cv = ContentValues()
        if (amount == null) cv.putNull("amount") else cv.put("amount", amount)
        writableDatabase.update("events", cv, "id=?", arrayOf(eventId.toString()))
    }

    fun deleteEvent(eventId: Long) {
        writableDatabase.delete("events", "id=?", arrayOf(eventId.toString()))
    }

    /** 이번 운행의 마지막 기록을 지우고 그 종류를 돌려준다 */
    fun deleteLastEvent(shift: Long): String? {
        readableDatabase.rawQuery(
            "SELECT id, type FROM events WHERE shift_id=? ORDER BY ts DESC, id DESC LIMIT 1",
            arrayOf(shift.toString())
        ).use { c ->
            if (!c.moveToFirst()) return null
            val id = c.getLong(0)
            val type = c.getString(1)
            deleteEvent(id)
            return type
        }
    }

    fun countEvents(shift: Long, type: String): Int {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM events WHERE shift_id=? AND type=?",
            arrayOf(shift.toString(), type)
        ).use { c -> return if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    /** 최근 '가게 도착'에 붙은 가게 (픽업 위치에서 가게를 못 찾았을 때 사용) */
    fun recentArriveStore(shift: Long, since: Long): Long? {
        readableDatabase.rawQuery(
            "SELECT store_id FROM events WHERE shift_id=? AND type='ARRIVE' AND ts>=? AND store_id IS NOT NULL ORDER BY ts DESC LIMIT 1",
            arrayOf(shift.toString(), since.toString())
        ).use { c -> return if (c.moveToFirst()) c.getLong(0) else null }
    }

    // ---------- 가게 ----------

    fun nearestStore(lat: Double, lng: Double): Pair<Long, String>? {
        var best: Pair<Long, String>? = null
        var bestDist = STORE_RADIUS_M
        readableDatabase.rawQuery("SELECT id, name, lat, lng FROM stores", null).use { c ->
            while (c.moveToNext()) {
                val d = dist(lat, lng, c.getDouble(2), c.getDouble(3))
                if (d <= bestDist) {
                    bestDist = d
                    best = Pair(c.getLong(0), c.getString(1))
                }
            }
        }
        return best
    }

    fun addStore(name: String, lat: Double, lng: Double): Long {
        val cv = ContentValues()
        cv.put("name", name)
        cv.put("lat", lat)
        cv.put("lng", lng)
        return writableDatabase.insert("stores", null, cv)
    }

    fun renameStore(id: Long, name: String) {
        val cv = ContentValues()
        cv.put("name", name)
        writableDatabase.update("stores", cv, "id=?", arrayOf(id.toString()))
    }

    fun unnamedCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM stores WHERE name LIKE '이름 없음%'", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    // ---------- 화면용 데이터 ----------

    private fun storesJson(): JSONArray {
        val arr = JSONArray()
        readableDatabase.rawQuery("SELECT id, name, lat, lng FROM stores ORDER BY id", null).use { c ->
            while (c.moveToNext()) {
                val j = JSONObject()
                j.put("id", c.getLong(0))
                j.put("name", c.getString(1))
                j.put("lat", c.getDouble(2))
                j.put("lng", c.getDouble(3))
                arr.put(j)
            }
        }
        return arr
    }

    private fun shiftsJson(from: Long, to: Long): JSONArray {
        val arr = JSONArray()
        readableDatabase.rawQuery(
            "SELECT id, start_ts, end_ts FROM shifts WHERE start_ts < ? AND (end_ts IS NULL OR end_ts > ?) ORDER BY start_ts",
            arrayOf(to.toString(), from.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val j = JSONObject()
                j.put("id", c.getLong(0))
                j.put("start", c.getLong(1))
                j.put("end", if (c.isNull(2)) JSONObject.NULL else c.getLong(2))
                arr.put(j)
            }
        }
        return arr
    }

    private fun eventsJson(from: Long, to: Long): JSONArray {
        val arr = JSONArray()
        readableDatabase.rawQuery(
            "SELECT id, shift_id, ts, type, lat, lng, store_id, amount, note, source, addr" + (if (hasApp) ", app" else "") + " FROM events WHERE ts >= ? AND ts < ? ORDER BY ts, id",
            arrayOf(from.toString(), to.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val j = JSONObject()
                j.put("id", c.getLong(0))
                j.put("shift", c.getLong(1))
                j.put("ts", c.getLong(2))
                j.put("type", c.getString(3))
                j.put("lat", if (c.isNull(4)) JSONObject.NULL else c.getDouble(4))
                j.put("lng", if (c.isNull(5)) JSONObject.NULL else c.getDouble(5))
                j.put("store", if (c.isNull(6)) JSONObject.NULL else c.getLong(6))
                j.put("amount", if (c.isNull(7)) JSONObject.NULL else c.getInt(7))
                j.put("note", if (c.isNull(8)) JSONObject.NULL else c.getString(8))
                j.put("src", if (c.isNull(9)) "button" else c.getString(9))
                j.put("addr", if (c.isNull(10)) JSONObject.NULL else c.getString(10))
                // app 은 값이 있을 때만 넣는다 → 업데이트 전 날짜의 JSON 은 한 바이트도 바뀌지 않음
                if (hasApp && !c.isNull(11)) j.put("app", c.getString(11))
                arr.put(j)
            }
        }
        return arr
    }

    /**
     * 주행 거리(m)를 1시간 단위로 묶어서 돌려줌 {"시작시각ms": 미터}.
     * GPS 흔들림을 막으려고 직전 기준점에서 20m 이상 움직였을 때만 더하고,
     * 정확도가 나쁜 점(35m 초과)과 시속 144km를 넘는 튀는 값은 버린다.
     */
    fun kmJson(from: Long, to: Long): JSONObject {
        val o = JSONObject()
        var aLat = 0.0
        var aLng = 0.0
        var aTs = 0L
        var has = false
        var shift = -1L
        readableDatabase.rawQuery(
            "SELECT shift_id, ts, lat, lng, acc FROM points WHERE ts >= ? AND ts < ? ORDER BY ts",
            arrayOf(from.toString(), to.toString())
        ).use { c ->
            while (c.moveToNext()) {
                if (!c.isNull(4) && c.getDouble(4) > 35) continue
                val sid = c.getLong(0)
                val ts = c.getLong(1)
                val lat = c.getDouble(2)
                val lng = c.getDouble(3)
                if (!has || sid != shift || ts - aTs > 180000) {
                    aLat = lat; aLng = lng; aTs = ts; has = true; shift = sid
                    continue
                }
                val d = dist(aLat, aLng, lat, lng)
                if (d < 20) {
                    aTs = ts
                    continue
                }
                val dt = (ts - aTs) / 1000.0
                if (dt <= 0 || d / dt > 40) {
                    aLat = lat; aLng = lng; aTs = ts
                    continue
                }
                val bucket = (ts - ts % 3600000L).toString()
                o.put(bucket, o.optDouble(bucket, 0.0) + d)
                aLat = lat; aLng = lng; aTs = ts
            }
        }
        return o
    }

    fun dataJson(from: Long, to: Long): String {
        val o = JSONObject()
        o.put("km", kmJson(from, to))
        o.put("shifts", shiftsJson(from, to))
        o.put("events", eventsJson(from, to))
        o.put("stores", storesJson())
        return o.toString()
    }

    /** 지도용 이동 경로. 너무 많으면 솎아서 최대 약 4000개 */
    fun trackJson(from: Long, to: Long): String {
        val pts = ArrayList<DoubleArray>()
        readableDatabase.rawQuery(
            "SELECT ts, lat, lng FROM points WHERE ts >= ? AND ts < ? ORDER BY ts",
            arrayOf(from.toString(), to.toString())
        ).use { c ->
            while (c.moveToNext()) pts.add(doubleArrayOf(c.getLong(0).toDouble(), c.getDouble(1), c.getDouble(2)))
        }
        // 하루 최대 약 2만 점(4초 간격 22시간) — 4천 점이면 긴 날은 3점 중 1점만 갔음 (2026-12-11 v125)
        val step = maxOf(1, pts.size / 20000)
        val arr = JSONArray()
        var i = 0
        while (i < pts.size) {
            val p = pts[i]
            val j = JSONArray()
            j.put(p[0].toLong())
            j.put(p[1])
            j.put(p[2])
            arr.put(j)
            i += step
        }
        return arr.toString()
    }

    /** 전체 백업 / 분석용 내보내기 */
    fun exportJson(): String {
        val o = JSONObject()
        o.put("exportedAt", System.currentTimeMillis())
        o.put("shifts", shiftsJson(0, Long.MAX_VALUE))
        o.put("events", eventsJson(0, Long.MAX_VALUE))
        o.put("stores", storesJson())
        val pts = JSONArray()
        readableDatabase.rawQuery("SELECT shift_id, ts, lat, lng, speed FROM points ORDER BY ts", null).use { c ->
            while (c.moveToNext()) {
                val j = JSONArray()
                j.put(c.getLong(0))
                j.put(c.getLong(1))
                j.put(c.getDouble(2))
                j.put(c.getDouble(3))
                j.put(if (c.isNull(4)) JSONObject.NULL else c.getDouble(4))
                pts.put(j)
            }
        }
        o.put("points", pts)
        return o.toString()
    }
}
