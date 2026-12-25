package com.rider.log

import android.content.ContentValues
import android.content.Context
import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * 후면 단속카메라 방향 자동 학습.
 * 카메라 옆을 지날 때마다 '진행 방향'과 '가장 가까웠던 거리'를 남겨 두고,
 * 양방향으로 지나간 기록이 쌓이면 가깝게 지나간 쪽을 단속 방향으로 정한다.
 * (후면 카메라는 단속하는 차로 쪽 길가에 있으니까)
 * 양쪽 거리가 비슷하면 '도로 중앙에 찍혔거나 좁은 길' → 양방향 다 알림.
 */
object CamLearn {
    class Learn(val dir: Float?, val center: Boolean, val nA: Int, val nB: Int, val distA: Double, val distB: Double, val dirA: Float, val dirB: Float?, val fixed: Boolean = false)

    @Volatile
    private var ready = false

    private fun db(ctx: Context) = Db.get(ctx).writableDatabase.also { w ->
        if (!ready) synchronized(this) {
            if (!ready) {
                w.execSQL("CREATE TABLE IF NOT EXISTS cam_pass(id INTEGER PRIMARY KEY AUTOINCREMENT, cam_id INTEGER NOT NULL, ts INTEGER NOT NULL, heading REAL NOT NULL, dist REAL NOT NULL)")
                w.execSQL("CREATE INDEX IF NOT EXISTS idx_cam_pass ON cam_pass(cam_id)")
                ready = true
            }
        }
    }

    fun record(ctx: Context, camId: Long, heading: Float, dist: Double) {
        val cv = ContentValues()
        cv.put("cam_id", camId); cv.put("ts", System.currentTimeMillis()); cv.put("heading", heading.toDouble()); cv.put("dist", dist)
        db(ctx).insert("cam_pass", null, cv)
    }

    /** 카메라 위치를 옮기면 기록을 처음부터 다시 */
    fun reset(ctx: Context, camId: Long) {
        db(ctx).delete("cam_pass", "cam_id=?", arrayOf(camId.toString()))
    }

    private fun angleDiff(a: Float, b: Float): Float {
        var d = abs(a - b) % 360f
        if (d > 180f) d = 360f - d
        return d
    }

    private fun meanAngle(xs: List<Float>): Float {
        var s = 0.0
        var c = 0.0
        for (x in xs) { s += sin(Math.toRadians(x.toDouble())); c += cos(Math.toRadians(x.toDouble())) }
        val m = Math.toDegrees(atan2(s, c)).toFloat()
        return (m + 360f) % 360f
    }

    private fun median(xs: List<Double>): Double {
        val s = xs.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    fun all(ctx: Context): Map<Long, Learn> {
        val by = HashMap<Long, ArrayList<Pair<Float, Double>>>()
        db(ctx).rawQuery("SELECT cam_id, heading, dist FROM cam_pass ORDER BY ts DESC", null).use { c ->
            while (c.moveToNext()) {
                val l = by.getOrPut(c.getLong(0)) { ArrayList() }
                if (l.size < 40) l.add(Pair(c.getFloat(1), c.getDouble(2)))
            }
        }
        val out = HashMap<Long, Learn>()
        for ((id, ps) in by) {
            val h0 = ps.last().first
            val a = ps.filter { angleDiff(it.first, h0) <= 90f }
            val b = ps.filter { angleDiff(it.first, h0) > 90f }
            val dA = median(a.map { it.second })
            val dirA = meanAngle(a.map { it.first })
            if (b.isEmpty()) {
                out[id] = Learn(null, false, a.size, 0, dA, 0.0, dirA, null)
                continue
            }
            val dB = median(b.map { it.second })
            val dirB = meanAngle(b.map { it.first })
            val close = minOf(dA, dB)
            val far = maxOf(dA, dB)
            var dir: Float? = null
            var center = false
            if (close <= 14 && far - close >= 8) dir = if (dA < dB) dirA else dirB
            else if (far - close < 8) center = true
            out[id] = Learn(dir, center, a.size, b.size, dA, dB, dirA, dirB)
        }
        // 공식 단속 방향이 박힌 카메라는 학습 결과를 덮어쓴다 (부채꼴 ±60° 로 고정)
        for ((id, dir) in fixedDirs(ctx)) {
            val p = out[id]
            out[id] = Learn(dir.toFloat(), false, p?.nA ?: 0, p?.nB ?: 0, p?.distA ?: 0.0, p?.distB ?: 0.0, p?.dirA ?: dir.toFloat(), p?.dirB, true)
        }
        return out
    }

    /** 공식 단속 방향(°) override. cam_fixed_dir 표가 없으면 빈 맵. */
    private fun fixedDirs(ctx: Context): Map<Long, Int> {
        val out = HashMap<Long, Int>()
        try {
            db(ctx).rawQuery("SELECT cam_id, dir FROM cam_fixed_dir", null).use { c ->
                while (c.moveToNext()) out[c.getLong(0)] = c.getInt(1)
            }
        } catch (e: Exception) {
        }
        return out
    }

    /** 카메라 목록 JSON 에 학습 상태를 붙임 (화면용) */
    fun annotate(ctx: Context, camsJson: String): String {
        val arr = JSONArray(camsJson)
        val m = try { all(ctx) } catch (e: Exception) { emptyMap() }
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val l = m[o.getLong("id")] ?: continue
            o.put("passes", l.nA + l.nB)
            if (l.dir != null) o.put("dir", l.dir.toDouble())
            if (l.center) o.put("center", true)
            if (l.fixed) o.put("fixedDir", true)
            o.put("both", l.nA > 0 && l.nB > 0)
        }
        return arr.toString()
    }
}
