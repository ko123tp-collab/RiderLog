package com.rider.log

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/**
 * 지도·도감 데이터.
 * - 150m 칸 격자(강남·서초 행정동 경계 포함)는 assets/atlas/atlas.json
 * - cellvisits: 칸별 방문 일수·처음/마지막 방문 (GPS 점을 조금씩 이어서 처리)
 * - trips: 배달 건별 (가게, 배달료, 거리, 대기 포함 소요 시간, 픽업·전달 칸)
 * - 보너스 경험치: 탐험·모험·안전은 하루 상한, 업적은 마일스톤마다
 */
object Atlas {

    private const val PREFS = "atlas"
    const val CYCLE_CAP = 60 * 60_000L      // 배달 한 건에 붙는 대기 포함 시간 상한 (긴 휴식 제외)
    const val LONG_TRIP_M = 4000            // 장거리 배달 기준
    const val DAILY_BONUS_CAP = 12_000L     // 탐험·모험·안전 경험치 하루 상한
    const val XP_NEW_STORE = 2_000L
    const val XP_NEW_CELL = 50L
    const val XP_LONG_TRIP = 1_000L
    const val XP_SAFE = 200L
    const val XP_MILESTONE = 10_000L

    class Grid(
        val lat0: Double, val lng0: Double, val dlat: Double, val dlng: Double, val rows: Int, val cols: Int,
        val grid: Array<String>, val names: List<String>, val gus: List<String>, val cellsIn: IntArray, val targets: DoubleArray,
        val ver: Int = 1
    ) {
        fun cell(lat: Double, lng: Double): Int? {
            val r = Math.floor((lat - lat0) / dlat).toInt()
            val c = Math.floor((lng - lng0) / dlng).toInt()
            if (r < 0 || r >= rows || c < 0 || c >= cols) return null
            return r * cols + c
        }
        fun dong(cell: Int): Int {
            val r = cell / cols
            val c = cell % cols
            if (r < 0 || r >= rows) return -1
            val ch = grid[r][c]
            return if (ch == '.') -1 else ch.code - 48
        }
        val total: Int get() = cellsIn.sum()
    }

    @Volatile
    private var gridCache: Grid? = null

    fun grid(ctx: Context): Grid {
        gridCache?.let { return it }
        val j = JSONObject(ctx.assets.open("atlas/atlas.json").bufferedReader().use { it.readText() })
        val ga = j.getJSONArray("grid")
        val ds = j.getJSONArray("dongs")
        val g = Grid(
            j.getDouble("lat0"), j.getDouble("lng0"), j.getDouble("dlat"), j.getDouble("dlng"), j.getInt("rows"), j.getInt("cols"),
            Array(ga.length()) { ga.getString(it) },
            List(ds.length()) { ds.getJSONObject(it).getString("name") },
            List(ds.length()) { ds.getJSONObject(it).getString("gu") },
            IntArray(ds.length()) { ds.getJSONObject(it).getInt("cells") },
            DoubleArray(ds.length()) { ds.getJSONObject(it).getDouble("target") },
            j.optInt("ver", 1)
        )
        gridCache = g
        return g
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun db(ctx: Context): SQLiteDatabase {
        val w = Db.get(ctx).writableDatabase
        w.execSQL("CREATE TABLE IF NOT EXISTS cellvisits(cell INTEGER PRIMARY KEY, days INTEGER NOT NULL, first INTEGER NOT NULL, last INTEGER NOT NULL, lastday INTEGER NOT NULL)")
        w.execSQL(
            "CREATE TABLE IF NOT EXISTS trips(deliver_id INTEGER PRIMARY KEY, shift_id INTEGER NOT NULL, ts INTEGER NOT NULL, store_id INTEGER, fare INTEGER, " +
                "accept_ts INTEGER, arrive_ts INTEGER, pickup_ts INTEGER, cycle_ms INTEGER, dist_m INTEGER, pick_cell INTEGER, drop_cell INTEGER)"
        )
        w.execSQL("CREATE INDEX IF NOT EXISTS idx_trips_store ON trips(store_id)")
        return w
    }

    /** 가게 이름 바꾸기·금액 수정·기록 삭제·가게 합치기 뒤에는 배달 건을 처음부터 다시 계산 */
    fun invalidate(ctx: Context) {
        prefs(ctx).edit().putLong("ev", 0L).apply()
        prefs(ctx).let { p -> p.edit().apply { p.all.keys.filter { it.startsWith("dw_") }.forEach { remove(it) } }.apply() }
    }

    private fun scalar(d: SQLiteDatabase, sql: String, vararg a: String): Long {
        d.rawQuery(sql, arrayOf(*a)).use { c -> return if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L }
    }

    // ---------------- 갱신 ----------------

    @Synchronized
    fun refresh(ctx: Context) {
        val d = db(ctx)
        val g = grid(ctx)
        val p = prefs(ctx)
        // 1) 칸 방문
        val lastPt = p.getLong("pt", 0L)
        var maxPt = lastPt
        val m = HashMap<Int, LongArray>()
        d.rawQuery("SELECT cell, days, first, last, lastday FROM cellvisits", null).use { c ->
            while (c.moveToNext()) m[c.getInt(0)] = longArrayOf(c.getLong(1), c.getLong(2), c.getLong(3), c.getLong(4))
        }
        val dirty = HashSet<Int>()
        var dayFrom = 0L
        var dayTo = -1L
        d.rawQuery("SELECT id, ts, lat, lng FROM points WHERE id > ? AND (acc IS NULL OR acc <= 40) ORDER BY id", arrayOf(lastPt.toString())).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val ts = c.getLong(1)
                if (id > maxPt) maxPt = id
                val cell = g.cell(c.getDouble(2), c.getDouble(3)) ?: continue
                if (ts < dayFrom || ts >= dayTo) { dayFrom = Game.dayStart(ts); dayTo = dayFrom + 24 * 3600_000L }
                val v = m.getOrPut(cell) { longArrayOf(0, ts, ts, -1) }
                if (v[3] != dayFrom) { v[0]++; v[3] = dayFrom }
                if (ts < v[1]) v[1] = ts
                if (ts > v[2]) v[2] = ts
                dirty.add(cell)
            }
        }
        if (dirty.isNotEmpty()) {
            d.beginTransaction()
            try {
                for (cell in dirty) {
                    val v = m[cell] ?: continue
                    val cv = ContentValues()
                    cv.put("cell", cell); cv.put("days", v[0]); cv.put("first", v[1]); cv.put("last", v[2]); cv.put("lastday", v[3])
                    d.insertWithOnConflict("cellvisits", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
                d.setTransactionSuccessful()
            } finally { d.endTransaction() }
        }
        p.edit().putLong("pt", maxPt).apply()

        // 2) 배달 건
        val lastEv = p.getLong("ev", 0L)
        val maxEv = scalar(d, "SELECT MAX(id) FROM events")
        if (maxEv != lastEv) {
            val shifts = ArrayList<Long>()
            val q = if (lastEv == 0L) "SELECT id FROM shifts" else "SELECT DISTINCT shift_id FROM events WHERE id > ?"
            d.rawQuery(q, if (lastEv == 0L) null else arrayOf(lastEv.toString())).use { c -> while (c.moveToNext()) shifts.add(c.getLong(0)) }
            // 새 매칭(V2)은 이 버전 첫 실행 뒤 시작한 운행부터. 그 전 운행은 기존 규칙 그대로(다시 만들어도 같음)
            // ⚠️ 동결: matchV2From 값과 이 판정 방식을 바꾸면 과거 운행이 다른 규칙으로 다시 계산돼 경험치·레벨이 바뀐다.
            var v2From = p.getLong("matchV2From", -1L)
            if (v2From < 0) {
                v2From = scalar(d, "SELECT IFNULL(MAX(id),0) FROM shifts") + 1
                p.edit().putLong("matchV2From", v2From).apply()
            }
            d.beginTransaction()
            try {
                if (lastEv == 0L) d.delete("trips", null, null)
                for (s in shifts) rebuildShift(d, g, s, s >= v2From)
                d.setTransactionSuccessful()
            } finally { d.endTransaction() }
            p.edit().putLong("ev", maxEv).apply()
        }
        // 3) 보너스 경험치 (캐시)
        p.edit().putLong("bonus", computeBonus(ctx, d).getLong("total")).apply()
    }

    private class T(var accept: Long? = null, var arrive: Long? = null, var pickup: Long? = null, var store: Long? = null, var lat: Double? = null, var lng: Double? = null, var code: String? = null)

    /**
     * 도감·경험치용 주문 짝 맞추기. v2=false: 기존 규칙(matchLegacy). v2=true: 주문번호 먼저 연결, 거리는 앞 배달 완료 뒤부터.
     *
     * ⚠️ 동결 (2026-12-04 마스터 결정) — 다른 AI·개발자도 반드시 지킬 것
     * - v2=false(옛 규칙) 줄은 한 글자도 바꾸지 않는다. 기록 수정·가게 합치기 때 invalidate()로 과거 운행 전체를
     *   다시 계산하므로, 옛 규칙을 바꾸면 과거 장거리 경험치·업적·모험가 능력치·레벨이 즉시 달라진다.
     * - v2=true 규칙을 바꾸는 것도 경험치가 바뀌는 일이라 마스터 승인이 먼저다. 바꿀 때는 새 버전 표시(matchV2From 같은)를 두고
     *   "그 뒤 운행부터"만 적용한다.
     * - 이 함수는 index.html buildTrips()와 목적이 다르다(화면 분석 vs 완료 1건 = 1행 채점표). 합치거나 서로 맞추지 않는다.
     *   차이표: docs/ARCHITECTURE.md "주문 짝 맞추기는 세 곳".
     * - 장거리(4km) 기준 거리는 픽업 뒤(옛 규칙)·max(픽업/수락, 앞 완료)(V2)부터다. 가게까지 가는 길은 넣지 않는다(마스터 결정, 유지).
     * - 주문번호 읽기는 Db.orderCode()를 쓴다. 그 규칙은 JS·Python과 같아야 하며 tools/test/parity.test.mjs가 검사한다.
     */
    private fun rebuildShift(d: SQLiteDatabase, g: Grid, shift: Long, v2: Boolean = false) {
        d.delete("trips", "shift_id=?", arrayOf(shift.toString()))
        var start = 0L
        var end = Long.MAX_VALUE
        d.rawQuery("SELECT start_ts, end_ts FROM shifts WHERE id=?", arrayOf(shift.toString())).use { c ->
            if (c.moveToFirst()) { start = c.getLong(0); end = if (c.isNull(1)) Long.MAX_VALUE else c.getLong(1) }
        }
        val storeLoc = HashMap<Long, DoubleArray>()
        d.rawQuery("SELECT id, lat, lng FROM stores", null).use { c -> while (c.moveToNext()) storeLoc[c.getLong(0)] = doubleArrayOf(c.getDouble(1), c.getDouble(2)) }
        val open = ArrayList<T>()
        val rows = ArrayList<ContentValues>()
        val distFrom = ArrayList<Long?>() // V2: 거리 계산 시작 = max(픽업 또는 수락, 앞 배달 완료)
        var prevDeliver = start
        d.rawQuery("SELECT id, ts, type, store_id, amount, lat, lng, note FROM events WHERE shift_id=? ORDER BY ts, id", arrayOf(shift.toString())).use { c ->
            while (c.moveToNext()) {
                val ts = c.getLong(1)
                val type = c.getString(2)
                val store = if (c.isNull(3)) null else c.getLong(3)
                val lat = if (c.isNull(5)) null else c.getDouble(5)
                val lng = if (c.isNull(6)) null else c.getDouble(6)
                val match = { t: T -> store == null || t.store == null || t.store == store }
                val code = if (v2) Db.orderCode(if (c.isNull(7)) null else c.getString(7)) else null
                when (type) {
                    "ACCEPT" -> open.add(T(accept = ts))
                    "ARRIVE", "PICKUP" -> {
                        val empty = { t: T -> if (type == "ARRIVE") t.arrive == null else t.pickup == null }
                        val t = (if (code != null) open.firstOrNull { it.code == code } ?: open.firstOrNull { it.code == null && empty(it) && match(it) }
                                 else open.firstOrNull { empty(it) && match(it) }) ?: T().also { open.add(it) }
                        if (code != null) t.code = code
                        if (type == "ARRIVE") t.arrive = ts else t.pickup = ts
                        if (store != null) t.store = store
                        if (t.lat == null && lat != null) { t.lat = lat; t.lng = lng }
                    }
                    "DELIVER" -> {
                        // ⚠️ 첫 줄(!v2)이 옛 규칙. 동결 — 위 함수 설명 참고
                        val t = if (!v2) open.firstOrNull { it.pickup != null } ?: open.firstOrNull() ?: T()
                                else if (code != null) open.firstOrNull { it.code == code } ?: T()
                                else open.filter { it.pickup != null }.let { ps -> ps.firstOrNull { store != null && it.store == store } ?: ps.minByOrNull { it.pickup!! } } ?: open.firstOrNull() ?: T()
                        open.remove(t)
                        val sl = t.store?.let { storeLoc[it] }
                        val plat = sl?.get(0) ?: t.lat
                        val plng = sl?.get(1) ?: t.lng
                        val cv = ContentValues()
                        cv.put("deliver_id", c.getLong(0)); cv.put("shift_id", shift); cv.put("ts", ts)
                        if (t.store != null) cv.put("store_id", t.store)
                        if (!c.isNull(4)) cv.put("fare", c.getInt(4))
                        t.accept?.let { cv.put("accept_ts", it) }
                        t.arrive?.let { cv.put("arrive_ts", it) }
                        t.pickup?.let { cv.put("pickup_ts", it) }
                        cv.put("cycle_ms", (ts - prevDeliver).coerceIn(0L, CYCLE_CAP))
                        distFrom.add(if (v2) (t.pickup ?: t.accept)?.let { maxOf(it, prevDeliver) } else null)
                        prevDeliver = ts
                        if (plat != null && plng != null) g.cell(plat, plng)?.let { cv.put("pick_cell", it) }
                        if (lat != null && lng != null) g.cell(lat, lng)?.let { cv.put("drop_cell", it) }
                        rows.add(cv)
                    }
                }
            }
        }
        // 거리: 픽업(없으면 수락)부터 전달까지 GPS 경로
        if (rows.isNotEmpty()) {
            val from = rows.minOf { (it.getAsLong("pickup_ts") ?: it.getAsLong("accept_ts") ?: it.getAsLong("ts")) }
            val to = rows.maxOf { it.getAsLong("ts") }
            val dist = DoubleArray(rows.size)
            val last = arrayOfNulls<DoubleArray>(rows.size)
            d.rawQuery(
                "SELECT ts, lat, lng FROM points WHERE ts >= ? AND ts <= ? AND ts >= ? AND ts <= ? AND (acc IS NULL OR acc <= 40) ORDER BY ts",
                arrayOf(from.toString(), to.toString(), start.toString(), end.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val ts = c.getLong(0)
                    val la = c.getDouble(1)
                    val ln = c.getDouble(2)
                    for (i in rows.indices) {
                        val r = rows[i]
                        val a = distFrom[i] ?: r.getAsLong("pickup_ts") ?: r.getAsLong("accept_ts") ?: continue
                        if (ts < a || ts > r.getAsLong("ts")) continue
                        val l = last[i]
                        if (l == null) { last[i] = doubleArrayOf(la, ln); continue }
                        val dd = Db.dist(l[0], l[1], la, ln)
                        if (dd >= 20 && dd < 2000) { dist[i] += dd; last[i] = doubleArrayOf(la, ln) }
                    }
                }
            }
            for (i in rows.indices) { rows[i].put("dist_m", dist[i].toInt()); d.insert("trips", null, rows[i]) }
        }
    }

    fun bonusXp(ctx: Context): Long = prefs(ctx).getLong("bonus", 0L)

    // ---------------- 능력치·업적 ----------------

    private val STAT_STEPS = mapOf(
        "explorer" to longArrayOf(20, 50, 100, 170, 260, 370, 500, 650, 820, 1000, 1200, 1420, 1660, 1920, 2200, 2500, 2800, 3100, 3400, 3700),
        "veteran" to longArrayOf(1, 3, 6, 10, 15, 21, 28, 36, 45, 55, 66, 80, 95, 112, 130, 150, 175, 200, 230, 260),
        "merchant" to longArrayOf(100_000, 300_000, 600_000, 1_000_000, 1_600_000, 2_400_000, 3_400_000, 4_600_000, 6_000_000, 7_600_000,
            9_500_000, 11_700_000, 14_200_000, 17_000_000, 20_200_000, 23_800_000, 27_800_000, 32_200_000, 37_000_000, 42_500_000),
        "adventurer" to longArrayOf(10, 30, 60, 100, 150, 210, 280, 360, 450, 550, 660, 780, 910, 1050, 1200, 1360, 1530, 1710, 1900, 2100)
    )
    private val MILESTONES = listOf(
        Triple("stores", longArrayOf(10, 30, 50, 100, 200, 300, 500), "가게 %d곳 등록"),
        Triple("done", longArrayOf(1, 3, 5, 10, 20, 30, 40), "동네 %d곳 탐험 완료"),
        Triple("trips", longArrayOf(100, 300, 500, 1000, 2000, 3000, 5000, 7500, 10000), "배달 %d건 완료"),
        Triple("long", longArrayOf(10, 50, 100, 300), "장거리 배달 %d건")
    )

    private fun levelOf(steps: LongArray, v: Long): Int = steps.count { v >= it }

    /** 동네별 탐험 칸 수 */
    private fun visitedByDong(d: SQLiteDatabase, g: Grid): IntArray {
        val a = IntArray(g.names.size)
        d.rawQuery("SELECT cell FROM cellvisits", null).use { c -> while (c.moveToNext()) { val k = g.dong(c.getInt(0)); if (k >= 0) a[k]++ } }
        return a
    }

    private fun doneDongs(d: SQLiteDatabase, g: Grid): Int {
        val v = visitedByDong(d, g)
        return v.indices.count { v[it] >= Math.ceil(g.cellsIn[it] * g.targets[it]) && g.cellsIn[it] > 0 }
    }

    private fun counts(ctx: Context, d: SQLiteDatabase): JSONObject {
        val g = grid(ctx)
        val dongs = HashSet<Int>()
        d.rawQuery("SELECT pick_cell, drop_cell FROM trips", null).use { c ->
            while (c.moveToNext()) {
                if (!c.isNull(0)) g.dong(c.getInt(0)).takeIf { it >= 0 }?.let { dongs.add(it) }
                if (!c.isNull(1)) g.dong(c.getInt(1)).takeIf { it >= 0 }?.let { dongs.add(it) }
            }
        }
        val longTrips = scalar(d, "SELECT COUNT(*) FROM trips WHERE dist_m >= $LONG_TRIP_M")
        return JSONObject()
            .put("cells", scalar(d, "SELECT COUNT(*) FROM cellvisits"))
            .put("stores", scalar(d, "SELECT COUNT(DISTINCT store_id) FROM events WHERE store_id IS NOT NULL AND type IN ('ARRIVE','PICKUP')"))
            .put("days", scalar(d, "SELECT COUNT(DISTINCT (ts - 21600000) / 86400000) FROM events WHERE type='DELIVER'"))
            .put("income", scalar(d, "SELECT SUM(amount) FROM events WHERE type='DELIVER' AND amount IS NOT NULL"))
            .put("trips", scalar(d, "SELECT COUNT(*) FROM events WHERE type='DELIVER'"))
            .put("dongs", dongs.size)
            .put("long", longTrips)
            .put("done", doneDongs(d, g))
    }

    /** 능력치 4개: [값, 레벨, 다음 단계 값] */
    fun statsOf(ctx: Context, d: SQLiteDatabase = db(ctx)): JSONObject {
        val k = counts(ctx, d)
        val vals = mapOf(
            "explorer" to k.getLong("cells") + k.getLong("stores") * 3,
            "veteran" to k.getLong("days"),
            "merchant" to k.getLong("income"),
            "adventurer" to k.getLong("dongs") * 10 + k.getLong("long")
        )
        val o = JSONObject()
        for ((key, v) in vals) {
            val steps = STAT_STEPS.getValue(key)
            val lv = levelOf(steps, v)
            o.put(key, JSONObject().put("value", v).put("level", lv).put("next", if (lv < steps.size) steps[lv] else JSONObject.NULL).put("prev", if (lv > 0) steps[lv - 1] else 0))
        }
        return o
    }

    private fun computeBonus(ctx: Context, d: SQLiteDatabase): JSONObject {
        // 날짜별로 탐험·모험·안전 경험치를 모은 뒤 하루 상한 적용
        val perDay = HashMap<Long, LongArray>() // [탐험, 모험, 안전]
        fun add(ts: Long, i: Int, v: Long) { perDay.getOrPut(Game.dayStart(ts)) { LongArray(3) }[i] += v }
        d.rawQuery("SELECT MIN(ts) FROM events WHERE store_id IS NOT NULL AND type IN ('ARRIVE','PICKUP') GROUP BY store_id", null).use { c -> while (c.moveToNext()) add(c.getLong(0), 0, XP_NEW_STORE) }
        d.rawQuery("SELECT first FROM cellvisits", null).use { c -> while (c.moveToNext()) add(c.getLong(0), 0, XP_NEW_CELL) }
        d.rawQuery("SELECT ts FROM trips WHERE dist_m >= $LONG_TRIP_M", null).use { c -> while (c.moveToNext()) add(c.getLong(0), 1, XP_LONG_TRIP) }
        d.rawQuery("SELECT ts FROM events WHERE type='CAMPASS' AND note='safe'", null).use { c -> while (c.moveToNext()) add(c.getLong(0), 2, XP_SAFE) }
        var ex = 0L
        var ad = 0L
        var sa = 0L
        var today = 0L
        val todayKey = Game.dayStart(System.currentTimeMillis())
        for ((day, v) in perDay) {
            val sum = v[0] + v[1] + v[2]
            val f = if (sum > DAILY_BONUS_CAP) DAILY_BONUS_CAP.toDouble() / sum else 1.0
            ex += (v[0] * f).toLong(); ad += (v[1] * f).toLong(); sa += (v[2] * f).toLong()
            if (day == todayKey) today = minOf(sum, DAILY_BONUS_CAP)
        }
        val k = counts(ctx, d)
        var ach = 0L
        val ms = JSONArray()
        for ((key, steps, label) in MILESTONES) {
            val v = k.getLong(key)
            for (s in steps) {
                val ok = v >= s
                if (ok) ach += XP_MILESTONE
                ms.put(JSONObject().put("title", label.format(s)).put("done", ok).put("value", v).put("goal", s))
            }
        }
        return JSONObject().put("explore", ex).put("adventure", ad).put("safety", sa).put("achieve", ach).put("total", ex + ad + sa + ach)
            .put("today", today).put("cap", DAILY_BONUS_CAP).put("milestones", ms)
    }

    // ---------------- 화면용 JSON ----------------

    /** 업적 탭: 능력치, 보너스 경험치 내역, 마일스톤 */
    fun profileJson(ctx: Context): String {
        refresh(ctx)
        val d = db(ctx)
        return JSONObject().put("stats", statsOf(ctx, d)).put("bonus", computeBonus(ctx, d)).put("counts", counts(ctx, d)).toString()
    }

    /** 지도: 방문한 칸 [칸, 방문 일수, 마지막 방문, 픽업 횟수] */
    fun mapJson(ctx: Context): String {
        refresh(ctx)
        val d = db(ctx)
        val pick = HashMap<Int, Int>()
        d.rawQuery("SELECT pick_cell, COUNT(*) FROM trips WHERE pick_cell IS NOT NULL GROUP BY pick_cell", null).use { c -> while (c.moveToNext()) pick[c.getInt(0)] = c.getInt(1) }
        val arr = JSONArray()
        d.rawQuery("SELECT cell, days, last FROM cellvisits", null).use { c ->
            while (c.moveToNext()) arr.put(JSONArray().put(c.getInt(0)).put(c.getInt(1)).put(c.getLong(2)).put(pick[c.getInt(0)] ?: 0))
        }
        return JSONObject().put("cells", arr).put("now", System.currentTimeMillis()).toString()
    }

    private val BANDS = listOf("all", "lunch", "dinner", "night", "late")
    private fun bandOf(hour: Int): String? = when (hour) {
        in 11..13 -> "lunch"; in 17..20 -> "dinner"; in 21..23 -> "night"; in 0..5 -> "late"; else -> null
    }

    /** 지역 도감·수익 지도: 동별 탐험률, 픽업 기준 수익 (시간대별) */
    fun regionJson(ctx: Context): String {
        refresh(ctx)
        val d = db(ctx)
        val g = grid(ctx)
        val n = g.names.size
        val visited = IntArray(n)
        val bases = IntArray(n)
        val lastV = LongArray(n)
        d.rawQuery("SELECT cell, days, last FROM cellvisits", null).use { c ->
            while (c.moveToNext()) {
                val k = g.dong(c.getInt(0)); if (k < 0) continue
                visited[k]++
                if (c.getInt(1) >= 5) bases[k]++
                lastV[k] = maxOf(lastV[k], c.getLong(2))
            }
        }
        // [건수, 배달료 합, 배달료 있는 건수, 소요 ms, 최고 단가]
        val agg = HashMap<String, LongArray>()
        val drops = IntArray(n)
        val cal = java.util.Calendar.getInstance()
        d.rawQuery("SELECT pick_cell, drop_cell, fare, cycle_ms, ts FROM trips", null).use { c ->
            while (c.moveToNext()) {
                if (!c.isNull(1)) g.dong(c.getInt(1)).takeIf { it >= 0 }?.let { drops[it]++ }
                if (c.isNull(0)) continue
                val k = g.dong(c.getInt(0)); if (k < 0) continue
                cal.timeInMillis = c.getLong(4)
                val band = bandOf(cal.get(java.util.Calendar.HOUR_OF_DAY))
                for (b in listOf("all", band)) {
                    if (b == null) continue
                    val a = agg.getOrPut("$k|$b") { LongArray(5) }
                    a[0]++
                    if (!c.isNull(2)) { a[1] += c.getLong(2); a[2]++; a[4] = maxOf(a[4], c.getLong(2)) }
                    a[3] += if (c.isNull(3)) 0L else c.getLong(3)
                }
            }
        }
        val dwell = dwellAll(ctx, d, g)
        val zone = AcceptRate.zone(ctx)
        val offers = dongOffers(g, AcceptRate.events(d, 0L, Long.MAX_VALUE), zone, ::hourOf)
        val arr = JSONArray()
        for (k in 0 until n) {
            val goal = Math.ceil(g.cellsIn[k] * g.targets[k]).coerceAtLeast(1.0)
            val bands = JSONObject()
            for (b in BANDS) {
                val a = agg["$k|$b"] ?: LongArray(5)
                bands.put(b, JSONArray().put(a[0]).put(a[1]).put(a[2]).put(a[3]).put(a[4]))
            }
            arr.put(
                JSONObject().put("i", k).put("name", g.names[k]).put("gu", g.gus[k]).put("cells", g.cellsIn[k]).put("visited", visited[k])
                    .put("pct", minOf(100.0, visited[k] / goal * 100)).put("bases", bases[k]).put("last", lastV[k]).put("drops", drops[k]).put("bands", bands)
                    .put("dwell", dwellJson(dwell[k])).put("offers", offersJson(offers[k]))
            )
        }
        return JSONObject().put("dongs", arr).put("now", System.currentTimeMillis()).put("zone", zone?.name ?: JSONObject.NULL).toString()
    }

    // ---------------- 머문 시급 · 동네별 콜 도착지 (2026-12-11) ----------------
    // 수익 지도의 동네 시급 = 그 동네(+경계 밖 1칸, 약 150m)에 머문 시간 동안 그 안에서 잡은 콜의 배달료 ÷ 머문 시간.
    // trips·points·events는 읽기만 한다 (경험치·도감 계산과 무관). 끝난 운행 결과는 prefs "dw_<운행 id>"에 캐시.
    const val DWELL_GAP = 5 * 60_000L   // 그 동네 근처 점이 5분 넘게 끊기면 새 구간
    const val DWELL_MIN = 10 * 60_000L  // 10분 미만 구간은 지나가는 길로 보고 버림
    private const val HOUR = 3_600_000L

    /** 배달 한 건 (trips 읽기용). caught = 잡은 시각(픽업 → 가게 도착 → 수락), 들고 있는 때 = 수락(없으면 caught)부터 완료까지 */
    class DTrip(val deliver: Long, val pickup: Long?, val arrive: Long?, val accept: Long?, val fare: Long?) {
        val caught: Long? get() = pickup ?: arrive ?: accept
        val holdFrom: Long? get() = accept ?: caught
    }

    private fun hourOf(ts: Long): Int { val c = java.util.Calendar.getInstance(); c.timeInMillis = ts; return c.get(java.util.Calendar.HOUR_OF_DAY) }
    private fun bandIdx(hour: Int): Int = bandOf(hour)?.let { BANDS.indexOf(it) } ?: -1

    /** 칸에서 가로·세로·대각선 1칸 안에 걸친 동 목록 (칸마다 한 번만 계산) */
    fun nearDongs(g: Grid, cell: Int, cache: HashMap<Int, IntArray>): IntArray = cache.getOrPut(cell) {
        val r = cell / g.cols; val c = cell % g.cols
        val set = java.util.TreeSet<Int>()
        for (dr in -1..1) for (dc in -1..1) {
            val rr = r + dr; val cc = c + dc
            if (rr < 0 || rr >= g.rows || cc < 0 || cc >= g.cols) continue
            val k = g.dong(rr * g.cols + cc)
            if (k >= 0 && k < g.names.size) set.add(k)
        }
        set.toIntArray()
    }

    /**
     * 운행 하나: GPS 점(시간순 ts·칸, 칸 밖이면 -1)과 배달 건 → 동별 [시간대 BANDS 순][머문 ms, 배달료 합, 콜 수, 배달료 있는 콜 수, 최고 단가].
     * 점을 한 번만 훑으며 모든 동의 구간을 같이 만든다.
     */
    fun dwellShift(g: Grid, ts: LongArray, cells: IntArray, trips: List<DTrip>, hourOf: (Long) -> Int, near: HashMap<Int, IntArray> = HashMap()): Map<Int, Array<LongArray>> {
        // 1) 동별 머문 구간 [첫 점, 마지막 점]
        val segs = HashMap<Int, ArrayList<LongArray>>()
        val cur = HashMap<Int, LongArray>()
        fun close(k: Int, c: LongArray) { if (c[1] - c[0] >= DWELL_MIN) segs.getOrPut(k) { ArrayList() }.add(c) }
        for (i in ts.indices) {
            if (cells[i] < 0) continue
            for (k in nearDongs(g, cells[i], near)) {
                val c = cur[k]
                if (c == null || ts[i] - c[1] > DWELL_GAP) { if (c != null) close(k, c); cur[k] = longArrayOf(ts[i], ts[i]) } else c[1] = ts[i]
            }
        }
        for ((k, c) in cur) close(k, c)

        val out = HashMap<Int, Array<LongArray>>()
        for ((k, ss) in segs) {
            val acc = Array(BANDS.size) { LongArray(5) }
            // 2) 안에서 잡은 콜: 잡은 시각이 구간 안. 구간 끝은 그 콜 완료까지 늘림
            val inside = ArrayList<DTrip>()
            val ext = ArrayList<LongArray>()
            for (sg in ss) {
                var end = sg[1]
                for (t in trips) {
                    val c = t.caught ?: continue
                    if (c < sg[0] || c > sg[1] || t in inside) continue
                    inside.add(t); end = maxOf(end, t.deliver)
                }
                ext.add(longArrayOf(sg[0], end))
            }
            val inHold = inside.mapNotNull { t -> t.holdFrom?.let { longArrayOf(minOf(it, t.deliver), t.deliver) } }
            val outHold = trips.filter { it !in inside }.mapNotNull { t -> t.holdFrom?.let { longArrayOf(minOf(it, t.deliver), t.deliver) } }
            // 3) 시간: 늘린 구간 합집합 중, 밖에서 잡은 콜만 들고 있는 때는 뺌. 시각 경계로 잘라 시간대별로
            val bs = java.util.TreeSet<Long>()
            for (e in ext) { bs.add(e[0]); bs.add(e[1]); var h = (e[0] / HOUR + 1) * HOUR; while (h < e[1]) { bs.add(h); h += HOUR } }
            for (e in inHold) { bs.add(e[0]); bs.add(e[1]) }
            for (e in outHold) { bs.add(e[0]); bs.add(e[1]) }
            val b = bs.toLongArray()
            fun cover(list: List<LongArray>, a: Long, z: Long) = list.any { it[0] <= a && z <= it[1] }
            for (i in 0 until b.size - 1) {
                val a = b[i]; val z = b[i + 1]
                if (!cover(ext, a, z)) continue
                if (cover(outHold, a, z) && !cover(inHold, a, z)) continue
                acc[0][0] += z - a
                bandIdx(hourOf(a)).takeIf { it > 0 }?.let { acc[it][0] += z - a }
            }
            // 4) 배달료: 잡은 시각의 시간대로
            for (t in inside) {
                for (bi in intArrayOf(0, bandIdx(hourOf(t.caught!!)))) {
                    if (bi < 0) continue
                    val x = acc[bi]
                    x[2]++
                    t.fare?.let { x[1] += it; x[3]++; x[4] = maxOf(x[4], it) }
                }
            }
            if (acc[0][0] > 0 || acc[0][2] > 0) out[k] = acc
        }
        return out
    }

    /** 모든 운행의 머문 시급을 동별로 합침. 끝난 운행은 캐시, 진행 중 운행만 매번 계산 */
    private fun dwellAll(ctx: Context, d: SQLiteDatabase, g: Grid): Array<Array<LongArray>> {
        val n = g.names.size
        val tot = Array(n) { Array(BANDS.size) { LongArray(5) } }
        val p = prefs(ctx)
        // 격자(atlas.json ver)가 바뀌면 동 번호별 캐시가 옛 경계라 버린다 (2026-12-13 우면동 분리 ver 2, 나머지 법정동 분리 ver 3)
        if (p.getInt("atlas_ver", 1) != g.ver) {
            p.edit().apply { p.all.keys.filter { it.startsWith("dw_") }.forEach { remove(it) } }.putInt("atlas_ver", g.ver).apply()
        }
        val ed = p.edit()
        val near = HashMap<Int, IntArray>()
        val shifts = ArrayList<LongArray>() // id, start, end(-1 진행 중)
        d.rawQuery("SELECT id, start_ts, end_ts FROM shifts", null).use { c -> while (c.moveToNext()) shifts.add(longArrayOf(c.getLong(0), c.getLong(1), if (c.isNull(2)) -1L else c.getLong(2))) }
        val now = System.currentTimeMillis()
        for (sh in shifts) {
            val key = "dw_" + sh[0]
            var res: JSONObject? = if (sh[2] >= 0) p.getString(key, null)?.let { try { JSONObject(it) } catch (e: Exception) { null } } else null
            if (res == null) {
                val tsL = ArrayList<Long>(); val cl = ArrayList<Int>()
                d.rawQuery("SELECT ts, lat, lng FROM points WHERE ts >= ? AND ts <= ? AND shift_id = ? AND (acc IS NULL OR acc <= 40) ORDER BY ts",
                    arrayOf(sh[1].toString(), (if (sh[2] < 0) now else sh[2]).toString(), sh[0].toString())).use { c ->
                    while (c.moveToNext()) { tsL.add(c.getLong(0)); cl.add(g.cell(c.getDouble(1), c.getDouble(2)) ?: -1) }
                }
                val trips = ArrayList<DTrip>()
                d.rawQuery("SELECT ts, pickup_ts, arrive_ts, accept_ts, fare FROM trips WHERE shift_id = ?", arrayOf(sh[0].toString())).use { c ->
                    while (c.moveToNext()) trips.add(DTrip(c.getLong(0), if (c.isNull(1)) null else c.getLong(1), if (c.isNull(2)) null else c.getLong(2), if (c.isNull(3)) null else c.getLong(3), if (c.isNull(4)) null else c.getLong(4)))
                }
                val r = if (tsL.isEmpty()) emptyMap() else dwellShift(g, tsL.toLongArray(), cl.toIntArray(), trips, ::hourOf, near)
                val j = JSONObject()
                for ((k, a) in r) j.put(k.toString(), JSONArray().apply { for (x in a) put(JSONArray().apply { for (v in x) put(v) }) })
                res = j
                if (sh[2] >= 0) ed.putString(key, j.toString())
            }
            for (ks in res.keys()) {
                val k = ks.toIntOrNull() ?: continue
                if (k < 0 || k >= n) continue
                val a = res.getJSONArray(ks)
                for (bi in 0 until minOf(a.length(), BANDS.size)) {
                    val x = a.getJSONArray(bi); val t = tot[k][bi]
                    t[0] += x.getLong(0); t[1] += x.getLong(1); t[2] += x.getLong(2); t[3] += x.getLong(3); t[4] = maxOf(t[4], x.getLong(4))
                }
            }
        }
        ed.apply()
        return tot
    }

    private fun dwellJson(a: Array<LongArray>): JSONObject {
        val o = JSONObject()
        for ((bi, b) in BANDS.withIndex()) o.put(b, JSONArray().apply { for (v in a[bi]) put(v) })
        return o
    }

    const val OFFER_OUT = 1      // 권 외 (거절해도 수락률 영향 없음)
    const val OFFER_EXEMPT = 2   // B마트·배민스토어·편의점·마트 (수락률 제외)
    const val OFFER_UNKNOWN = 3  // 도착 동 모름

    /**
     * 동네별 콜 도착지: OFFER가 뜬 순간 내 위치가 근처(±1칸)인 동마다, 도착 동별 [수락, 거절, 결정 없음, 표시].
     * 수락·거절 짝은 AcceptRate.decision 그대로. 결과: 동 → 시간대 → (도착 동 또는 "#ex"/"#unk") → IntArray(4)
     */
    internal fun dongOffers(g: Grid, evs: List<AcceptRate.Ev>, zone: AcceptRate.Zone?, hourOf: (Long) -> Int): Map<Int, Array<HashMap<String, IntArray>>> {
        val out = HashMap<Int, Array<HashMap<String, IntArray>>>()
        val used = HashSet<Int>()
        val near = HashMap<Int, IntArray>()
        for ((i, o) in evs.withIndex()) {
            if (o.type != "OFFER") continue
            val dec = AcceptRate.decision(evs, i, used)
            if (o.lat == null || o.lng == null) continue
            val cell = g.cell(o.lat, o.lng) ?: continue
            val ks = nearDongs(g, cell, near)
            if (ks.isEmpty()) continue
            val drop = AcceptRate.dropDong(o.note)
            val (key, flag) = when {
                AcceptRate.exempt(o.name, o.note) -> "#ex" to OFFER_EXEMPT
                drop == null -> "#unk" to OFFER_UNKNOWN
                zone != null && drop !in zone.dongs -> drop to OFFER_OUT
                else -> drop to 0
            }
            val col = when (dec?.type) { "ACCEPT" -> 0; "REJECT" -> 1; else -> 2 }
            val bi = bandIdx(hourOf(o.ts))
            for (k in ks) {
                val arr = out.getOrPut(k) { Array(BANDS.size) { HashMap<String, IntArray>() } }
                for (b in intArrayOf(0, bi)) {
                    if (b < 0) continue
                    val x = arr[b].getOrPut(key) { IntArray(4) }
                    x[col]++; x[3] = flag
                }
            }
        }
        return out
    }

    private fun offersJson(a: Array<HashMap<String, IntArray>>?): JSONObject {
        val o = JSONObject()
        for ((bi, b) in BANDS.withIndex()) {
            val m = a?.get(bi) ?: emptyMap<String, IntArray>()
            o.put(b, JSONArray().apply {
                for ((k, x) in m.entries.sortedByDescending { it.value[0] + it.value[1] + it.value[2] })
                    put(JSONArray().put(k).put(x[0]).put(x[1]).put(x[2]).put(x[3]))
            })
        }
        return o
    }

    /** 가게 도감: 첫·마지막 방문, 방문 횟수, 배달료 합·평균·최고, 평균 대기 */
    fun storesJson(ctx: Context): String {
        refresh(ctx)
        val d = db(ctx)
        val g = grid(ctx)
        val o = HashMap<Long, JSONObject>()
        d.rawQuery(
            "SELECT s.id, s.name, s.lat, s.lng, COUNT(DISTINCT e.ts / 600000), MIN(e.ts), MAX(e.ts) FROM stores s JOIN events e ON e.store_id = s.id " +
                "WHERE e.type IN ('ARRIVE','PICKUP') GROUP BY s.id", null
        ).use { c ->
            while (c.moveToNext()) {
                val cell = g.cell(c.getDouble(2), c.getDouble(3))
                val dong = cell?.let { g.dong(it) } ?: -1
                o[c.getLong(0)] = JSONObject().put("id", c.getLong(0)).put("name", c.getString(1)).put("visits", c.getInt(4))
                    .put("first", c.getLong(5)).put("last", c.getLong(6)).put("dong", if (dong >= 0) g.names[dong] else JSONObject.NULL)
            }
        }
        d.rawQuery(
            "SELECT store_id, COUNT(*), SUM(fare), COUNT(fare), MAX(fare), AVG(CASE WHEN pickup_ts > arrive_ts THEN pickup_ts - arrive_ts END), MAX(dist_m) FROM trips WHERE store_id IS NOT NULL GROUP BY store_id",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val j = o[c.getLong(0)] ?: continue
                j.put("trips", c.getInt(1)).put("fareSum", c.getLong(2)).put("fareN", c.getInt(3)).put("fareMax", c.getLong(4))
                if (!c.isNull(5)) j.put("wait", c.getLong(5))
                j.put("distMax", c.getLong(6))
            }
        }
        return JSONArray(o.values.toList()).toString()
    }

    /** 기록 도감 */
    fun recordsJson(ctx: Context): String {
        refresh(ctx)
        val d = db(ctx)
        val o = JSONObject()
        fun trip(sql: String): JSONObject? {
            d.rawQuery(sql, null).use { c ->
                if (!c.moveToFirst()) return null
                return JSONObject().put("ts", c.getLong(0)).put("fare", if (c.isNull(1)) JSONObject.NULL else c.getLong(1)).put("dist", c.getLong(2))
                    .put("store", if (c.isNull(3)) JSONObject.NULL else c.getString(3)).put("ms", if (c.isNull(4)) JSONObject.NULL else c.getLong(4))
            }
        }
        val base = "SELECT t.ts, t.fare, t.dist_m, s.name, t.ts - COALESCE(t.accept_ts, t.pickup_ts) FROM trips t LEFT JOIN stores s ON s.id = t.store_id "
        o.put("longest", trip(base + "ORDER BY t.dist_m DESC LIMIT 1") ?: JSONObject.NULL)
        o.put("topFare", trip(base + "WHERE t.fare IS NOT NULL ORDER BY t.fare DESC LIMIT 1") ?: JSONObject.NULL)
        o.put("fastest", trip(base + "WHERE t.accept_ts IS NOT NULL AND t.dist_m >= 500 ORDER BY t.ts - t.accept_ts ASC LIMIT 1") ?: JSONObject.NULL)
        // 근무일별 수입·건수·근무 시간
        val days = HashMap<Long, LongArray>() // [수입, 건수, 근무 ms, 가게 수]
        d.rawQuery("SELECT ts, amount FROM events WHERE type='DELIVER'", null).use { c ->
            while (c.moveToNext()) { val a = days.getOrPut(Game.dayStart(c.getLong(0))) { LongArray(4) }; a[0] += if (c.isNull(1)) 0L else c.getLong(1); a[1]++ }
        }
        val now = System.currentTimeMillis()
        d.rawQuery("SELECT start_ts, end_ts FROM shifts", null).use { c ->
            while (c.moveToNext()) { val s = c.getLong(0); val e = if (c.isNull(1)) now else c.getLong(1); days.getOrPut(Game.dayStart(s)) { LongArray(4) }[2] += (e - s).coerceAtLeast(0) }
        }
        val storesByDay = HashMap<Long, HashSet<Long>>()
        d.rawQuery("SELECT ts, store_id FROM events WHERE store_id IS NOT NULL AND type='PICKUP'", null).use { c ->
            while (c.moveToNext()) storesByDay.getOrPut(Game.dayStart(c.getLong(0))) { HashSet() }.add(c.getLong(1))
        }
        for ((k, v) in storesByDay) days[k]?.let { it[3] = v.size.toLong() }
        fun day(k: Long?, v: Long): Any = if (k == null) JSONObject.NULL else JSONObject().put("day", k).put("value", v).put("income", days[k]!![0]).put("count", days[k]!![1]).put("work", days[k]!![2])
        val bestIncome = days.maxByOrNull { it.value[0] }
        val bestCount = days.maxByOrNull { it.value[1] }
        val eff = days.filter { it.value[2] >= 3 * 3600_000L && it.value[0] > 0 }.maxByOrNull { it.value[0] * 3600_000.0 / it.value[2] }
        val stores = days.maxByOrNull { it.value[3] }
        o.put("bestIncome", day(bestIncome?.key, bestIncome?.value?.get(0) ?: 0))
        o.put("bestCount", day(bestCount?.key, bestCount?.value?.get(1) ?: 0))
        o.put("bestHourly", day(eff?.key, eff?.let { (it.value[0] * 3600_000.0 / it.value[2]).toLong() } ?: 0))
        o.put("mostStores", day(stores?.key, stores?.value?.get(3) ?: 0))
        o.put("longestShift", day(days.maxByOrNull { it.value[2] }?.key, days.values.maxOfOrNull { it[2] } ?: 0))
        return o.toString()
    }

    /** 가게 합치기: from 의 기록을 into 로 옮기고 from 삭제 */
    fun mergeStores(ctx: Context, from: Long, into: Long) {
        if (from == into) return
        val d = db(ctx)
        val cv = ContentValues()
        cv.put("store_id", into)
        d.update("events", cv, "store_id=?", arrayOf(from.toString()))
        d.update("trips", cv, "store_id=?", arrayOf(from.toString()))
        d.delete("stores", "id=?", arrayOf(from.toString()))
        invalidate(ctx)
    }
}
